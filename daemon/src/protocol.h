#ifndef LOCKEM_PROTOCOL_H
#define LOCKEM_PROTOCOL_H

/* Messages between the daemon and the app. The reasons are in context/decisions.md, step 4.

   Grammar. Every message is one line:

     line    = word *( SP field ) [ SP text ] LF
     word    = 1*16( a-z / "-" )
     field   = 1*255( %x21-7E )
     number  = "0" / ( 1-9 *DIGIT )      no sign, no leading zeros, in the range given below
     package = ALPHA *254( ALPHA / DIGIT / "." / "_" )
     combo   = "-" / the canonical text of combo.c
     daemon  = 16( DIGIT / a-f )         random, chosen once by every daemon process
     text    = 1*511 bytes of UTF-8      only as the last part of `result`

   Exactly one space between parts, none at the ends. LF is the only line end: CR, NUL, TAB and
   other control bytes are not allowed anywhere. A line that is cut by the end of the stream is
   dropped. An unknown word is ignored. A known word with a wrong number of fields, a field that
   breaks its grammar or range, or a line longer than PROTO_LINE_MAX ends the session with
   `bye protocol`. It never changes what is held.

   `package` is stricter than Android's own rule only in the first character, which is always a
   letter there too, except for a name that starts with a dot. Such an app cannot be chosen.

   `text` is Android's own answer. The sender replaces every control byte and every broken UTF-8
   sequence with a space and cuts it to PROTO_TEXT_MAX - 1 bytes at the edge of a character. The
   receiver does the same again instead of ending the session. An empty text is left out.

   Ranges: protocol and version code 0..2147483647, revision, turn and ms 0..9223372036854775807,
   id, sequence and unix seconds 1..4294967295, count 0..PROTO_HELD_LIMIT, the number of apps in
   `config` 0..PROTO_HELD_MAX, code -999999..999999, the only number that may have a minus. */

/* Raised when the meaning of a message changes. Messages marked "frozen" never change: after an
   update the new app uses them to get the apps back from the old daemon. */
#define PROTO_VERSION 1

/* Sizes include the terminating '\n' or '\0'. defs.h has smaller limits (MAX_PKGS, 160 bytes for a
   package, PATTERN_SIZE). They belong to the old module, are not used with this protocol and go
   away with config_t in step 6. */
#define PROTO_LINE_MAX 1024
#define PROTO_PACKAGE_MAX 256
#define PROTO_COMBO_MAX 128
#define PROTO_TEXT_MAX 512
#define PROTO_DAEMON_MAX 17

/* Nothing new is hidden when more apps than this would be held. */
#define PROTO_HELD_MAX 1000
/* What the daemon can hold: its own list and the app's, both full and with nothing in common. When
   it is full, a new app is not added, and nothing that is held is dropped: `held` is ignored with
   `log held-overflow`, `hide` answers failed. The session goes on, and `show` works for any app,
   listed or not, so returning never depends on the count. */
#define PROTO_HELD_LIMIT (2 * PROTO_HELD_MAX)

/* Both ways. From the daemon: an app it still has to return. From the app, not in full mode: an app
   to remember in this mode before `arm`. It only adds. A debt leaves the list
   when `show` ends with ok or gone, or `hide` with gone, and in no other way. */
#define MSG_HELD "held" /* frozen: held <package> */

/* Daemon to app. The greeting is hello, held for every app, alone if it happened, ready. */
/* frozen: hello <protocol> <version code> <mode> <start reason> <daemon> */
#define MSG_HELLO "hello"
/* frozen: alone <daemon> <sequence> <cause>: the daemon began to return the apps by itself. What it
   could not return is in `held`. Repeated in every greeting until the app answers `ack`. It takes
   the next sequence of its own: the app may have answered the trigger before and must still not
   miss this. */
#define MSG_ALONE "alone"
#define MSG_READY "ready" /* frozen: ready <config revision> <has keys 0|1> */
/* frozen: trigger <daemon> <sequence> <turn> <ms> <lock|unlock> <cause>. The turn comes from the
   last `arm`, ms is CLOCK_MONOTONIC. Repeated unchanged until the app answers `ack`. */
#define MSG_TRIGGER "trigger"
#define MSG_RESULT "result" /* frozen: result <id> <ok|gone|failed|unknown> [text] */
/* frozen: stay <count>: refused to leave. Comes after held for every app that is left. */
#define MSG_STAY "stay"
#define MSG_KEY "key"   /* key <ms> <114|115|116> <1 down|0 up> */
#define MSG_KEYS "keys" /* keys <0|1>: the phone's keys disappeared or came back */
#define MSG_LOG "log"   /* log <unix seconds> <i|w|e> <event> <code>, event is LOG_* */

