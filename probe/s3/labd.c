// Throwaway probe binary, run as uid 2000 on disposable emulators only.
#define _GNU_SOURCE
#include <arpa/inet.h>
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <linux/input.h>
#include <linux/uinput.h>
#include <netinet/in.h>
#include <poll.h>
#include <signal.h>
#include <stddef.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/ptrace.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/un.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>

static void say(const char *what, int ok) {
  printf("%s %s%s\n", what, ok ? "ok" : "errno=", ok ? "" : strerror(errno));
}

static void context(int fd, char *out, size_t n) {
  socklen_t len = n - 1;
  memset(out, 0, n);
  if (getsockopt(fd, SOL_SOCKET, SO_PEERSEC, out, &len)) strcpy(out, "none");
}

static void peer(const char *tag, int fd) {
  struct ucred c = {0};
  socklen_t n = sizeof c;
  char con[200];
  context(fd, con, sizeof con);
  if (getsockopt(fd, SOL_SOCKET, SO_PEERCRED, &c, &n)) say("peercred", 0);
  printf("%s peer uid=%d pid=%d con=%s\n", tag, c.uid, c.pid, con);
}

// Owner uid of the client end of a loopback connection, from the kernel's tables.
static int tcp_owner(int theirs, int ours) {
  const char *files[] = {"/proc/net/tcp", "/proc/net/tcp6"};
  for (int i = 0; i < 2; i++) {
    FILE *f = fopen(files[i], "r");
    if (!f) { printf("%s errno=%s\n", files[i], strerror(errno)); continue; }
    char line[400];
    while (fgets(line, sizeof line, f)) {
      unsigned lp, rp, st, uid;
      if (sscanf(line, " %*d: %*[0-9A-Fa-f]:%x %*[0-9A-Fa-f]:%x %x %*s %*s %*s %u", &lp, &rp, &st, &uid) == 4 &&
          (int)lp == theirs && (int)rp == ours) { fclose(f); return (int)uid; }
    }
    fclose(f);
  }
  return -1;
}

static int make(const char *kind, const char *name, int server) {
  int tcp = !strcmp(kind, "tcp"), fd = socket(tcp ? AF_INET : AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0), rc;
  if (fd < 0) return -1;
  if (tcp) {
    struct sockaddr_in a = {.sin_family = AF_INET, .sin_port = htons(atoi(name)), .sin_addr.s_addr = htonl(INADDR_LOOPBACK)};
    int one = 1;
    setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, &one, sizeof one);
    rc = server ? bind(fd, (void *)&a, sizeof a) : connect(fd, (void *)&a, sizeof a);
  } else {
    struct sockaddr_un a = {.sun_family = AF_UNIX};
    int abs = !strcmp(kind, "abs");
    strncpy(a.sun_path + abs, name, sizeof a.sun_path - 2);
    socklen_t len = offsetof(struct sockaddr_un, sun_path) + abs + strlen(name) + !abs;
    if (server && !abs) unlink(name);
    rc = server ? bind(fd, (void *)&a, len) : connect(fd, (void *)&a, len);
    if (server && !abs && !rc) chmod(name, 0666);
  }
  if (!rc && server) rc = listen(fd, 8);
  if (rc) { int e = errno; close(fd); errno = e; return -1; }
  return fd;
}

static int serve(const char *kind, const char *name, int seconds) {
  int s = make(kind, name, 1);
  printf("listen %s %s ", kind, name);
  say("", s >= 0);
  if (s < 0) return 1;
  alarm(seconds);
  for (;;) {
    int c = accept4(s, 0, 0, SOCK_CLOEXEC);
    if (c < 0) return 1;
    if (!strcmp(kind, "tcp")) {
      struct sockaddr_in a;
      socklen_t n = sizeof a;
      getpeername(c, (void *)&a, &n);
      printf("accepted tcp peer uid=%d from /proc/net\n", tcp_owner(ntohs(a.sin_port), atoi(name)));
    } else {
      char tag[40];
      snprintf(tag, sizeof tag, "accepted %s", kind);
      peer(tag, c);
    }
    char buf[100] = {0};
    dprintf(c, "from-daemon uid=%d pid=%d\n", getuid(), getpid());
    struct pollfd p = {c, POLLIN, 0};
    if (poll(&p, 1, 2000) > 0 && read(c, buf, sizeof buf - 1) > 0) printf("got %s: %s", kind, buf);
    close(c);
  }
}

static int dial(const char *kind, const char *name) {
  int c = make(kind, name, 0);
  printf("dial %s %s ", kind, name);
  say("", c >= 0);
  if (c < 0) return 0;
  if (strcmp(kind, "tcp")) peer("dialled", c);
  dprintf(c, "from-shell uid=%d\n", getuid());
  char buf[100] = {0};
  if (read(c, buf, sizeof buf - 1) > 0) printf("reply %s", buf);
  return 0;
}

