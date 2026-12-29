// Compat getifaddrs/freeifaddrs for Android API < 24 using dlsym (API 24+) with SIOCGIFCONF fallback.
#include <dlfcn.h>
#include <ifaddrs.h>
#include <net/if.h>
#include <netinet/in.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/socket.h>
#include <unistd.h>

#if defined(__ANDROID__) && __ANDROID_API__ < 24
#undef getifaddrs
#undef freeifaddrs

typedef int (*getifaddrs_fn)(struct ifaddrs **);
typedef void (*freeifaddrs_fn)(struct ifaddrs *);

static getifaddrs_fn resolve_getifaddrs(void) {
    static getifaddrs_fn fn = NULL;
    static int resolved = 0;
    if (!resolved) {
        fn = (getifaddrs_fn)dlsym(RTLD_DEFAULT, "getifaddrs");
        resolved = 1;
    }
    return fn;
}

static freeifaddrs_fn resolve_freeifaddrs(void) {
    static freeifaddrs_fn fn = NULL;
    static int resolved = 0;
    if (!resolved) {
        fn = (freeifaddrs_fn)dlsym(RTLD_DEFAULT, "freeifaddrs");
        resolved = 1;
    }
    return fn;
}

int artemis_compat_getifaddrs(struct ifaddrs **ifap) {
    getifaddrs_fn real_fn = resolve_getifaddrs();
    if (real_fn) {
        return real_fn(ifap);
    }

    int fd = socket(AF_INET, SOCK_DGRAM, 0);
    if (fd < 0) return -1;

    struct ifreq reqs[32];
    struct ifconf conf;
    conf.ifc_len = sizeof(reqs);
    conf.ifc_req = reqs;
    if (ioctl(fd, SIOCGIFCONF, &conf) < 0) {
        close(fd);
        return -1;
    }

    int count = conf.ifc_len / (int)sizeof(struct ifreq);
    struct ifaddrs *head = NULL;
    struct ifaddrs *tail = NULL;
    for (int i = 0; i < count; i++) {
        struct ifreq flags_req;
        memset(&flags_req, 0, sizeof(flags_req));
        strncpy(flags_req.ifr_name, reqs[i].ifr_name, IFNAMSIZ - 1);
        if (ioctl(fd, SIOCGIFFLAGS, &flags_req) < 0) continue;

        struct ifaddrs *node = (struct ifaddrs *)calloc(1, sizeof(struct ifaddrs));
        if (!node) continue;
        node->ifa_name = strdup(reqs[i].ifr_name);
        node->ifa_flags = (unsigned int)flags_req.ifr_flags;
        node->ifa_addr = (struct sockaddr *)calloc(1, sizeof(struct sockaddr_storage));
        if (node->ifa_addr) {
            memcpy(node->ifa_addr, &reqs[i].ifr_addr, sizeof(struct sockaddr));
        }
        if (!head) head = node;
        else tail->ifa_next = node;
        tail = node;
    }
    close(fd);
    *ifap = head;
    return 0;
}

void artemis_compat_freeifaddrs(struct ifaddrs *ifa) {
    freeifaddrs_fn real_fn = resolve_freeifaddrs();
    if (real_fn) {
        real_fn(ifa);
        return;
    }
    while (ifa) {
        struct ifaddrs *next = ifa->ifa_next;
        free(ifa->ifa_name);
        free(ifa->ifa_addr);
        free(ifa);
        ifa = next;
    }
}
#endif
