#include "defs.h"
#include "autolock.h"
#include "input.h"
#include "pattern.h"
#include "notifications.h"
#include "reminders.h"

#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <fcntl.h>
#include <poll.h>
#include <errno.h>
#include <signal.h>
#include <linux/input.h>
#include <sys/inotify.h>
#include <time.h>
#include <sys/stat.h>

static void on_sig(int s) {
    (void)s;
    g_stop = 1;
}

/* ---- config pattern write-back ---- */
static int config_write_kv(const char *key, const char *val) {
    const char *tmp = CFG_FILE ".daemon.tmp";
    FILE *f = fopen(CFG_FILE, "r");
    if (!f && errno != ENOENT) return -1;
    FILE *w = fopen(tmp, "w");
    if (!w) {
        if (f) fclose(f);
        return -1;
    }
    char line[CONFIG_LINE_SIZE];
    size_t klen = strlen(key);
    int failed = 0, newline = 1;
    if (f) {
        while (fgets(line, sizeof(line), f)) {
            if (!strchr(line, '\n') && !feof(f)) {
                failed = 1;
                break;
            }
            if (!strncmp(line, key, klen) && line[klen] == '=') continue;
            if (fputs(line, w) == EOF) failed = 1;
            newline = strchr(line, '\n') != NULL;
        }
        if (ferror(f)) failed = 1;
        if (fclose(f)) failed = 1;
    }
    if (fprintf(w, "%s%s=%s\n", newline ? "" : "\n", key, val) < 0) failed = 1;
    if (fclose(w)) failed = 1;
    if (!failed && rename(tmp, CFG_FILE) == 0) return 0;
    remove(tmp);
    return -1;
}

/* ---- boot-combo escape ---- */
static int boot_escape(input_t *in, const config_t *c) {
    long deadline = now_ms() + (long)c->escape_window_sec * 1000L;
    int consec = 0;
    while (now_ms() < deadline && !stop_requested()) {
        if (input_key_down(in, c->escape_key)) {
            if (++consec >= 3) return 1; /* ~held, not a stray blip */
        } else {
            consec = 0;
        }
        usleep(200 * 1000);
    }
    return 0;
}

/* The daemon is the only writer of reminders, including CLI recordings.
   A check-in needs two matches from one WebUI session and one config. */
static reminders_t history;
static char checked_lock[64];
static long next_probe;
static int64_t boot_epoch;
static int boot_notice;

static int pending_enable;
static int locked_clean;
static dev_t locked_dev;
static ino_t locked_ino;

static int is_paused(void) {
    return !access(PAUSED_FILE, F_OK) || errno != ENOENT;
}

static int still_locked_clean(void) {
    struct stat st;
    return locked_clean && access(UNLOCKING_FILE, F_OK) != 0 && errno == ENOENT &&
           !stat(LOCKED_FILE, &st) && st.st_dev == locked_dev && st.st_ino == locked_ino;
}

/* Account for a finished post before applying a newer user action. */
static void reap_notify(notify_task which, time_t now, long elapsed, int stop) {
    notify_result result = stop ? notification_stop(which) : notification_poll();
    if (result == NOTIFY_POSTED && now >= MIN_VALID_EPOCH) {
        reminders_delivered(&history, now);
        reminders_save(&history);
    } else if (result == NOTIFY_FAILED) {
        next_probe = elapsed + DAY_SECONDS * 1000L;
    }
}

static void clear_combo_notice(void) {
    next_probe = 0;
    reap_notify(NOTIFY_COMBO, time(NULL), boottime_ms(), 1);
    notifications_cancel(NOTIFY_COMBO);
}

