// Linked into the native executables: unbuffered stdout/stderr so the app reads child logs in real time.
// Adapted from DistAI (MIT, https://github.com/alex8819/DistAi, native/unbuffer.c).
#include <stdio.h>
__attribute__((constructor)) static void trinity_unbuffer(void) {
    setvbuf(stdout, NULL, _IONBF, 0);
    setvbuf(stderr, NULL, _IONBF, 0);
}
