#include "defs.h"
#include "autolock.h"
#include "input.h"
#include "pattern.h"

#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <fcntl.h>
#include <poll.h>
#include <errno.h>
#include <signal.h>
#include <sys/inotify.h>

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

static void emergency_recovery(const config_t *cfg) {
    int fd = open(PAUSED_FILE, O_CREAT | O_WRONLY | O_CLOEXEC, 0600);
    if (fd < 0)
        log_msg("ERROR: cannot persist pause, stopping after recovery");
    else
        close(fd);
    log_msg("boot-escape: paused, restoring packages and Developer Options");
    act_unlock_emergency(cfg);
    if (fd < 0) g_stop = 1;
}

static void request_lock(const config_t *cfg) {
    if (stop_requested()) return;
    if (access(PAUSED_FILE, F_OK) == 0) {
        log_msg("paused: ignored lock request");
        return;
    }
    act_lock(cfg);
}

/* ---- record mode ---- */

/* Write the record response atomically (temp + rename) so the WebUI never reads a
   half-written file. Echoes the request id (so the WebUI can match its own request)
   and a status: "ok" (captured; kv_line carries the pattern) or "empty" (nothing
   captured — config was NOT touched). id may be NULL for a CLI-initiated record. */
static void write_rec_result(const char *id, const char *status, const char *kv_line) {
    FILE *rf = fopen(REC_RESULT ".tmp", "w");
    if (!rf) return;
    if (id && id[0]) fprintf(rf, "id=%s\n", id);
    fprintf(rf, "status=%s\n", status);
    if (kv_line && kv_line[0]) fprintf(rf, "%s\n", kv_line);
    if (fclose(rf) || rename(REC_RESULT ".tmp", REC_RESULT)) {
        remove(REC_RESULT ".tmp");
        log_msg("record: failed to publish result");
    }
}

/* Called when the ctl inotify fd is readable during a record grab: drain the pending
   events and return 1 iff a cancel request (action=cancel, matching our id when both
   are present) has been written by the WebUI's "Stop" button. */
static int record_cancel_requested(int cfd, const char *id) {
    char buf[4096];
    ssize_t len = read(cfd, buf, sizeof(buf));
    if (len <= 0) return 0;
    int saw_request = 0;
    for (char *p = buf; p < buf + len;) {
        struct inotify_event *e = (struct inotify_event *)p;
        if (e->len > 0 && !strcmp(e->name, "request")) saw_request = 1;
        p += sizeof(struct inotify_event) + e->len;
    }
    if (!saw_request) return 0;

    char path[300];
    snprintf(path, sizeof(path), "%s/request", CTL_DIR);
    FILE *f = fopen(path, "r");
    if (!f) return 0;
    char line[256], action[32] = "", rid[64] = "";
    while (fgets(line, sizeof(line), f)) {
        char *nl = strchr(line, '\n');
        if (nl) *nl = 0;
        if (!strncmp(line, "action=", 7))
            strncpy(action, line + 7, sizeof(action) - 1);
        else if (!strncmp(line, "id=", 3))
            strncpy(rid, line + 3, sizeof(rid) - 1);
    }
    fclose(f);
    if (strcmp(action, "cancel") != 0) return 0;
    if (id && id[0] && rid[0] && strcmp(id, rid) != 0) return 0; /* different session */
    return 1;
}

/* action is "record_lock" or "record_unlock"; id is the WebUI request id (or NULL).
   Grabs input and captures a pattern, while also watching the ctl inotify fd so an
   `action=cancel` request can abort the grab mid-recording (the WebUI "Stop" button). */