static void emergency_recovery(const config_t *cfg) {
    locked_clean = 0;
    const char *tmp = PAUSED_FILE ".tmp";
    int fd = open(tmp, O_CREAT | O_TRUNC | O_WRONLY | O_CLOEXEC | O_NOFOLLOW, 0600);
    int ok = fd >= 0 && dprintf(fd, "reason=boot_escape\n") > 0;
    if (fd >= 0 && close(fd)) ok = 0;
    if (!ok || rename(tmp, PAUSED_FILE)) {
        remove(tmp);
        log_msg("ERROR: cannot persist pause, stopping after recovery");
        ok = 0;
    }
    log_msg("boot-escape: paused, restoring packages and Developer Options");
    clear_combo_notice();
    history.reminder_due = 0;
    reminders_save(&history);
    act_unlock_emergency(cfg);
    if (!ok)
        g_stop = 1;
    else if (boot_paused()) {
        boot_notice = 1;
        notification_start(NOTIFY_BOOT);
    }
}

static void clear_live_events(void) {
    remove(LIVE_EVENTS_FILE);
    remove(LIVE_EVENTS_FILE ".tmp");
}

static void request_lock(const config_t *cfg) {
    clear_live_events();
    if (stop_requested()) return;
    if (is_paused()) {
        log_msg("paused: ignored lock request");
        return;
    }
    reap_notify(NOTIFY_ALL, time(NULL), boottime_ms(), 1);
    if (history.reminder_due) {
        history.reminder_due = 0;
        reminders_save(&history);
    }
    struct stat st;
    locked_clean = !act_lock(cfg) && !stat(LOCKED_FILE, &st);
    if (locked_clean) {
        locked_dev = st.st_dev;
        locked_ino = st.st_ino;
    }
}

static void auto_lock(const config_t *cfg, int why) {
    if (why == AUTOLOCK_NONE || still_locked_clean()) return;
    log_msg("auto-lock: %s", why == AUTOLOCK_SCREENOFF ? "screen off" : "timeout");
    request_lock(cfg);
}

static int changed(const pattern_t *a, const pattern_t *b) {
    return a->n != b->n || memcmp(a->toks, b->toks, a->n * sizeof(token_t));
}

static void enable_reminders(time_t now) {
    history.disabled = 1;
    reminders_set_disabled(&history, 0, now);
    if (now >= MIN_VALID_EPOCH) pending_enable = 0;
}

static void reload_config(config_t *c) {
    locked_clean = 0;
    pattern_t lock = c->lock_pat, unlock = c->unlock_pat;
    int threshold = c->hold_ms;
    int enabled = c->opt_combo_reminders;
    config_load(c);
    int l = changed(&lock, &c->lock_pat), u = changed(&unlock, &c->unlock_pat);
    if (l || u || threshold != c->hold_ms) checked_lock[0] = 0;
    if (!boot_epoch) {
        /* The first valid tick must load the saved successes before rescheduling. */
        if (!c->opt_combo_reminders)
            pending_enable = 0;
        else if (!enabled)
            pending_enable = 1;
        return;
    }
    int restart = c->opt_combo_reminders && (!enabled || history.disabled || pending_enable);
    if (!l && !u && enabled == c->opt_combo_reminders && !restart) return;
    clear_combo_notice();
    time_t now = time(NULL);
    if (now < MIN_VALID_EPOCH) boot_epoch = 0;
    if (now >= MIN_VALID_EPOCH && (!c->opt_combo_reminders || restart)) {
        if (l) history.last_lock_ok = now;
        if (u) history.last_unlock_ok = now;
    }
    if (!c->opt_combo_reminders) {
        reminders_set_disabled(&history, 1, now);
        pending_enable = 0;
    } else if (now < MIN_VALID_EPOCH) {
        if (!enabled) pending_enable = 1;
        return;
    } else if (restart) {
        enable_reminders(now);
    } else {
        reminders_changed(&history, l, u, now);
    }
    reminders_save(&history);
}

/* A stopped daemon misses inotify signals. Merge only WebUI edits newer than
   our actual successes, without persisting another copy of either recipe. */
