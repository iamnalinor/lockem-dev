#ifndef LOCKEM_PROTOCOL_H
#define LOCKEM_PROTOCOL_H

/* Messages between the daemon and the app. The reasons are in context/decisions.md, step 4.

   One message is one line: a word and its arguments, separated by single spaces, ended by '\n'.
   Lines are ASCII, except the free text that ends a `result`. Package names, combos and the words
   below contain no spaces. "-" stands for a missing combo. Numbers are decimal and unsigned.
   An unknown word is ignored. A known word with wrong arguments ends the session. */

/* Raised when the meaning of a message changes. Messages marked "frozen" never change: after an
   update the new app uses them to get the apps back from the old daemon. */
#define PROTO_VERSION 1

/* Sizes include the terminating '\n' or '\0'. A longer line ends the session. */
#define PROTO_LINE_MAX 1024
#define PROTO_PACKAGE_MAX 256
#define PROTO_COMBO_MAX 128
#define PROTO_TEXT_MAX 512
#define PROTO_HELD_MAX 1000

/* Daemon to app. The greeting is hello, held for every app, alone if it happened, ready. */
#define MSG_HELLO "hello"     /* frozen: hello <protocol> <version code> <mode> <start reason> */
#define MSG_HELD "held"       /* frozen: held <package> */
#define MSG_ALONE "alone"     /* frozen: alone <cause>: the daemon returned the apps by itself */
#define MSG_READY "ready"     /* frozen: ready <config revision> <has keys 0|1> */
#define MSG_TRIGGER "trigger" /* frozen: trigger <sequence> <lock|unlock> <cause> */
#define MSG_RESULT "result"   /* frozen: result <id> <ok|gone|failed> [Android's answer] */
#define MSG_KEY "key"         /* key <CLOCK_MONOTONIC ms> <114|115|116> <1 down|0 up> */
#define MSG_KEYS "keys"       /* keys <0|1>: the phone's keys disappeared or came back */
#define MSG_LOG "log"         /* log <unix seconds> <i|w|e> <event> <code> */

/* App to daemon. The app answers the greeting with its own frozen `hello <protocol> <version
   code>`, then config and arm. */
/* config <revision> <lock combo> <unlock combo> <vibrate 0|1> <auto> */
#define MSG_CONFIG "config"
#define MSG_ARM "arm"   /* frozen: arm <none|lock|unlock|both> */
#define MSG_ACK "ack"   /* frozen: ack <sequence>, or ack 0 for alone */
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

#define AUTO_NEVER "never"
#define AUTO_SCREEN_OFF "screen-off"
#define AUTO_FIVE_MINUTES_OFF "five-minutes-off"

#define RESULT_OK "ok"
#define RESULT_GONE "gone"
#define RESULT_FAILED "failed"

#define FEED_OFF "off"
#define FEED_WATCH "watch"
#define FEED_GRAB "grab"

#define BYE_REPLACED "replaced" /* a newer session of the same daemon took over */
#define BYE_UPGRADE "upgrade"   /* a daemon of the app's version is about to start */
#define BYE_MODE "mode"         /* the daemon runs for another mode */
/* Return what is held, delete the root files, answer `bye reset` and exit. If an app did not come
   back, answer `result 0 failed` and stay. The forced form exits anyway. */
#define BYE_RESET "reset"
#define BYE_RESET_FORCE "reset-force"
#define BYE_PROTOCOL "protocol" /* the other side broke the rules above */

/* Every trigger resets the target to none until the app arms it again. An abandoned lock trigger
   restores the target it came from. */

/* Times in milliseconds. */
#define HELLO_TIMEOUT_MS 5000
#define ACK_TIMEOUT_MS 1000 /* then the session counts as dead and a courier is sent */
/* Without an ack since an unlock trigger, the daemon returns the apps itself. */
#define ALONE_AFTER_MS 10000
#define WRITE_TIMEOUT_MS 1000
#define GRAB_RENEW_MS 2000 /* how often the app repeats `feed grab` */
#define GRAB_LEASE_MS 5000 /* without a repeat the keys go back to Android */
#define GRAB_WATCHDOG_S 10 /* alarm(2) that kills a stuck daemon and so frees the keys */
#define COURIER_TIMEOUT_MS 5000
#define COURIER_HOLD_MS 60000 /* how long a courier keeps the app awake, at most */
#define TERM_TIMEOUT_MS 3000  /* SIGTERM to SIGKILL when a daemon replaces another one */
#define BOOT_KEY_WINDOW_MS 6000
#define BOOT_KEY_HOLD_MS 3000

/* The courier: app_process with the APK in CLASSPATH. It hands one end of a socket pair to the
   app's content provider <package>.link, which only ADB and root may call. */
#define COURIER_CLASS "dev.nalinor.lockem.daemon.Courier"
#define LINK_AUTHORITY_SUFFIX ".link"
#define LINK_METHOD_ATTACH "attach" /* extras: "socket" */
#define LINK_METHOD_HOLD "hold"     /* only keeps the app's process running */

/* %s is the package name. */
#define SHELL_LOCK_FILE "/data/local/tmp/.lockem-%s.lock"
#define ROOT_DIR "/data/adb/lockem/%s"

#endif