/* App to daemon. The app answers the greeting with its own frozen `hello <protocol> <version
   code>`. Then, to a daemon of the same protocol and mode: config with its apps, held for every
   app of its mode, arm. In return-only sessions: debts of that mode, arm none or unlock, no
   settings and no lock events. Check hello against the caller: root UID 0, light/full UID 2000. */
/* config <revision> <lock combo> <unlock combo> <vibrate 0|1> <auto> <number of apps>, and right
   after it exactly so many `chosen`. The daemon takes all of it at once or nothing. The apps are
   the chosen ones in light and root, for START_COMPUTER. In full there are none. */
#define MSG_CONFIG "config"
#define MSG_CHOSEN "chosen" /* chosen <package> */
#define MSG_ARM "arm"       /* frozen: arm <turn> <none|lock|unlock|both> */
/* frozen: ack <daemon> <sequence>, for a trigger or for alone. The app has taken over: the new
   state and id are on its disk, the return is complete, or the request was refused for good.
   Only those repeats are acknowledged. An unsaved partial or pending return still needs the daemon.
   After ack the app resumes from disk, even if it dies before the first show. */
#define MSG_ACK "ack"
/* hide <id> <package>: failed before the first `arm` of the session and while `alone` waits for its
   `ack`, so an app the daemon has just returned is not hidden by an old command */
#define MSG_HIDE "hide"
#define MSG_SHOW "show" /* frozen: show <id> <package> */
#define MSG_DO "do"     /* do <id> <action>: a fixed list, filled in by step 16 */
#define MSG_FEED "feed" /* feed <off|watch|grab>: grab is repeated to keep it */

/* Both ways, the last line of a session. */
#define MSG_BYE "bye" /* frozen: bye <reason> */

#define MODE_FULL "full"
#define MODE_LIGHT "light"
#define MODE_ROOT "root"

#define START_APP "app"           /* started by Lockem */
#define START_BOOT "boot"         /* started by the root manager's boot script */
#define START_COMPUTER "computer" /* started by the recovery command */

#define TARGET_NONE "none"
#define TARGET_LOCK "lock"
#define TARGET_UNLOCK "unlock"
/* Apps are hidden and Lockem is in view. Two recognizers get the same keys. If both match at
   once, the longer combo wins. If the combos are equal, this means unlock. Auto-lock works only
   with TARGET_LOCK. */
#define TARGET_BOTH "both"

#define CAUSE_COMBO "combo"
#define CAUSE_AUTO "auto"
#define CAUSE_BOOT_KEY "boot-key"
#define CAUSE_COMPUTER "computer"

#define AUTO_NEVER "never"
#define AUTO_SCREEN_OFF "screen-off"
#define AUTO_FIVE_MINUTES_OFF "five-minutes-off"

/* For CAUSE_COMPUTER ask the app before adding anything to held. Use its current list, even
   when empty. Without a reply or after data loss, use the last complete list, which may be
   stale. Always return existing debts. Never scan for other disabled apps. Without a list the app
   sends no ack for the trigger, only for the alone that follows. */

/* ok: Android confirms the new state. gone: the app is not installed. failed: Android refused and
   confirms that nothing changed. unknown: anything else, so the app stays held. */
#define RESULT_OK "ok"
#define RESULT_GONE "gone"
#define RESULT_FAILED "failed"
#define RESULT_UNKNOWN "unknown"

#define FEED_OFF "off"
#define FEED_WATCH "watch"
#define FEED_GRAB "grab"

#define BYE_REPLACED "replaced" /* a newer session of the same mode took over */
#define BYE_BUSY "busy"       /* a daemon of another mode still returns its apps, try again later */
#define BYE_UPGRADE "upgrade" /* a daemon of the app's version is about to start */
/* To a daemon that is not wanted any more: return what is held, then answer `bye mode` and exit. If
   an app did not come back, answer held for each, then `stay`, and keep working. */
#define BYE_MODE "mode"
/* The same, and delete the daemon's files before the answer. */
#define BYE_RESET "reset"
/* The same as reset, but exit even if an app did not come back. Only after the person agreed in
   Full and Root, and in the reset of Light. */
#define BYE_RESET_FORCE "reset-force"
#define BYE_PROTOCOL "protocol" /* the other side broke the rules above */

#define LOG_STARTED "started"
#define LOG_ACTED_ALONE "acted-alone"
#define LOG_COURIER_FAILED "courier-failed"
#define LOG_GRAB_FAILED "grab-failed"
#define LOG_HELD_OVERFLOW "held-overflow"
#define LOG_PM_TIMEOUT "pm-timeout"
#define LOG_STATE_DAMAGED "state-damaged"
#define LOG_STATE_NOT_SAVED "state-not-saved"
#define LOG_UNTRUSTED "untrusted"