static void startup_reminders(const config_t *c, time_t now, long elapsed) {
    reminders_load(&history, now);
    boot_epoch = now >= MIN_VALID_EPOCH ? now - elapsed / 1000 : 0;
    next_probe = 0;
    boot_notice = boot_paused();
    int lock = c->lock_saved_at > history.last_lock_ok && c->lock_saved_at <= now;
    int unlock = c->unlock_saved_at > history.last_unlock_ok && c->unlock_saved_at <= now;
    int locked = is_locked();
    int restart = history.disabled || pending_enable;
    if (!locked && !boot_notice && c->opt_combo_reminders && !restart && !lock && !unlock) return;
    notifications_cancel(locked ? NOTIFY_ALL : NOTIFY_COMBO);
    if (lock) history.last_lock_ok = c->lock_saved_at;
    if (unlock) history.last_unlock_ok = c->unlock_saved_at;
    if (!c->opt_combo_reminders) {
        reminders_set_disabled(&history, 1, now);
        pending_enable = 0;
    } else {
        if (restart)
            enable_reminders(now);
        else if (lock || unlock)
            reminders_changed(&history, 0, 0, now);
        if (locked || boot_notice) history.reminder_due = 0;
    }
    reminders_save(&history);
}

static void tick_reminders(const config_t *c, time_t now, long elapsed) {
    if (now < MIN_VALID_EPOCH) {
        boot_epoch = 0;
        return;
    }
    if (!boot_epoch) {
        /* Time has become usable. Re-read the on-disk history that we left intact. */
        startup_reminders(c, now, elapsed);
    } else if (llabs(now - elapsed / 1000 - boot_epoch) > DAY_SECONDS) {
        /* RTC corrections can be large even above the floor. Suspend advances
           CLOCK_BOOTTIME too, so genuine time asleep does not restart a cycle. */
        boot_epoch = now - elapsed / 1000;
        /* Discard any result from the old timeline. */
        notification_stop(NOTIFY_COMBO);
        notifications_cancel(NOTIFY_COMBO);
        next_probe = 0;
        reminders_changed(&history, 1, 1, now);
        reminders_save(&history);
        return;
    }
    reap_notify(NOTIFY_ALL, now, elapsed, 0);
    if (elapsed < next_probe) return;
    next_probe = elapsed + 60000;
    if (!c->opt_combo_reminders || !c->lock_pat.n || !c->unlock_pat.n || is_locked() ||
        boot_paused())
        return;
    if (now < reminders_due_at(&history)) return;
    struct tm tm;
    if (!localtime_r(&now, &tm) || tm.tm_hour < 10 || tm.tm_hour >= 21) return;
    notification_start(NOTIFY_COMBO);
}

static void live_key(const config_t *c, matcher_t *ml, matcher_t *mu, const rawev_t *ev) {
    int lock = matcher_feed(ml, ev->key, ev->dir, ev->t);
    int unlock = matcher_feed(mu, ev->key, ev->dir, ev->t);
    if (!lock && !unlock) return;
    time_t now = time(NULL);
    reap_notify(NOTIFY_COMBO, now, boottime_ms(), 1);
    int refreshed = reminders_live(&history, !unlock, unlock, now);
    if (unlock) {
        locked_clean = 0;
        act_unlock(c);
    } else
        request_lock(c);
    if (refreshed && !is_locked()) clear_combo_notice();
    reminders_save(&history);
}

/* ---- record mode ---- */

/* A snapshot and its terminal response use the very same bounded event list.
   Stream to a private file, never through the diagnostic log or a recipe buffer.
   NULL status selects the live (one event per line) wire format. */
static void publish_capture(const char *id, const char *status, const char *details,
                            const rawev_t *evs, int n) {
    const char *tmp = status ? REC_RESULT ".tmp" : LIVE_EVENTS_FILE ".tmp";
    const char *path = status ? REC_RESULT : LIVE_EVENTS_FILE;
    int fd = open(tmp, O_CREAT | O_TRUNC | O_WRONLY | O_CLOEXEC | O_NOFOLLOW, 0600);
    if (fd < 0) return;
    FILE *f = fchmod(fd, 0600) ? NULL : fdopen(fd, "w");
    if (!f) {
        close(fd);
        remove(tmp);
        return;
    }
    if (id && *id) fprintf(f, "id=%s\n", id);
    if (status) fprintf(f, "status=%s\n", status);
    if (details) fprintf(f, "%s\n", details);
    if (status && n) fputs("events=", f);
    for (int i = 0; i < n && i < MAX_REC_EVENTS; i++) {
        long dt = evs[i].t - evs[0].t;
        if (i) fputc(status ? ',' : '\n', f);
        fprintf(f, "%ld:%s:%d", dt < 0 ? 0 : dt, key_name(evs[i].key), evs[i].dir);
    }
    if (n) fputc('\n', f);
    int failed = ferror(f);
    if (fclose(f) || failed || rename(tmp, path)) {
        remove(tmp);
        if (status) log_msg("record: failed to publish result");
    }
}

