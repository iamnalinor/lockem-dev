#include "combo.h"

#include <errno.h>
#include <inttypes.h>
#include <stdarg.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static int g_failures = 0;
static int g_cases = 0;

static void fail_line(const char *case_name, int line_no, const char *fmt, ...) {
    va_list args;
    fprintf(stderr, "FAIL [%s:%d]: ", case_name, line_no);
    va_start(args, fmt);
    vfprintf(stderr, fmt, args);
    va_end(args);
    fputc('\n', stderr);
    g_failures++;
}

static bool parse_event_name(const char *s, combo_event_t *out) {
    if (strcmp(s, "NONE") == 0) {
        *out = COMBO_EVENT_NONE;
        return true;
    }
    if (strcmp(s, "MATCH") == 0) {
        *out = COMBO_EVENT_MATCH;
        return true;
    }
    if (strcmp(s, "RECORDED") == 0) {
        *out = COMBO_EVENT_RECORDED;
        return true;
    }
    if (strcmp(s, "TOO_LONG") == 0) {
        *out = COMBO_EVENT_TOO_LONG;
        return true;
    }
    return false;
}

static const char *event_name(combo_event_t ev) {
    switch (ev) {
    case COMBO_EVENT_NONE: return "NONE";
    case COMBO_EVENT_MATCH: return "MATCH";
    case COMBO_EVENT_RECORDED: return "RECORDED";
    case COMBO_EVENT_TOO_LONG: return "TOO_LONG";
    }
    return "UNKNOWN";
}

static bool parse_flags(const char *s, uint32_t *out) {
    *out = COMBO_VALID_OK;
    if (strcmp(s, "OK") == 0) {
        return true;
    }
    char copy[256];
    if (strlen(s) >= sizeof(copy)) {
        return false;
    }
    strcpy(copy, s);
    char *p = copy;
    while (*p != '\0') {
        char *comma = strchr(p, ',');
        if (comma != NULL) {
            *comma = '\0';
        }
        if (strcmp(p, "TOO_SHORT") == 0) {
            *out |= COMBO_ERR_TOO_SHORT;
        } else if (strcmp(p, "TOO_LONG") == 0) {
            *out |= COMBO_ERR_TOO_LONG;
        } else if (strcmp(p, "SAME_KEY_CLICKS") == 0) {
            *out |= COMBO_WARN_SAME_KEY_CLICKS;
        } else if (strcmp(p, "SCREENSHOT") == 0) {
            *out |= COMBO_WARN_SCREENSHOT;
        } else if (strcmp(p, "INVALID") == 0) {
            *out |= COMBO_ERR_INVALID;
        } else {
            return false;
        }
        if (comma == NULL) {
            break;
        }
        p = comma + 1;
    }
    return true;
}

static bool parse_press_list(const char *s, combo_press_t *out, size_t max_out, size_t *out_len) {
    *out_len = 0;
    if (strcmp(s, "empty") == 0) {
        return true;
    }
    const char *p = s;
    while (*p != '\0') {
        if (*out_len >= max_out) {
            return false;
        }
        char *end = NULL;
        errno = 0;
        long key = strtol(p, &end, 10);
        if (errno != 0 || end == p || *end != ':') {
            return false;
        }
        p = end + 1;
        combo_kind_t kind;
        if (*p == 'c') {
            kind = COMBO_CLICK;
        } else if (*p == 'h') {
            kind = COMBO_HOLD;
        } else {
            return false;
        }
        p++;
        if (*p != ':') {
            return false;
        }
        p++;
        long depth = strtol(p, &end, 10);
        if (errno != 0 || end == p || *end != ':' || depth < 0 || depth > 255) {
            return false;
        }
        p = end + 1;
        long wp = strtol(p, &end, 10);
        if (errno != 0 || end == p || (wp != 0 && wp != 1)) {
            return false;
        }
        p = end;
        out[*out_len].key = (int32_t)key;
        out[*out_len].kind = kind;
        out[*out_len].depth = (uint8_t)depth;
        out[*out_len].with_previous = (wp != 0);
        (*out_len)++;
        if (*p == ',') {
            p++;
            if (*p == '\0') {
                return false;
            }
        } else if (*p != '\0') {
            return false;
        }
    }
    return true;
}

static void trim_right(char *line) {
    size_t n = strlen(line);
    while (n > 0 && (line[n - 1] == '\n' || line[n - 1] == '\r' || line[n - 1] == ' ' ||
                     line[n - 1] == '\t')) {
        line[--n] = '\0';
    }
}

