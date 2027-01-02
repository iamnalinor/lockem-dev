/* Tiny static test binary: prints its uid so CI can confirm who ran it. */
#include <stdio.h>
#include <unistd.h>
int main(void) { printf("native-exec-ok uid=%d\n", (int)getuid()); return 0; }
