#ifndef ARTEMIS_IFADDRS_COMPAT_H
#define ARTEMIS_IFADDRS_COMPAT_H

#include_next <ifaddrs.h>

#if defined(__ANDROID__) && __ANDROID_API__ < 24
#ifdef __cplusplus
extern "C" {
#endif
int artemis_compat_getifaddrs(struct ifaddrs **ifap);
void artemis_compat_freeifaddrs(struct ifaddrs *ifa);
#ifdef __cplusplus
}
#endif
#define getifaddrs artemis_compat_getifaddrs
#define freeifaddrs artemis_compat_freeifaddrs
#endif

#endif