static void run_format_buffer_tests(void) {
    combo_t valid;
    const char *sample = "115c,114c,115c";
    size_t sample_len = strlen(sample);
    if (!combo_parse(sample, sample_len, &valid)) {
        fail_line("format_buffer_tests", 0, "failed to parse sample combo");
        return;
    }

    /* Exact-fit buffer (cap == len + 1) succeeds without touching trailing sentinel. */
    char exact[32];
    memset(exact, 0x5A, sizeof(exact));
    int rc = combo_format(&valid, exact, sample_len + 1u);
    if (rc != (int)sample_len || strcmp(exact, sample) != 0 || exact[sample_len + 1u] != 0x5A) {
        fail_line("format_buffer_tests", 0, "exact-fit buffer failed (rc=%d)", rc);
    }

    /* Too-small buffers return -1, write NUL at index 0 when cap > 0, and preserve sentinels. */
    const size_t small_caps[] = {sample_len, 5u, 1u, 0u};
    for (size_t i = 0; i < sizeof(small_caps) / sizeof(small_caps[0]); i++) {
        size_t cap = small_caps[i];
        char small[32];
        memset(small, 0x5A, sizeof(small));
        rc = combo_format(&valid, small, cap);
        if (rc != -1) {
            fail_line("format_buffer_tests", 0, "cap=%zu expected rc=-1, got %d", cap, rc);
        }
        if (cap > 0u && small[0] != '\0') {
            fail_line("format_buffer_tests", 0, "cap=%zu did not NUL-terminate buf[0]", cap);
        }
        if (small[cap] != 0x5A) {
            fail_line("format_buffer_tests", 0, "cap=%zu overwrote sentinel at index %zu", cap,
                      cap);
        }
    }

    /* Invalid combo returns -1 and writes NUL at buf[0]. */
    combo_t invalid = {0};
    invalid.len = 3;
    invalid.presses[0] = (combo_press_t){115, COMBO_HOLD, 0, false};
    invalid.presses[1] = (combo_press_t){115, COMBO_CLICK, 1, false};
    invalid.presses[2] = (combo_press_t){114, COMBO_CLICK, 0, false};
    char buf[32];
    memset(buf, 'X', sizeof(buf));
    rc = combo_format(&invalid, buf, sizeof(buf));
    if (rc != -1 || buf[0] != '\0') {
        fail_line("format_buffer_tests", 0, "invalid combo format rc=%d buf[0]=0x%02x", rc,
                  (unsigned char)buf[0]);
    }
}

static void run_set_target_reject_tests(void) {
    combo_t valid;
    const char *sample = "115c,114c,115c";
    if (!combo_parse(sample, strlen(sample), &valid)) {
        fail_line("set_target_reject_tests", 0, "failed to parse valid target");
        return;
    }

    const combo_t invalid_targets[] = {
        {
            .presses =
                {
                    {115, COMBO_HOLD, 0, false},
                    {115, COMBO_CLICK, 1, false},
                    {114, COMBO_CLICK, 0, false},
                },
            .len = 3,
        },
        {
            .presses =
                {
                    {115, COMBO_HOLD, 0, false},
                    {114, COMBO_HOLD, 1, false},
                    {115, COMBO_CLICK, 2, false},
                },
            .len = 3,
        },
        {
            .presses =
                {
                    {114, COMBO_HOLD, 0, false},
                    {115, COMBO_HOLD, 0, true},
                    {114, COMBO_CLICK, 1, false},
                    {116, COMBO_HOLD, 1, false},
                },
            .len = 4,
        },
    };

    for (size_t i = 0; i < sizeof(invalid_targets) / sizeof(invalid_targets[0]); i++) {
        combo_recognizer_t rec;
        combo_recognizer_init(&rec);
        combo_recognizer_set_target(&rec, &valid);
        if (!rec.has_target) {
            fail_line("set_target_reject_tests", 0, "valid target not accepted (i=%zu)", i);
            continue;
        }
        combo_recognizer_set_target(&rec, &invalid_targets[i]);
        if (rec.has_target) {
            fail_line("set_target_reject_tests", 0, "invalid target %zu left has_target=true", i);
        }
    }
}