static void do_record(input_t *in, const char *action, const char *id) {
    config_t tmp;
    config_load(&tmp);
    log_msg("record: start (%s) — grabbing input", action);
    input_grab(in, 1);

    /* Private inotify fd for cancel detection, separate from the main loop's fd:
       events consumed here never rob the main loop of lock_now/reload/record signals
       that happen to arrive during the grab. */
    int cfd = inotify_init1(IN_NONBLOCK | IN_CLOEXEC);
    if (cfd >= 0) inotify_add_watch(cfd, CTL_DIR, IN_MOVED_TO | IN_CLOSE_WRITE);

    rawev_t evs[MAX_REC_EVENTS];
    int n = 0;
    int cancelled = 0;

    int idle_ms = tmp.hold_ms + 500;
    if (idle_ms < 1500) idle_ms = 1500;
    int held = 0;
    unsigned char down[KEYSPACE] = {0};
    long start = now_ms();
    long deadline = start + 15000;
    const long hard_stop = start + 21000; /* bound even a stuck key or a noisy fd */
    struct pollfd pfd[MAX_INPUT_FDS + 1];

    while (n < MAX_REC_EVENTS && !stop_requested()) {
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
        if (cfd >= 0 && (pfd[np - 1].revents & POLLIN) && record_cancel_requested(cfd, id)) {
            cancelled = 1;
            break;
        }
        for (int i = in->nfds - 1; i >= 0 && n < MAX_REC_EVENTS; i--) {
            rawev_t ev;
            int result = input_read_event(in, i, pfd[i].revents, &ev);
            if (result == INPUT_LOST) {
                /* A missing release would turn a partial capture into a different combo. */
                if (n) {
                    n = held = 0;
                    memset(down, 0, sizeof(down));
                    deadline = hard_stop;
                }
                if (!in->nfds) cancelled = 1;
            } else if (result == INPUT_KEY && down[ev.key] != ev.dir) {
                down[ev.key] = ev.dir;
                held += ev.dir ? 1 : -1;
                evs[n++] = ev;
                deadline = held ? hard_stop : now_ms() + idle_ms;
                if (deadline > hard_stop) deadline = hard_stop;
            }
        }
        if (cancelled) break;
    }

    input_grab(in, 0);
    if (cfd >= 0) close(cfd);

    if (cancelled || held || stop_requested()) {
        write_rec_result(id, "cancelled", NULL);
        log_msg("record: cancelled (%s) -> kept previous pattern", action);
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
    write_rec_result(id, "ok", kv);

    log_msg("record: captured %d events -> %s=%s", n, key_name_cfg, s);
}

/* Read + parse the WebUI's atomic request file (content: id=…, action=…), dedup by id,
   and dispatch. Keeps a one-shot dedup so a stray re-delivery can't double-record. */
static void handle_request(input_t *in, int *dirty) {
    static char last_id[64] = "";

    char path[300];
    snprintf(path, sizeof(path), "%s/request", CTL_DIR);
    FILE *f = fopen(path, "r");
    if (!f) return;

    char id[64] = "", action[32] = "", line[256];
    while (fgets(line, sizeof(line), f)) {
        char *nl = strchr(line, '\n');
        if (nl) *nl = 0;
        if (!strncmp(line, "id=", 3)) {
            strncpy(id, line + 3, sizeof(id) - 1);
        } else if (!strncmp(line, "action=", 7)) {
            strncpy(action, line + 7, sizeof(action) - 1);
        }
    }
    fclose(f);

    if (!action[0]) return;
    if (id[0] && strcmp(id, last_id) == 0) return; /* dedup repeats */
    if (id[0]) {
        strncpy(last_id, id, sizeof(last_id) - 1);
        last_id[sizeof(last_id) - 1] = 0;
    }

    if (!strcmp(action, "record_lock") || !strcmp(action, "record_unlock")) {
        do_record(in, action, id[0] ? id : NULL);
        if (!id[0]) *dirty = 1;
    }
    /* action=cancel arriving outside a grab is a no-op (handled inline in do_record). */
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
                if (handled) {
                    char path[300];
                    snprintf(path, sizeof(path), "%s/%s", CTL_DIR, nm);
                    remove(path);
                }
            }
            p += sizeof(struct inotify_event) + e->len;
        }
    }
    if (dirty) {
        config_load(c);
        matcher_init(ml, &c->lock_pat, c->hold_ms);
        matcher_init(mu, &c->unlock_pat, c->hold_ms);
        autolock_init(al);
        log_msg("config reloaded (%d pkgs)", c->npkgs);
    }
    /* A batch can contain both requests, in either order. */
    if (lock_now) request_lock(c);
}

int main(void) {
    signal(SIGTERM, on_sig);
    signal(SIGINT, on_sig);
    signal(SIGHUP, on_sig);

    log_init();
    log_msg("lockemd starting");

    config_t cfg;
    config_load(&cfg);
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
    if (access(PAUSED_FILE, F_OK) == 0) log_msg("paused until Resume or Save & apply");

    matcher_t ml, mu;
    matcher_init(&ml, &cfg.lock_pat, cfg.hold_ms);
    matcher_init(&mu, &cfg.unlock_pat, cfg.hold_ms);

    autolock_t al;
    autolock_init(&al);

    struct pollfd pfd[MAX_INPUT_FDS + 1];
    while (!stop_requested()) {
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
        int r = poll(pfd, np, autolock_poll_timeout(&al, &cfg, boottime_ms(), 1000));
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
                    if (matcher_feed(&ml, ev.key, ev.dir, ev.t)) {
                        log_msg("lock pattern matched");
                        request_lock(&cfg);
                    } else if (matcher_feed(&mu, ev.key, ev.dir, ev.t)) {
                        log_msg("unlock pattern matched");
                        act_unlock(&cfg);
                    }
                }
            }
            if (ifd_idx >= 0 && (pfd[ifd_idx].revents & POLLIN)) {
                drain_ctl_and_handle(ifd, &in, &cfg, &ml, &mu, &al);
            }
        }

        /* auto-lock housekeeping. screen_awake() spawns `dumpsys power` (~100+ ms) and
           the loop wakes on every key down/up, so it's rate-limited (autolock.c):
           otherwise each press of a combo pays that cost before the next is read. */
        if (autolock_probe_due(&al, &cfg, boottime_ms())) {
            int awake = screen_awake();
            long t = boottime_ms();
            int why = autolock_step(&al, &cfg, awake, t);
            if (why != AUTOLOCK_NONE) {
                log_msg("auto-lock: %s", why == AUTOLOCK_SCREENOFF ? "screen off" : "timeout");
                request_lock(&cfg);
            }
        }
    }

    log_msg("lockemd stopping");
    if (ifd >= 0) close(ifd);
    input_close(&in);
    return 0;
}