/* Every trigger resets the target to none until the app arms it again. An abandoned lock trigger
   restores the target it came from. */

/* Times in milliseconds. */
#define HELLO_TIMEOUT_MS 5000
#define ACK_TIMEOUT_MS 1000 /* then the session counts as dead and a courier is sent */
/* Without an ack since an unlock trigger, the daemon returns the apps itself. A lock trigger is
   dropped after the same time, and the app refuses one that is older. */
#define ALONE_AFTER_MS 10000
#define WRITE_TIMEOUT_MS 1000
#define PM_TIMEOUT_MS 15000     /* one command of Android's package manager, then `unknown` */
#define RESULT_TIMEOUT_MS 20000 /* how long the app waits for `result`, then `unknown` */
/* SIGTERM to SIGKILL when a daemon replaces another one. Longer than any command it may finish. */
#define TERM_TIMEOUT_MS 20000
#define GRAB_RENEW_MS 2000 /* how often the app repeats `feed grab` */
#define GRAB_LEASE_MS 5000 /* without a repeat the keys go back to Android */
/* Silence after which another process kills the daemon, also one stopped by SIGSTOP. Without that
   process there is no grab. Nothing is promised while it is stopped too. */
#define GRAB_WATCHDOG_S 10
#define COURIER_TIMEOUT_MS 5000
#define COURIER_HOLD_MS 60000 /* how long a courier keeps the app awake, at most */
#define BOOT_KEY_WINDOW_MS 6000
#define BOOT_KEY_HOLD_MS 3000

/* The courier: app_process with the daemon's own copy of it in CLASSPATH, never with the installed
   APK. It checks the signing certificate of the app, then hands one end of a socket pair to the
   content provider <package>.link, which only ADB and root may call. */
#define COURIER_CLASS "dev.nalinor.lockem.daemon.Courier"
#define LINK_AUTHORITY_SUFFIX ".link"
#define LINK_METHOD_ATTACH "attach" /* extras: "socket" */
#define LINK_METHOD_HOLD "hold"     /* only keeps the app's process running */

/* Exit codes of the executable, for the app that started it. With EXIT_NOT_ALL trust prints the
   apps, one on a line. Nothing printed: the list is damaged. */
#define EXIT_STARTED 0   /* the daemon is detached and runs, or a running one was told to connect */
#define EXIT_FAILED 1    /* anything without a code of its own */
#define EXIT_USAGE 2     /* wrong arguments */
#define EXIT_UNTRUSTED 3 /* no pinned certificate, or the installed app has another one */
#define EXIT_NOT_ALL 4   /* recover or trust: apps still held, keep old trust and state */
#define EXIT_NO_LIST 5   /* recover: neither Lockem nor the daemon has a list of apps */

/* Wakes a running daemon: look at FILE_RECOVER and call the app now. Means the same in every
   version, like frozen messages. */
#define SIGNAL_WAKE SIGUSR1

/* The daemon's files, %s is the package name. Check existing objects too, including backups and
   temporary files: expected owner, type and permissions, no symlinks or extra hard links. Fail
   closed on mismatch. Never discard unresolved debts on uninstall, signer change or trust. */
#define SHELL_DIR "/data/local/tmp/.lockem-%s"
#define ROOT_DIR "/data/adb/lockem/%s"
#define FILE_LOCK "lock"           /* flock, with the PID, the version and the mode */
#define FILE_SIGNER "signer"       /* SHA-256 of the trusted signing certificate */
#define FILE_COURIER "courier.apk" /* the trusted copy of the courier */
#define FILE_PROGRAM "lockemd"     /* root only: what the boot script runs */
/* In light and root: held, alone, chosen as protocol lines, written before the first `hide` of an
   app and before the first `show` of a return. In root also config and arm, because the boot script
   starts the daemon without the app. No combos in light, no file in full. When it is damaged,
   return held and chosen of the previous copy: that one may miss the last hidden app. */
#define FILE_STATE "state"
/* Empty. The command creates it and wakes or starts the daemon, which sends the trigger first.
   Delete after ack or standalone return. Neither deletion nor ack proves that the apps are back.
   See CAUSE_COMPUTER for the list and the fallback if the app does not answer. */
#define FILE_RECOVER "recover"
/* The answer to that command: where the list came from and every app that has to be in view.
   Written before FILE_RECOVER is deleted, and deleted by the command that has read it. */
#define FILE_TARGETS "targets"

/* The last line of FILE_STATE and of the app's own state files: end <lines before it> <CRC-32 of
   the bytes before it, 8 lower-case hex digits>. */
#define STATE_END "end"

#endif
