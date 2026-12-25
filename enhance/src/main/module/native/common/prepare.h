// Copyright 2026, Asterisk4Magisk contributors
// SPDX-License-Identifier: GPL-3.0

#pragma once
#include "policy.h"
#include "wire.h"

#define AE_CONSUMER_VERSION 2U
#define AE_PREPARE_FIXED_SIZE 48U
enum AeRunMode { AE_TPROXY = 1, AE_TUN2SOCKS = 2, AE_BPF2SOCKS = 3 };
static inline uint32_t ae_supported_modes(int api) {
    return api >= 30 ? 7U : api >= 26 ? 3U : 0U;
}
struct AePrepareStorage {
    uint32_t uids[AE_MAX_UIDS], bypass[AE_MAX_UIDS], networks[AE_MAX_NETWORKS];
};
struct AePrepare {
    uint64_t netd_instance;
    uint32_t run_mode, policy_mode;
    uint32_t mark_mask, proxy_mark, direct_mark, uid_count;
    const uint32_t *uids;
    uint32_t bypass_count;
    const uint32_t *bypass_uids;
    uint32_t network_count;
    const uint32_t *networks;
};
// A fixed-width, little-endian schema. Unknown/trailing fields are rejected.
// Decode storage is caller-owned and remains valid until its next decode.
#ifdef __cplusplus
extern "C" {
#endif
int ae_networks_valid(const uint32_t *networks, uint32_t count);
enum AeResult
ae_prepare_decode(const void *, size_t, struct AePrepareStorage *, struct AePrepare *);
#ifdef __cplusplus
}
#endif
