/* Behavioral test of cpp/ws_window.c on Linux. Build and run with run.sh. */
#define _GNU_SOURCE
#include <arpa/inet.h>
#include <errno.h>
#include <fcntl.h>
#include <netinet/in.h>
#include <netinet/tcp.h>
#include <stdio.h>
#include <string.h>
#include <sys/socket.h>
#include <unistd.h>
#include "jni.h"

void Java_io_github_romanvht_byedpi_core_WsWindow_nativeSetEnabled(JNIEnv *, void *, jboolean);
void Java_io_github_romanvht_byedpi_core_WsWindow_nativeAddAddress(JNIEnv *, void *, jbyteArray, jint);

static jsize fake_len(JNIEnv *e, jbyteArray a) { return ((jbyte *) a)[0]; }
static void fake_get(JNIEnv *e, jbyteArray a, jsize s, jsize l, jbyte *b) { memcpy(b, (jbyte *) a + 1 + s, l); }
static const struct JNINativeInterface_ table = { fake_len, fake_get };
static JNIEnv env = &table;

static int fails;
#define CHECK(c, msg) do { if (c) printf("  ok   %s\n", msg); else { printf("  FAIL %s\n", msg); fails++; } } while (0)

static int clamp_of(int fd) { int v = -1; socklen_t l = sizeof v; getsockopt(fd, IPPROTO_TCP, TCP_WINDOW_CLAMP, &v, &l); return v; }

static int listener(int port) {
    int s = socket(AF_INET, SOCK_STREAM, 0); int one = 1;
    setsockopt(s, SOL_SOCKET, SO_REUSEADDR, &one, sizeof one);
    struct sockaddr_in a; memset(&a, 0, sizeof a); a.sin_family = AF_INET;
    a.sin_addr.s_addr = htonl(INADDR_LOOPBACK); a.sin_port = htons(port);
    if (bind(s, (struct sockaddr *) &a, sizeof a) || listen(s, 8)) return -1;
    return s;
}
static int dial(int port, int *rc) {
    int c = socket(AF_INET, SOCK_STREAM, 0); struct sockaddr_in a; memset(&a, 0, sizeof a);
    a.sin_family = AF_INET; a.sin_addr.s_addr = htonl(INADDR_LOOPBACK); a.sin_port = htons(port);
    *rc = connect(c, (struct sockaddr *) &a, sizeof a); return c;
}

int main(void) {
    /* Port 443 is needed because the hook only acts on it; binding it requires root (CI uses sudo). */
    int port = 443; int l = listener(port);
    if (l < 0) { printf("cannot bind 443 here (not root); skipping port-443 cases\n"); return 77; }
    jbyte v4[5] = { 4, 127, 0, 0, 1 };
    int rc, c, base;

    printf("[1] feature disabled: connect is a pure pass-through\n");
    c = dial(port, &rc); base = clamp_of(c);
    CHECK(rc == 0, "connect succeeds"); printf("       baseline clamp of an untouched socket: %d\n", base); CHECK(base != 1152, "not clamped to the minimum"); close(c);

    printf("[2] enabled but address not registered: no clamp (domain-aware: unknown IPs untouched)\n");
    Java_io_github_romanvht_byedpi_core_WsWindow_nativeSetEnabled(&env, 0, 1);
    c = dial(port, &rc); CHECK(rc == 0, "connect succeeds"); CHECK(clamp_of(c) != 1152, "no clamp"); close(c);

    printf("[3] registered address on :443: clamp armed before connect\n");
    Java_io_github_romanvht_byedpi_core_WsWindow_nativeAddAddress(&env, 0, (jbyteArray) v4, 300);
    c = dial(port, &rc); int armed = clamp_of(c);
    CHECK(rc == 0, "connect succeeds"); CHECK(armed > 0 && armed < 10000, "clamp is small (kernel-floored)");
    printf("       observed clamp right after connect: %d bytes\n", armed);

    printf("[4] released after the handshake phase (~1.5s), connection survives\n");
    usleep(1900 * 1000);
    int released = clamp_of(c); printf("       observed clamp after release: %d\n", released);
    CHECK(released > armed * 100, "clamp raised far above the armed value");
    CHECK(send(c, "x", 1, MSG_NOSIGNAL) == 1, "socket still usable"); close(c);

    printf("[5] non-443 port to a registered address is untouched\n");
    int l2 = listener(8443); c = dial(8443, &rc); CHECK(clamp_of(c) != 1152, "no clamp on 8443"); close(c);

    printf("[6] errno preserved on failed connect\n");
    close(l2); errno = 0; c = dial(8443, &rc); CHECK(rc == -1 && errno == ECONNREFUSED, "ECONNREFUSED passes through"); close(c);

    printf("[7] expiry: a 1s TTL entry stops matching\n");
    Java_io_github_romanvht_byedpi_core_WsWindow_nativeSetEnabled(&env, 0, 0);
    Java_io_github_romanvht_byedpi_core_WsWindow_nativeSetEnabled(&env, 0, 1);
    jbyte v4b[5] = { 4, 127, 0, 0, 1 };
    Java_io_github_romanvht_byedpi_core_WsWindow_nativeAddAddress(&env, 0, (jbyteArray) v4b, 1);
    usleep(1300 * 1000);
    /* the earlier registration had ttl 300s and was refreshed to 1s by the call above (same address, same slot) */
    c = dial(port, &rc); CHECK(clamp_of(c) != 1152, "expired entry no longer clamps"); close(c);

    printf("%s\n", fails ? "RESULT: FAILURES" : "RESULT: all checks passed");
    return fails != 0;
}