static void write_rec_result(const char *id, const char *status, const char *details) {
    publish_capture(id, status, details, NULL, 0);
}

/* The main loop and the in-flight capture must interpret a request identically.
   In particular, never truncate distinct session IDs into the same ID. */
typedef struct {
    char id[64], session[64], action[32];
} request_t;

static int read_request(FILE *f, request_t *req) {
    char line[256];
    int rc;
    while ((rc = read_text_line(f, line, sizeof(line)))) {
        if (rc < 0) return 0;
        for (const unsigned char *p = (const unsigned char *)line; *p; p++)
            if (*p < 32 || *p == 127) return 0;
        char *value = strchr(line, '=');
        if (!value) continue;
        *value++ = 0;
        if (!strcmp(line, "id")) {
            if (strlen(value) >= sizeof(req->id)) return 0;
            strcpy(req->id, value);
        } else if (!strcmp(line, "session")) {
            if (strlen(value) >= sizeof(req->session)) return 0;
            strcpy(req->session, value);
        } else if (!strcmp(line, "action")) {
            if (strlen(value) >= sizeof(req->action)) return 0;
            strcpy(req->action, value);
        }
    }
    return !ferror(f) && req->action[0];
}

/* Stop recording settles completed presses. Backgrounding, locking or
   cancelling a practice attempt must discard the in-flight capture instead. */
enum capture_command { CAP_CONTINUE, CAP_CANCEL, CAP_FINISH };
static enum capture_command capture_control(int cfd, const char *id) {
    char buf[4096];
    ssize_t len = read(cfd, buf, sizeof(buf));
    if (len <= 0) return CAP_CONTINUE;
    int saw_request = 0;
    for (char *p = buf; p < buf + len;) {
        struct inotify_event *e = (struct inotify_event *)p;
        if (e->len > 0 && !strcmp(e->name, "lock_now")) return CAP_CANCEL;
        if (e->len > 0 && !strcmp(e->name, "request")) saw_request = 1;
        p += sizeof(struct inotify_event) + e->len;
    }
    if (!saw_request) return CAP_CONTINUE;

    FILE *f = fopen(CTL_DIR "/request", "r");
    if (!f) return CAP_CONTINUE;
    request_t req = {0};
    int ok = read_request(f, &req);
    fclose(f);
    if (!ok) return CAP_CONTINUE;
    const char *rid = req.id, *action = req.action;
    if (id && *id && !strcmp(id, rid) && !strcmp(action, "finish")) return CAP_FINISH;
    if (strcmp(action, "cancel") != 0) return CAP_CONTINUE;
    if (id && id[0] && rid[0] && strcmp(id, rid) != 0) return CAP_CONTINUE; /* different session */
    return CAP_CANCEL;
}

/* Shared, bounded grab for recording and practice. Only recordings can return
   a recipe. Practice runs a private matcher without dispatching live actions. */