// Hands one end of a connected socket to the app: the native daemon needs no listener.
static int handoff(const char *apk, const char *authority) {
  int v[2];
  if (socketpair(AF_UNIX, SOCK_STREAM, 0, v)) return 1;
  pid_t p = fork();
  if (!p) {
    close(v[0]);
    char num[12];
    snprintf(num, sizeof num, "%d", v[1]);
    setenv("CLASSPATH", apk, 1);
    execl("/system/bin/app_process", "app_process", "/system/bin", "lab.Helper", "fd", authority, num, (char *)0);
    _exit(127);
  }
  close(v[1]);
  int st;
  waitpid(p, &st, 0);
  printf("helper exit=%d\n", WEXITSTATUS(st));
  char buf[200] = {0};
  struct pollfd q = {v[0], POLLIN, 0};
  if (poll(&q, 1, 5000) > 0 && read(v[0], buf, sizeof buf - 1) > 0) printf("handoff got %s", buf);
  else printf("handoff got nothing\n");
  dprintf(v[0], "daemon-answer pid=%d\n", getpid());
  // EOF tells the daemon that the app process died.
  q.revents = 0;
  int r = poll(&q, 1, 15000);
  ssize_t n = r > 0 ? read(v[0], buf, sizeof buf) : -2;
  printf("handoff end poll=%d read=%zd\n", r, n);
  return 0;
}

static int peek(int pid) {
  char path[64], buf[300];
  const char *names[] = {"cmdline", "environ", "mem", "fd"};
  for (int i = 0; i < 4; i++) {
    snprintf(path, sizeof path, "/proc/%d/%s", pid, names[i]);
    int fd = open(path, O_RDONLY);
    printf("peek %s ", names[i]);
    say("", fd >= 0);
    if (fd >= 0) close(fd);
  }
  snprintf(path, sizeof path, "/proc/%d/cmdline", pid);
  int fd = open(path, O_RDONLY);
  ssize_t n = fd < 0 ? 0 : read(fd, buf, sizeof buf - 1);
  for (ssize_t i = 0; i < n; i++) if (!buf[i]) buf[i] = ' ';
  buf[n > 0 ? n : 0] = 0;
  printf("peek cmdline text: %s\n", buf);
  say("peek ptrace", !ptrace(PTRACE_ATTACH, pid, 0, 0) && waitpid(pid, 0, __WALL) == pid && !ptrace(PTRACE_DETACH, pid, 0, 0));
  say("peek signal", !kill(pid, 0));
  return 0;
}

static double uptime(void) {
  struct timespec t;
  clock_gettime(CLOCK_BOOTTIME, &t);
  return t.tv_sec + t.tv_nsec / 1e9;
}

// Detached heartbeat daemon. late: the child is slow to detach and the parent does not wait for it.
// ready: equally slow, but the parent reports only once the child has detached.
static int beat(const char *port, const char *mode) {
  int ready[2];
  if (pipe(ready)) return 1;
  int s = make("tcp", port, 1);
  if (s < 0) { say("beat listen", 0); return 1; }
  pid_t p = fork();
  if (p) {
    char b;
    close(ready[1]);
    if (!strcmp(mode, "ready")) printf("detached=%zd ", read(ready[0], &b, 1));
    printf("beat pid=%d\n", p);
    return 0;
  }
  if (*mode) usleep(200000);
  setsid();
  signal(SIGHUP, SIG_IGN);
  write(ready[1], "", 1);
  close(ready[0]);
  close(ready[1]);
  signal(SIGPIPE, SIG_IGN);
  int null = open("/dev/null", O_RDWR);
  for (int i = 0; i < 3; i++) dup2(null, i);
  for (;;) {
    int c = accept(s, 0, 0);
    if (c < 0) continue;
    dprintf(c, "pid=%d ppid=%d up=%.1f\n", getpid(), getppid(), uptime());
    close(c);
  }
}

