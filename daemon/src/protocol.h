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

   `text` is Android's own answer. The sender replaces every control byte and every broken UTF-8
   sequence with a space and cuts it to PROTO_TEXT_MAX - 1 bytes at the edge of a character. The
   receiver does the same again instead of ending the session. An empty text is left out.

   Ranges: protocol and version code 0..2147483647, revision, turn and ms 0..9223372036854775807,
   id and sequence 1..4294967295, count 0..PROTO_HELD_LIMIT, code -999999..999999, the only number
   that may have a minus. */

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
/* What the daemon can hold: its own list and the app's, both full and with nothing in common.
   Returning never depends on the count. */
#define PROTO_HELD_LIMIT (2 * PROTO_HELD_MAX)

/* Both ways. From the daemon: an app it still has to return. From the app: an app to remember, sent
   for every held app after `ready` and before `arm`. It only adds. An app leaves the daemon's list
   when `show` ends with ok or gone, or `hide` with gone, and in no other way. */
#define MSG_HELD "held" /* frozen: held <package> */

/* Daemon to app. The greeting is hello, held for every app, alone if it happened, ready. */
/* frozen: hello <protocol> <version code> <mode> <start reason> <daemon> */
#define MSG_HELLO "hello"
/* frozen: alone <daemon> <sequence> <cause>: the daemon began to return the apps by itself. What it
   could not return is in `held`. Repeated in every greeting until the app answers `ack`. */
#define MSG_ALONE "alone"
#define MSG_READY "ready" /* frozen: ready <config revision> <has keys 0|1> */
/* frozen: trigger <daemon> <sequence> <turn> <ms> <lock|unlock> <cause>. The turn comes from the
   last `arm`, ms is CLOCK_MONOTONIC. Repeated unchanged until the app answers `ack`. */
#define MSG_TRIGGER "trigger"
#define MSG_RESULT "result" /* frozen: result <id> <ok|gone|failed|unknown> [text] */
#define MSG_STAY "stay" /* frozen: stay <count>: refused to leave, so many apps are still held */
#define MSG_KEY "key"   /* key <ms> <114|115|116> <1 down|0 up> */
#define MSG_KEYS "keys" /* keys <0|1>: the phone's keys disappeared or came back */
#define MSG_LOG "log"   /* log <unix seconds> <i|w|e> <event> <code> */

/* App to daemon. The app answers the greeting with its own frozen `hello <protocol> <version
   code>`, then config, held for every app, arm. */
/* config <revision> <lock combo> <unlock combo> <vibrate 0|1> <auto> */
#define MSG_CONFIG "config"
#define MSG_ARM "arm" /* frozen: arm <turn> <none|lock|unlock|both> */
/* frozen: ack <daemon> <sequence>, for a trigger or for alone. The app has taken over: the new
   state is on its disk, or the request is refused for good. A repeat is acknowledged again. */
#define MSG_ACK "ack"
#define MSG_HIDE "hide" /* hide <id> <package> */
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
#define START_COMPUTER "computer" /* started by the recovery command: return everything */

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

/* ok: Android confirms the new state. gone: the app is not installed. failed: Android refused and
   confirms that nothing changed. unknown: anything else, so the app stays held. */
#define RESULT_OK "ok"
#define RESULT_GONE "gone"
#define RESULT_FAILED "failed"
#define RESULT_UNKNOWN "unknown"

#define FEED_OFF "off"
#define FEED_WATCH "watch"
#define FEED_GRAB "grab"

#define BYE_REPLACED "replaced" /* a newer session of the same daemon took over */
#define BYE_UPGRADE "upgrade"   /* a daemon of the app's version is about to start */
/* Return what is held, then answer `bye mode` and exit. If an app did not come back, answer `stay`
   and keep working. */
#define BYE_MODE "mode"
/* The same, and delete the daemon's files before the answer. */
#define BYE_RESET "reset"
/* The same as reset, but exit even if an app did not come back. Only after the person agreed in
   Full and Root, and in the reset of Light. */
#define BYE_RESET_FORCE "reset-force"
#define BYE_PROTOCOL "protocol" /* the other side broke the rules above */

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
#define GRAB_WATCHDOG_S 10 /* alarm(2) that kills a stuck daemon and so frees the keys */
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

/* Exit codes of the executable, for the app that started it. */
#define EXIT_STARTED 0   /* the daemon is detached and runs, or a running one was told to connect */
#define EXIT_FAILED 1    /* anything without a code of its own */
#define EXIT_USAGE 2     /* wrong arguments */
#define EXIT_UNTRUSTED 3 /* no pinned certificate, or the installed app has another one */

/* The daemon's files, %s is the package name. Only shell or root can open the directories. */
#define SHELL_DIR "/data/local/tmp/.lockem-%s"
#define ROOT_DIR "/data/adb/lockem/%s"
#define FILE_LOCK "lock"           /* flock, with the PID and the version */
#define FILE_SIGNER "signer"       /* SHA-256 of the trusted signing certificate */
#define FILE_COURIER "courier.apk" /* the trusted copy of the courier */
#define FILE_PROGRAM "lockemd"     /* root only: what the boot script runs */
#define FILE_STATE "state"         /* root only: config, arm, held, alone as protocol lines */

/* The last line of FILE_STATE and of the app's own state files: end <lines before it> <CRC-32 of
   the bytes before it, 8 lower-case hex digits>. */
#define STATE_END "end"

#endif