static void do_capture(input_t *in, const char *action, const char *id, const char *session) {
    clear_live_events();
    config_t tmp;
    config_load(&tmp);
    int verify = !strncmp(action, "verify_", 7);
    int lock = !strcmp(action, "verify_lock");
    matcher_t matcher;
    if (verify) {
        matcher_init(&matcher, lock ? &tmp.lock_pat : &tmp.unlock_pat, tmp.hold_ms);
        if (!matcher.nexp) {
            write_rec_result(id, "empty", NULL);
            return;
        }
    }
    log_msg(verify ? "verify: start" : "record: start");
    int grabbed = input_grab(in, 1);
    if ((verify || id) && (!grabbed || grabbed != in->nfds)) {
        input_grab(in, 0);
        write_rec_result(id, "cancelled", NULL);
        return;
    }

    /* Private inotify fd for cancel detection, separate from the main loop's fd:
       events consumed here never rob the main loop of lock_now/reload/record signals
       that happen to arrive during the grab. */
    int cfd = inotify_init1(IN_NONBLOCK | IN_CLOEXEC);
    if (cfd >= 0 && inotify_add_watch(cfd, CTL_DIR, IN_MOVED_TO | IN_CLOSE_WRITE) < 0) {
        close(cfd);
        cfd = -1;
    }

    rawev_t evs[MAX_REC_EVENTS];
    int n = 0;
    int cancelled = (verify || id) && cfd < 0;
    int matched = 0;

    /* Only prompt for physical presses after every EVIOCGRAB succeeded. */
    if (id && !cancelled) write_rec_result(id, "listening", NULL);

    int idle_ms = verify ? 4000 : tmp.hold_ms + 500;
    if (idle_ms < 1500) idle_ms = 1500;
    int held = 0;
    unsigned char down[KEYSPACE] = {0};
    long start = now_ms();
    long deadline = start + 15000;
    const long hard_stop = start + 21000; /* bound even a stuck key or a noisy fd */
    struct pollfd pfd[MAX_INPUT_FDS + 1];

    while (!cancelled && n < MAX_REC_EVENTS && !stop_requested()) {
        long now = now_ms();
        if (now >= deadline) break;
        input_retry(in, 1);
        int np = in->nfds;
        for (int i = 0; i < np; i++) pfd[i] = (struct pollfd){in->fds[i], POLLIN, 0};
        if (cfd >= 0) pfd[np++] = (struct pollfd){cfd, POLLIN, 0};
        int to = (int)(deadline - now);
        int r = poll(pfd, np, to < 500 ? to : 500);
        if (r < 0) {
            if (errno == EINTR) continue;
            cancelled = 1;
            break;
        }
        if (cfd >= 0 && (pfd[np - 1].revents & POLLIN)) {
            enum capture_command control = capture_control(cfd, id);
            if (control != CAP_CONTINUE) {
                cancelled = verify || control == CAP_CANCEL;
                break;
            }
        }
        for (int i = in->nfds - 1; i >= 0 && n < MAX_REC_EVENTS; i--) {
            rawev_t ev;
            int result = input_read_event(in, i, pfd[i].revents, &ev);
            if (result == INPUT_LOST) {
                /* A missing release would turn a partial capture into a different combo. */
                if (n) {
                    clear_live_events();
                    n = held = 0;
                    memset(down, 0, sizeof(down));
                    deadline = hard_stop;
                }
                if (verify || !in->nfds) cancelled = 1;
            } else if (result == INPUT_KEY && down[ev.key] != ev.dir) {
                down[ev.key] = ev.dir;
                held += ev.dir ? 1 : -1;
                evs[n++] = ev;
                if (id && *id) publish_capture(id, NULL, NULL, evs, n);
                if (verify && !matched) {
                    matched = matcher_feed(&matcher, ev.key, ev.dir, ev.t);
                    if (matched && n != matcher.nexp) reminders_assisted(&history, 0, time(NULL));
                }
                deadline = held ? hard_stop : now_ms() + idle_ms;
                if (deadline > hard_stop) deadline = hard_stop;
            }
        }
        if (cancelled || (matched && !held)) break;
    }

    clear_live_events();
    input_grab(in, 0);
    if (cfd >= 0) close(cfd);

    if (cancelled || held || stop_requested()) {
        write_rec_result(id, "cancelled", NULL);
        log_msg("record: cancelled (%s) -> kept previous pattern", action);
        return;
    }

    if (verify) {
        if (!n) {
            write_rec_result(id, "empty", NULL);
            return;
        }
        if (!matched) {
            reminders_assisted(&history, 0, time(NULL));
            reminders_save(&history);
            publish_capture(id, "mismatch", NULL, evs, n);
            return;
        }
        if (tmp.opt_vibrate) verify_buzz();
        int complete = !lock && session[0] && !strcmp(checked_lock, session);
        if (lock) {
            history.last_lock_ok = time(NULL);
            snprintf(checked_lock, sizeof(checked_lock), "%s", session);
        } else {
            history.last_unlock_ok = time(NULL);
            if (complete) {
                checked_lock[0] = 0;
                clear_combo_notice();
                reminders_complete(&history);
            }
        }
        char details[64];
        snprintf(details, sizeof(details), "complete=%d\ninterval_days=%d", complete,
                 history.interval_days);
        publish_capture(id, reminders_save(&history) ? "error" : "matched", details, evs, n);
        return;
    }

    pattern_t pat;
    pattern_record_normalize(evs, n, tmp.hold_ms, &pat);

    const char *key_name_cfg =
        (strcmp(action, "record_lock") == 0) ? "lock_pattern" : "unlock_pattern";

    /* Nothing captured: do NOT clobber an existing good pattern with an empty one. */
    if (pat.n == 0) {
        write_rec_result(id, "empty", NULL);
        log_msg("record: captured 0 events (%s) -> kept previous pattern", action);
        return;
    }

    char s[PATTERN_SIZE];
    pattern_to_string(&pat, s, sizeof(s));
    if (!id || !id[0]) {
        /* Re-read after the grab in case settings changed during recording. */
        config_load(&tmp);
        const pattern_t *other = !strcmp(action, "record_lock") ? &tmp.unlock_pat : &tmp.lock_pat;
        char opposite[PATTERN_SIZE];
        pattern_to_string(other, opposite, sizeof(opposite));
        if (!strcmp(s, opposite)) {
            log_msg("record: Lock and Unlock combos must differ");
            write_rec_result(id, "error", NULL);
            return;
        }
        if (config_write_kv(key_name_cfg, s)) {
            log_msg("record: config write failed");
            write_rec_result(id, "error", NULL);
            return;
        }
    }

    char kv[CONFIG_LINE_SIZE];
    snprintf(kv, sizeof(kv), "%s=%s", key_name_cfg, s);
    publish_capture(id, "ok", kv, evs, id ? n : 0);

    log_msg("record: capture complete");
}

