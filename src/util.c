#include "defs.h"
#include <stdarg.h>
#include <time.h>
#include <string.h>
#include <stdio.h>
#include <sys/stat.h>
#include <unistd.h>

/* Consume exactly one physical line, including any bytes after a NUL or
   the buffer limit. Never reinterpret the tail as a second setting. */
int read_text_line(FILE *f, char *line, size_t size) {
    size_t n = 0;
    int ch, invalid = 0;
    while ((ch = fgetc(f)) != EOF && ch != '\n') {
        if (!ch || n + 1 >= size)
            invalid = 1;
        else
            line[n++] = (char)ch;
    }
    if (invalid) return -1;
    if (ch == EOF && (!n || ferror(f))) return 0;
    if (n && line[n - 1] == '\r') n--;
    line[n] = 0;
    return 1;
}

volatile sig_atomic_t g_stop;

int stop_requested(void) {
    if (!g_stop && access(DISABLE_FILE, F_OK) == 0) g_stop = 1;
    return g_stop;
}

/* Keep the on-disk log bounded so it can never eat storage: cap size, keep one
   rotated backup (.1). Never mirror sensitive diagnostics to logcat. */
#define LOG_MAX_BYTES (256 * 1024)

static FILE *g_logf = NULL;
static int g_count = 0;
static int g_no_rotate = 0;

static void rotate_if_needed(void) {
    if (g_no_rotate) return;
    struct stat st;
    if (stat(LOG_FILE, &st) == 0 && st.st_size > LOG_MAX_BYTES) {
        if (g_logf) {
            fclose(g_logf);
            g_logf = NULL;
        }
        rename(LOG_FILE, LOG_FILE ".1"); /* overwrite previous backup */
        g_logf = fopen(LOG_FILE, "ae");
    }
}

/* For forked helpers that share the daemon's log FILE*: never rotate, or the
   daemon would keep writing to the renamed .1 file and stop rotating. */
void log_no_rotate(void) {
    g_no_rotate = 1;
}

void log_init(void) {
    rotate_if_needed();
    if (!g_logf) g_logf = fopen(LOG_FILE, "ae");
}

void log_msg(const char *fmt, ...) {
    char msg[1024];
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(msg, sizeof(msg), fmt, ap);
    va_end(ap);

    if (!g_logf) g_logf = fopen(LOG_FILE, "ae");
    if (g_logf) {
        char ts[32];
        time_t t = time(NULL);
        struct tm tm;
        localtime_r(&t, &tm);
        strftime(ts, sizeof(ts), "%Y-%m-%d %H:%M:%S", &tm);
        fprintf(g_logf, "[%s] %s\n", ts, msg);
        fflush(g_logf);
    }

    if (++g_count >= 50) {
        g_count = 0;
        rotate_if_needed();
    }
}
