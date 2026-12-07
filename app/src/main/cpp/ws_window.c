/*
 * YouTube WS: limits the TCP receive window of connections to googlevideo.com during the handshake phase.
 *
 * This is NOT the packet level "wssize" of zapret2. Android apps cannot rewrite TCP headers on the wire,
 * the only kernel control over the advertised window of a socket is TCP_WINDOW_CLAMP. It is set before
 * connect(), so the kernel also derives the window and window scale of the SYN from it, and it is raised
 * again after WS_RELEASE_MS. The window scale chosen for the SYN stays, which caps the window of the
 * rest of the connection at 64 KiB. The kernel enforces a minimum clamp of a few KiB, so the window can
 * not be 1 byte as with wsize=1.
 *
 * Domain awareness: the Kotlin DNS engine registers the addresses it resolved for googlevideo.com and its
 * subdomains (with their TTL). Connections are matched by address, so nothing is hardcoded.
 */
#define _GNU_SOURCE
#include <arpa/inet.h>
#include <errno.h>
#include <jni.h>
#include <netinet/in.h>
#include <netinet/tcp.h>
#include <pthread.h>
#include <stdint.h>
#include <string.h>
#include <sys/socket.h>
#include <time.h>
#include <unistd.h>

#define WS_PORT 443
#define WS_MAX_ADDRS 1024
#define WS_MAX_FDS 8192
#define WS_CLAMP_REQUEST 1
#define WS_RELEASE_MS 1500
#define WS_RELEASED_CLAMP (65535 << 14)
#define WS_SCAN_US (100 * 1000)

extern int __real_connect(int fd, const struct sockaddr *addr, socklen_t len);

struct ws_addr {
    unsigned char ip[16];
    int64_t expires;
};

static pthread_mutex_t ws_lock = PTHREAD_MUTEX_INITIALIZER;
static volatile int ws_enabled;
static struct ws_addr ws_addrs[WS_MAX_ADDRS];
static int ws_addr_next;
static int64_t ws_armed[WS_MAX_FDS];
static int ws_armed_count;
static int ws_thread_started;

static int64_t ws_now_ms(void)
{
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (int64_t) ts.tv_sec * 1000 + ts.tv_nsec / 1000000;
}

/* IPv4 addresses are stored in the IPv4-mapped IPv6 form, so both socket families compare equal. */
static void ws_map_v4(unsigned char out[16], const unsigned char v4[4])
{
    memset(out, 0, 16);
    out[10] = 0xff;
    out[11] = 0xff;
    memcpy(out + 12, v4, 4);
}

static int ws_normalize(const struct sockaddr *sa, socklen_t len, unsigned char out[16], int *port)
{
    if (sa->sa_family == AF_INET && len >= sizeof(struct sockaddr_in)) {
        const struct sockaddr_in *a = (const struct sockaddr_in *) sa;
        ws_map_v4(out, (const unsigned char *) &a->sin_addr);
        *port = ntohs(a->sin_port);
        return 1;
    }
    if (sa->sa_family == AF_INET6 && len >= sizeof(struct sockaddr_in6)) {
        const struct sockaddr_in6 *a = (const struct sockaddr_in6 *) sa;
        memcpy(out, &a->sin6_addr, 16);
        *port = ntohs(a->sin6_port);
        return 1;
    }
    return 0;
}

static int ws_match(const unsigned char ip[16])
{
    int found = 0;
    int64_t now = ws_now_ms();
    pthread_mutex_lock(&ws_lock);
    for (int i = 0; i < WS_MAX_ADDRS; i++) {
        if (ws_addrs[i].expires > now && memcmp(ws_addrs[i].ip, ip, 16) == 0) {
            found = 1;
            break;
        }
    }
    pthread_mutex_unlock(&ws_lock);
    return found;
}

static void *ws_release_loop(void *arg)
{
    (void) arg;
    for (;;) {
        usleep(WS_SCAN_US);
        pthread_mutex_lock(&ws_lock);
        if (ws_armed_count > 0) {
            int64_t now = ws_now_ms();
            for (int fd = 0; fd < WS_MAX_FDS; fd++) {
                if (ws_armed[fd] != 0 && now - ws_armed[fd] >= WS_RELEASE_MS) {
                    int clamp = WS_RELEASED_CLAMP;
                    ws_armed[fd] = 0;
                    ws_armed_count--;
                    /* The socket may be gone already, then this fails and is ignored. */
                    setsockopt(fd, IPPROTO_TCP, TCP_WINDOW_CLAMP, &clamp, sizeof(clamp));
                }
            }
        }
        pthread_mutex_unlock(&ws_lock);
    }
    return NULL;
}

static void ws_arm(int fd)
{
    pthread_mutex_lock(&ws_lock);
    if (ws_armed[fd] == 0) {
        ws_armed_count++;
    }
    ws_armed[fd] = ws_now_ms();
    if (!ws_thread_started) {
        pthread_t thread;
        if (pthread_create(&thread, NULL, ws_release_loop, NULL) == 0) {
            pthread_detach(thread);
            ws_thread_started = 1;
        }
    }
    pthread_mutex_unlock(&ws_lock);
}

int __wrap_connect(int fd, const struct sockaddr *addr, socklen_t len)
{
    int armed = 0;
    if (ws_enabled && addr && fd >= 0 && fd < WS_MAX_FDS) {
        unsigned char ip[16];
        int port = 0;
        if (ws_normalize(addr, len, ip, &port) && port == WS_PORT && ws_match(ip)) {
            int clamp = WS_CLAMP_REQUEST;
            armed = setsockopt(fd, IPPROTO_TCP, TCP_WINDOW_CLAMP, &clamp, sizeof(clamp)) == 0;
        }
    }

    int result = __real_connect(fd, addr, len);
    int saved = errno;
    if (armed && (result == 0 || saved == EINPROGRESS)) {
        ws_arm(fd);
    }
    errno = saved;
    return result;
}

JNIEXPORT void JNICALL
Java_io_github_romanvht_byedpi_core_WsWindow_nativeSetEnabled(JNIEnv *env, jobject thiz, jboolean enabled)
{
    ws_enabled = enabled ? 1 : 0;
}

JNIEXPORT void JNICALL
Java_io_github_romanvht_byedpi_core_WsWindow_nativeAddAddress(JNIEnv *env, jobject thiz, jbyteArray address, jint ttl_seconds)
{
    jsize size = (*env)->GetArrayLength(env, address);
    if (size != 4 && size != 16) {
        return;
    }
    unsigned char raw[16];
    (*env)->GetByteArrayRegion(env, address, 0, size, (jbyte *) raw);

    struct ws_addr entry;
    if (size == 4) {
        ws_map_v4(entry.ip, raw);
    } else {
        memcpy(entry.ip, raw, 16);
    }
    int64_t now = ws_now_ms();
    entry.expires = now + (int64_t) (ttl_seconds > 0 ? ttl_seconds : 60) * 1000;

    pthread_mutex_lock(&ws_lock);
    int slot = -1;
    for (int i = 0; i < WS_MAX_ADDRS; i++) {
        if (ws_addrs[i].expires > now && memcmp(ws_addrs[i].ip, entry.ip, 16) == 0) {
            slot = i;
            break;
        }
    }
    if (slot < 0) {
        slot = ws_addr_next;
        ws_addr_next = (ws_addr_next + 1) % WS_MAX_ADDRS;
    }
    ws_addrs[slot] = entry;
    pthread_mutex_unlock(&ws_lock);
}