static void do_record(input_t *in, const char *action, const char *id) {
    do_capture(in, action, id, "");
}

/* Read + parse the WebUI's atomic request file (content: id=…, action=…), dedup by id,
   and dispatch. Keeps a one-shot dedup so a stray re-delivery can't double-record. */
static void handle_request(input_t *in, int *dirty) {
    static char last_id[64] = "";

    const char *path = LOCKEM_DIR "/request.active";
    if (rename(CTL_DIR "/request", path)) return;
    FILE *f = fopen(path, "r");
    remove(path);
    if (!f) return;

    request_t req = {0};
    int ok = read_request(f, &req);
    fclose(f);
    if (!ok) return;
    const char *id = req.id, *action = req.action, *session = req.session;
    if (id[0] && strcmp(id, last_id) == 0) return; /* dedup repeats */
    if (id[0]) {
        strncpy(last_id, id, sizeof(last_id) - 1);
        last_id[sizeof(last_id) - 1] = 0;
    }

    if (!strcmp(action, "record_lock") || !strcmp(action, "record_unlock")) {
        do_record(in, action, id[0] ? id : NULL);
        if (!id[0]) *dirty = 1;
    } else if (!strcmp(action, "verify_lock") || !strcmp(action, "verify_unlock")) {
        reap_notify(NOTIFY_COMBO, time(NULL), boottime_ms(), 1);
        do_capture(in, action, id, session);
    } else if (!strcmp(action, "hint")) {
        time_t now = time(NULL);
        reap_notify(NOTIFY_COMBO, now, boottime_ms(), 1);
        reminders_assisted(&history, 1, now);
        write_rec_result(id, reminders_save(&history) ? "error" : "ok", NULL);
    } else if (!strcmp(action, "defer")) {
        clear_combo_notice();
        time_t now = time(NULL);
        if (history.reminder_due && now >= MIN_VALID_EPOCH && history.due_at <= now)
            reminders_delivered(&history, now);
        history.reminder_due = 0;
        write_rec_result(id, reminders_save(&history) ? "error" : "ok", NULL);
    } else if (!strcmp(action, "cancel")) {
        write_rec_result(id, "cancelled", NULL);
    }
}

