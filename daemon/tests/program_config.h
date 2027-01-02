/* Included before every file of test_program.c: the program on a computer, in the current folder.
 */
#include "protocol.h"
#undef SHELL_DIR
#define SHELL_DIR "./.lockem-%s"
#undef PROTO_HELD_MAX
#define PROTO_HELD_MAX 4
#define SYSTEM_BIN "./bin"
#define RECOVER_WAIT_MS 20000
#define SHELL_UID getuid()
