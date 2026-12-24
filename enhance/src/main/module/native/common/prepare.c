// Copyright 2026, Asterisk4Magisk contributors
// SPDX-License-Identifier: GPL-3.0

#include "prepare.h"

static uint32_t read32(const uint8_t *bytes) {
    return (uint32_t)bytes[0] | ((uint32_t)bytes[1] << 8) | ((uint32_t)bytes[2] << 16) |
           ((uint32_t)bytes[3] << 24);
}
int ae_networks_valid(const uint32_t *networks, uint32_t count) {
    if (count > AE_MAX_NETWORKS || (count && !networks))
        return 0;
    uint32_t previous = 0;
    for (uint32_t i = 0; i < count; ++i) {
        if (networks[i] <= previous || networks[i] > 0xffffU)
            return 0;
        previous = networks[i];
    }
    return 1;
}
static int valid_request(const struct AePrepare *input) {
    if (!input->netd_instance || input->run_mode < AE_TPROXY || input->run_mode > AE_BPF2SOCKS ||
        !ae_networks_valid(input->networks, input->network_count))
        return 0;
    const struct AePolicy policy = {1,
                                    1,
                                    0,
                                    input->policy_mode,
                                    input->mark_mask,
                                    input->proxy_mark,
                                    input->direct_mark,
                                    input->uid_count,
                                    input->uids,
                                    input->bypass_count,
                                    input->bypass_uids,
                                    0,
                                    NULL};
    return ae_policy_valid(&policy);
}
enum AeResult ae_prepare_decode(const void *memory,
                                size_t length,
                                struct AePrepareStorage *owned,
                                struct AePrepare *output) {
    if (!memory || !owned || !output || length < AE_PREPARE_FIXED_SIZE)
        return AE_INVALID;
    const uint8_t *bytes = memory;
    const uint32_t consumer = read32(bytes + 8), port = read32(bytes + 12);
    if (!port || port > 65535 || (consumer != AE_CONSUMER_VERSION && consumer != 1U))
        return AE_INVALID;
    const uint32_t uid_count = read32(bytes + 28), bypass_count = read32(bytes + 32),
                   network_count = read32(bytes + 36);
    if (uid_count > AE_MAX_UIDS || bypass_count > AE_MAX_UIDS || network_count > AE_MAX_NETWORKS ||
        length != AE_PREPARE_FIXED_SIZE + 4U * ((size_t)uid_count + bypass_count + network_count))
        return AE_INVALID;
    size_t offset = AE_PREPARE_FIXED_SIZE;
    for (uint32_t i = 0; i < uid_count; ++i, offset += 4)
        owned->uids[i] = read32(bytes + offset);
    for (uint32_t i = 0; i < bypass_count; ++i, offset += 4)
        owned->bypass[i] = read32(bytes + offset);
    for (uint32_t i = 0; i < network_count; ++i, offset += 4)
        owned->networks[i] = read32(bytes + offset);
    const struct AePrepare request = {(uint64_t)read32(bytes + 40) |
                                          ((uint64_t)read32(bytes + 44) << 32),
                                      read32(bytes),
                                      read32(bytes + 4),
                                      read32(bytes + 16),
                                      read32(bytes + 20),
                                      read32(bytes + 24),
                                      uid_count,
                                      owned->uids,
                                      bypass_count,
                                      owned->bypass,
                                      network_count,
                                      owned->networks};
    if (!valid_request(&request))
        return AE_INVALID;
    // Only a well-formed request for the retired consumer gets UNSUPPORTED.
    if (consumer != AE_CONSUMER_VERSION)
        return AE_UNSUPPORTED;
    *output = request;
    return AE_OK;
}