/* ---- ctl handling ---- */
static void drain_ctl_and_handle(int ifd, input_t *in, config_t *c, matcher_t *ml, matcher_t *mu,
                                 autolock_t *al) {
    int dirty = 0, lock_now = 0;
    char buf[4096];
    while (!stop_requested()) {
        ssize_t len = read(ifd, buf, sizeof(buf));
        if (len <= 0) break;
        for (char *p = buf; p < buf + len;) {
            struct inotify_event *e = (struct inotify_event *)p;
            if (e->len > 0) {
                const char *nm = e->name;
                int handled = 1;
                if (!strcmp(nm, "reload")) {
                    dirty = 1;
                } else if (!strcmp(nm, "lock_now")) {
                    lock_now = 1;
                } else if (!strcmp(nm, "request")) {
                    /* WebUI record handshake: content carries id + action */
                    handle_request(in, &dirty);
                    matcher_init(ml, &c->lock_pat, c->hold_ms);
                    matcher_init(mu, &c->unlock_pat, c->hold_ms);
                } else if (!strcmp(nm, "record_lock")) {
                    do_record(in, "record_lock", NULL);
                    dirty = 1;
                } else if (!strcmp(nm, "record_unlock")) {
                    do_record(in, "record_unlock", NULL);
                    dirty = 1;
                } else {
                    handled = 0;
                }
                /* Consume (delete) only recognized signal files. Never remove an
                   unrecognized name — in particular the WebUI's `request.ui.tmp`, which
                   gets an IN_CLOSE_WRITE before its `mv` into place: deleting it here
                   would race the rename and silently break recording. */
                if (handled && strcmp(nm, "request")) {
                    char path[300];
                    snprintf(path, sizeof(path), "%s/%s", CTL_DIR, nm);
                    remove(path);
                }
            }
            p += sizeof(struct inotify_event) + e->len;
        }
    }
    if (dirty) {
        reload_config(c);
        if (!boot_epoch) tick_reminders(c, time(NULL), boottime_ms());
        matcher_init(ml, &c->lock_pat, c->hold_ms);
        matcher_init(mu, &c->unlock_pat, c->hold_ms);
        autolock_init(al);
        log_msg("config reloaded (%d pkgs)", c->npkgs);
    }
    /* A batch can contain both requests, in either order. */
    if (lock_now) request_lock(c);
}