static int keysrc(void) {
  int u = open("/dev/uinput", O_WRONLY);
  say("open uinput", u >= 0);
  if (u < 0) return 1;
  int codes[] = {KEY_VOLUMEUP, KEY_VOLUMEDOWN, KEY_POWER};
  ioctl(u, UI_SET_EVBIT, EV_KEY);
  for (int i = 0; i < 3; i++) ioctl(u, UI_SET_KEYBIT, codes[i]);
  struct uinput_setup d = {.id = {.bustype = BUS_VIRTUAL, .vendor = 1, .product = 1}};
  strcpy(d.name, "lab-keys");
  if (ioctl(u, UI_DEV_SETUP, &d) || ioctl(u, UI_DEV_CREATE)) { say("create uinput", 0); return 1; }
  printf("keysrc ready pid=%d\n", getpid());
  char line[40];
  while (fgets(line, sizeof line, stdin)) {
    char how;
    int code;
    if (sscanf(line, "%c %d", &how, &code) != 2) continue;
    struct input_event e[2] = {{.type = EV_KEY, .code = code, .value = how == 'd'}, {.type = EV_SYN}};
    printf("%.3f sent %c %d rc=%zd\n", uptime(), how, code, write(u, e, sizeof e));
  }
  return 0;
}

static volatile sig_atomic_t toggle;
static void on_usr1(int s) { (void)s; toggle = 1; }

// mode own: only the lab device; all: every device that has one of the three keys; watch: never grabs.
static int grab(const char *mode, int seconds) {
  struct pollfd p[32];
  int n = 0, held = strcmp(mode, "watch") != 0, seen = 0;
  DIR *d = opendir("/dev/input");
  if (!d) { say("opendir", 0); return 1; }
  struct dirent *e;
  while ((e = readdir(d)) && n < 32) {
    if (strncmp(e->d_name, "event", 5)) continue;
    char path[300], name[100] = "?";
    unsigned char bits[KEY_MAX / 8 + 1] = {0}, down[KEY_MAX / 8 + 1] = {0};
    snprintf(path, sizeof path, "/dev/input/%s", e->d_name);
    int fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd < 0) { printf("open %s errno=%s\n", path, strerror(errno)); continue; }
    ioctl(fd, EVIOCGNAME(sizeof name), name);
    ioctl(fd, EVIOCGBIT(EV_KEY, sizeof bits), bits);
#define HAS(a, k) ((a)[(k) / 8] >> ((k) % 8) & 1)
    int keys = HAS(bits, KEY_VOLUMEUP) || HAS(bits, KEY_VOLUMEDOWN) || HAS(bits, KEY_POWER);
    int take = keys && (strcmp(mode, "all") ? !strcmp(name, "lab-keys") : 1);
    printf("open %s ok name=%s keys=%d take=%d\n", path, name, keys, take);
    if (!take) { close(fd); continue; }
    ioctl(fd, EVIOCGKEY(sizeof down), down);
    printf("already down: up=%d down=%d power=%d\n", HAS(down, KEY_VOLUMEUP), HAS(down, KEY_VOLUMEDOWN), HAS(down, KEY_POWER));
    if (held) say("EVIOCGRAB", !ioctl(fd, EVIOCGRAB, 1));
    p[n++] = (struct pollfd){fd, POLLIN, 0};
  }
  struct sigaction sa = {.sa_handler = on_usr1};
  sigaction(SIGUSR1, &sa, 0);
  if (seconds) alarm(seconds);
  printf("grab ready pid=%d uid=%d devices=%d\n", getpid(), getuid(), n);
  while (n) {
    int r = poll(p, n, -1);
    if (toggle) {
      toggle = 0;
      held = !held;
      for (int i = 0; i < n; i++) say(held ? "regrab" : "release", !ioctl(p[i].fd, EVIOCGRAB, held));
      printf("toggled held=%d\n", held);
    }
    if (r <= 0) continue;
    for (int i = 0; i < n; i++) {
      struct input_event ev;
      if (!p[i].revents) continue;
      if (read(p[i].fd, &ev, sizeof ev) != sizeof ev) { say("read", 0); return 1; }
      if (ev.type == EV_KEY) printf("%.3f #%d key %d value %d held=%d\n", uptime(), ++seen, ev.code, ev.value, held);
    }
  }
  return 0;
}

int main(int c, char **v) {
  setvbuf(stdout, 0, _IOLBF, 0);
  signal(SIGPIPE, SIG_IGN);
  if (c == 5 && !strcmp(v[1], "serve")) return serve(v[2], v[3], atoi(v[4]));
  if (c == 4 && !strcmp(v[1], "dial")) return dial(v[2], v[3]);
  if (c == 4 && !strcmp(v[1], "handoff")) return handoff(v[2], v[3]);
  if (c >= 3 && !strcmp(v[1], "peek")) return peek(atoi(v[2]));
  if (c == 3 && !strcmp(v[1], "beat")) return beat(v[2], "");
  if (c == 4 && !strcmp(v[1], "beat")) return beat(v[2], v[3]);
  if (c == 2 && !strcmp(v[1], "keysrc")) return keysrc();
  if (c == 4 && !strcmp(v[1], "grab")) return grab(v[2], atoi(v[3]));
  return 2;
}
