/* Included before every file of test_program.c: the program on a computer, in the current folder.
 */
#include "protocol.h"
#undef SHELL_DIR
#define SHELL_DIR "./.lockem-%s"
#undef PROTO_HELD_MAX
#define PROTO_HELD_MAX 4
#define SYSTEM_BIN "./bin"
#define RECOVER_WAIT_MS 12000
#define RECOVER_CHECK_MS 1000
#undef PM_TIMEOUT_MS
#define PM_TIMEOUT_MS 4000
#define SHELL_UID getuid()