int main(int argc, char **argv) {
    if (argc == 3 && !strcmp(argv[1], "--notifications")) return exec_notification_helper(argv[2]);
    if (argc != 1) return 1;
    signal(SIGTERM, on_sig);
    signal(SIGINT, on_sig);
    signal(SIGHUP, on_sig);

    umask(0077);
    clear_live_events();
    srand((unsigned)time(NULL) ^ (unsigned)now_ms() ^ (unsigned)getpid());
    log_init();
    log_msg("lockemd starting");

    config_t cfg;
    config_load(&cfg);
    startup_reminders(&cfg, time(NULL), boottime_ms());
    log_msg("config: %d pkgs, hold_ms=%d", cfg.npkgs, cfg.hold_ms);

    input_t in;
    while (input_open(&in) <= 0) {
        if (stop_requested()) return 0;
        sleep(1);
    }
    log_msg("opened %d input device(s)", in.nfds);

    int ifd = inotify_init1(IN_NONBLOCK | IN_CLOEXEC);
    /* IN_CLOSE_WRITE catches `: > ctl/<name>` (CLI name-signals); IN_MOVED_TO catches the
       WebUI's atomic rename of the `request` file. We deliberately do NOT watch IN_CREATE:
       a single `: >` fires BOTH create and close-write, which used to run each signal twice
       (e.g. a stray 15s record grab that overwrote a good pattern). */
    if (ifd >= 0) inotify_add_watch(ifd, CTL_DIR, IN_MOVED_TO | IN_CLOSE_WRITE);

    /* Watch before the escape window so Save & apply during startup isn't lost. */
    if (boot_escape(&in, &cfg)) {
        emergency_recovery(&cfg);
        /* Discard the escape press so it cannot also trigger an unlock command. */
        input_close(&in);
        input_open(&in);
    }
    if (is_paused()) log_msg("locking off until enabled in the WebUI");

    matcher_t ml, mu;
    matcher_init(&ml, &cfg.lock_pat, cfg.hold_ms);
    matcher_init(&mu, &cfg.unlock_pat, cfg.hold_ms);

    autolock_t al;
    autolock_init(&al);

    struct pollfd pfd[MAX_INPUT_FDS + 1];
    while (!stop_requested()) {
        if (boot_notice && !boot_paused()) {
            notifications_cancel(NOTIFY_BOOT);
            boot_notice = 0;
            next_probe = 0;
        }
        tick_reminders(&cfg, time(NULL), boottime_ms());
        input_retry(&in, 0);
        int np = 0;
        for (int i = 0; i < in.nfds; i++) {
            pfd[np].fd = in.fds[i];
            pfd[np].events = POLLIN;
            pfd[np].revents = 0;
            np++;
        }
        int ifd_idx = -1;
        if (ifd >= 0) {
            pfd[np].fd = ifd;
            pfd[np].events = POLLIN;
            pfd[np].revents = 0;
            ifd_idx = np;
            np++;
        }

        /* with auto-lock on, wake in time for the next (rate-limited) screen probe */
        int paused = is_paused();
        if (paused) autolock_init(&al);
        int timeout = paused ? 1000 : autolock_poll_timeout(&al, &cfg, boottime_ms(), 1000);
        int r = poll(pfd, np, timeout);
        if (r < 0) {
            if (errno == EINTR) continue;
            break;
        }

        if (stop_requested()) break;
        if (r > 0) {
            for (int i = in.nfds - 1; i >= 0; i--) {
                rawev_t ev;
                int result = input_read_event(&in, i, pfd[i].revents, &ev);
                if (result == INPUT_LOST) {
                    matcher_init(&ml, &cfg.lock_pat, cfg.hold_ms);
                    matcher_init(&mu, &cfg.unlock_pat, cfg.hold_ms);
                } else if (result == INPUT_KEY) {
                    live_key(&cfg, &ml, &mu, &ev);
                    if (ev.key == KEY_POWER && !ev.dir && !is_paused())
                        autolock_hint_power(&al, &cfg, boottime_ms());
                }
            }
            if (ifd_idx >= 0 && (pfd[ifd_idx].revents & POLLIN)) {
                drain_ctl_and_handle(ifd, &in, &cfg, &ml, &mu, &al);
            }
        }

        /* auto-lock housekeeping. screen_awake() spawns `dumpsys power` (~100+ ms) and
           the loop wakes on every key down/up, so it's rate-limited (autolock.c):
           otherwise each press of a combo pays that cost before the next is read. */
        paused = is_paused();
        if (!paused && autolock_probe_due(&al, &cfg, boottime_ms())) {
            long t0 = boottime_ms();
            int awake = screen_awake();
            long t1 = boottime_ms();
            auto_lock(&cfg, autolock_step(&al, &cfg, awake, t0, t1));
        }
    }

    clear_live_events();
    reap_notify(NOTIFY_ALL, time(NULL), boottime_ms(), 1);
    log_msg("lockemd stopping");
    if (ifd >= 0) close(ifd);
    input_close(&in);
    return 0;
}