int main(int argc, char **argv) {
    const char *path = (argc > 1) ? argv[1] : "daemon/tests/combo_cases.txt";
    FILE *fp = fopen(path, "r");
    if (fp == NULL) {
        fprintf(stderr, "Failed to open case file: %s\n", path);
        return 2;
    }

    char line[512];
    char case_name[128] = "";
    bool in_case = false;
    int line_no = 0;
    combo_recognizer_t rec;
    combo_recognizer_init(&rec);

    while (fgets(line, (int)sizeof(line), fp) != NULL) {
        line_no++;
        /* Preserve raw payload for parse_err |...| before trimming trailing spaces. */
        size_t raw_len = strlen(line);
        while (raw_len > 0 && (line[raw_len - 1] == '\n' || line[raw_len - 1] == '\r')) {
            line[--raw_len] = '\0';
        }
        if (strncmp(line, "parse_err |", 11) == 0) {
            if (!in_case || raw_len < 12 || line[raw_len - 1] != '|') {
                fail_line(case_name, line_no, "malformed parse_err directive");
                continue;
            }
            const char *payload = line + 11;
            size_t payload_len = raw_len - 12;
            combo_t parsed;
            if (combo_parse(payload, payload_len, &parsed)) {
                fail_line(case_name, line_no, "expected parse failure for |%.*s|", (int)payload_len,
                          payload);
            }
            continue;
        }

        trim_right(line);
        char *p = line;
        while (*p == ' ' || *p == '\t') {
            p++;
        }
        if (*p == '\0' || *p == '#') {
            continue;
        }

        if (strncmp(p, "case ", 5) == 0) {
            if (in_case) {
                fail_line(case_name, line_no, "nested case without end");
            }
            snprintf(case_name, sizeof(case_name), "%.127s", p + 5);
            combo_recognizer_init(&rec);
            in_case = true;
            g_cases++;
            continue;
        }

        if (strcmp(p, "end") == 0) {
            if (!in_case) {
                fail_line("<none>", line_no, "end without case");
            }
            in_case = false;
            case_name[0] = '\0';
            continue;
        }

        if (!in_case) {
            fail_line("<none>", line_no, "command outside case");
            continue;
        }

        if (strcmp(p, "mode record") == 0) {
            combo_recognizer_start_recording(&rec);
        } else if (strcmp(p, "reset") == 0) {
            combo_recognizer_reset(&rec);
        } else if (strncmp(p, "target ", 7) == 0) {
            const char *arg = p + 7;
            if (strcmp(arg, "none") == 0) {
                combo_recognizer_set_target(&rec, NULL);
            } else {
                combo_t target;
                if (!combo_parse(arg, strlen(arg), &target)) {
                    fail_line(case_name, line_no, "failed to parse target: %s", arg);
                } else {
                    combo_recognizer_set_target(&rec, &target);
                }
            }
        } else if (strncmp(p, "down ", 5) == 0 || strncmp(p, "up ", 3) == 0) {
            bool is_down = (p[0] == 'd');
            const char *args = is_down ? (p + 5) : (p + 3);
            int64_t time_ms = 0;
            int32_t key = 0;
            char kw[32] = "";
            char ev_str[32] = "";
            int n = sscanf(args, "%" SCNd64 " %" SCNd32 " %31s %31s", &time_ms, &key, kw, ev_str);
            combo_event_t expected = COMBO_EVENT_NONE;
            if (n == 4) {
                if (strcmp(kw, "expect") != 0 || !parse_event_name(ev_str, &expected)) {
                    fail_line(case_name, line_no, "invalid expect clause");
                    continue;
                }
            } else if (n != 2) {
                fail_line(case_name, line_no, "invalid down/up syntax");
                continue;
            }
            combo_event_t actual = combo_recognizer_feed(&rec, time_ms, key, is_down);
            if (actual != expected) {
                fail_line(case_name, line_no, "feed(%s %" PRId64 " %" PRId32 ") = %s, expected %s",
                          is_down ? "down" : "up", time_ms, key, event_name(actual),
                          event_name(expected));
            }
        } else if (strncmp(p, "recorded ", 9) == 0) {
            const char *expected = (strcmp(p + 9, "empty") == 0) ? "" : (p + 9);
            combo_t got;
            combo_recognizer_recorded(&rec, &got);
            char buf[COMBO_TEXT_MAX];
            int len = combo_format(&got, buf, sizeof(buf));
            if (len < 0 || strcmp(buf, expected) != 0) {
                fail_line(case_name, line_no, "recorded = '%s' (rc=%d), expected '%s'",
                          len >= 0 ? buf : "<err>", len, expected);
            }
        } else if (strncmp(p, "recorded_presses ", 17) == 0) {
            combo_press_t expected[COMBO_MAX_PRESSES];
            size_t exp_len = 0;
            if (!parse_press_list(p + 17, expected, COMBO_MAX_PRESSES, &exp_len)) {
                fail_line(case_name, line_no, "invalid recorded_presses syntax");
                continue;
            }
            combo_t got;
            combo_recognizer_recorded(&rec, &got);
            bool match = ((size_t)got.len == exp_len);
            for (size_t i = 0; match && i < exp_len; i++) {
                if (got.presses[i].key != expected[i].key ||
                    got.presses[i].kind != expected[i].kind ||
                    got.presses[i].depth != expected[i].depth ||
                    got.presses[i].with_previous != expected[i].with_previous) {
                    match = false;
                }
            }
            if (!match) {
                fail_line(case_name, line_no,
                          "recorded_presses mismatch (got len=%u, expected %zu)", (unsigned)got.len,
                          exp_len);
            }
        } else if (strncmp(p, "validate_recorded ", 18) == 0) {
            uint32_t expected = 0;
            if (!parse_flags(p + 18, &expected)) {
                fail_line(case_name, line_no, "invalid validation flags");
                continue;
            }
            combo_t got;
            combo_recognizer_recorded(&rec, &got);
            uint32_t actual = combo_validate(&got);
            if (actual != expected) {
                fail_line(case_name, line_no, "validate_recorded = 0x%x, expected 0x%x", actual,
                          expected);
            }
        } else if (strncmp(p, "parse_ok ", 9) == 0) {
            const char *text = p + 9;
            combo_t parsed;
            if (!combo_parse(text, strlen(text), &parsed)) {
                fail_line(case_name, line_no, "expected parse_ok for '%s'", text);
            } else {
                char buf[COMBO_TEXT_MAX];
                int len = combo_format(&parsed, buf, sizeof(buf));
                if (len < 0 || strcmp(buf, text) != 0) {
                    fail_line(case_name, line_no, "round-trip format('%s') = '%s' (rc=%d)", text,
                              len >= 0 ? buf : "<err>", len);
                }
            }
        } else if (strncmp(p, "validate_parsed ", 16) == 0) {
            char text[256] = "";
            char flags_str[128] = "";
            if (sscanf(p + 16, "%255s %127s", text, flags_str) != 2) {
                fail_line(case_name, line_no, "invalid validate_parsed syntax");
                continue;
            }
            uint32_t expected = 0;
            if (!parse_flags(flags_str, &expected)) {
                fail_line(case_name, line_no, "invalid flags in validate_parsed");
                continue;
            }
            combo_t parsed;
            if (!combo_parse(text, strlen(text), &parsed)) {
                fail_line(case_name, line_no, "validate_parsed failed to parse '%s'", text);
                continue;
            }
            uint32_t actual = combo_validate(&parsed);
            if (actual != expected) {
                fail_line(case_name, line_no, "validate('%s') = 0x%x, expected 0x%x", text, actual,
                          expected);
            }
        } else if (strncmp(p, "validate_presses ", 17) == 0) {
            char list_str[384] = "";
            char flags_str[128] = "";
            if (sscanf(p + 17, "%383s %127s", list_str, flags_str) != 2) {
                fail_line(case_name, line_no, "invalid validate_presses syntax");
                continue;
            }
            combo_press_t presses[32];
            size_t press_len = 0;
            uint32_t expected = 0;
            if (!parse_press_list(list_str, presses, 32, &press_len) ||
                !parse_flags(flags_str, &expected)) {
                fail_line(case_name, line_no, "invalid validate_presses args");
                continue;
            }
            uint32_t actual = combo_validate_presses(presses, press_len);
            if (actual != expected) {
                fail_line(case_name, line_no, "validate_presses = 0x%x, expected 0x%x", actual,
                          expected);
            }
        } else if (strncmp(p, "format_err ", 11) == 0) {
            combo_press_t presses[32];
            size_t press_len = 0;
            if (!parse_press_list(p + 11, presses, 32, &press_len) ||
                press_len > COMBO_MAX_PRESSES) {
                fail_line(case_name, line_no, "invalid format_err syntax");
                continue;
            }
            combo_t combo = {0};
            combo.len = (uint8_t)press_len;
            for (size_t i = 0; i < press_len; i++) {
                combo.presses[i] = presses[i];
            }
            char buf[COMBO_TEXT_MAX];
            memset(buf, 'X', sizeof(buf));
            int rc = combo_format(&combo, buf, sizeof(buf));
            if (rc >= 0 || buf[0] != '\0') {
                fail_line(case_name, line_no, "expected format_err, got rc=%d buf[0]=0x%02x", rc,
                          (unsigned char)buf[0]);
            }
        } else if (strncmp(p, "target_presses ", 15) == 0) {
            combo_press_t presses[32];
            size_t press_len = 0;
            if (!parse_press_list(p + 15, presses, 32, &press_len) ||
                press_len > COMBO_MAX_PRESSES) {
                fail_line(case_name, line_no, "invalid target_presses syntax");
                continue;
            }
            combo_t target = {0};
            target.len = (uint8_t)press_len;
            for (size_t i = 0; i < press_len; i++) {
                target.presses[i] = presses[i];
            }
            combo_recognizer_set_target(&rec, &target);
        } else {
            fail_line(case_name, line_no, "unknown directive: %s", p);
        }
    }

    fclose(fp);
    if (in_case) {
        fail_line(case_name, line_no, "unterminated case at EOF");
    }

    run_format_buffer_tests();
    run_set_target_reject_tests();

    if (g_failures > 0) {
        fprintf(stderr, "FAILED: %d failure(s) across %d cases\n", g_failures, g_cases);
        return 1;
    }
    printf("PASS: %d cases from %s\n", g_cases, path);
    return 0;
}
