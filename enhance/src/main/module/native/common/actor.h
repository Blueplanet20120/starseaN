// Copyright 2026, Asterisk4Magisk contributors
// SPDX-License-Identifier: GPL-3.0

#pragma once
#include "prepare.h"
#include "failure.h"

enum AePhase {
    AE_STATE_IDLE = 0,
    AE_STATE_PREPARED = 1,
    AE_STATE_ACTIVE = 2,
    AE_STATE_DRAINING = 3
};
#define AE_MARK_MASK 0x61000000U
#define AE_PROXY_MARK 0x21000000U
#define AE_DIRECT_MARK 0x41000000U
#define AE_MAX_DNS_ROUTES 64U
struct AeDnsRoute {
    uint32_t network_id, original_mark, family, scope_id;
    uint8_t address[16];
};
struct AeActorBackend {
    void *opaque;
    // create: 0 success, 1 collision, other failure. owned is set immediately
    // after exclusive reservation, even if subsequent configuration fails.
    int (*create)(void *, uint32_t network_id, uint32_t cache_id, uint32_t *owned);
    int (*destroy)(void *, uint32_t cache_id);
    uint32_t (*inflight)(void *);
    uint64_t (*now_ms)(void *); // CLOCK_MONOTONIC; UINT64_MAX on clock failure.
    // Sorted original resolver networks; count on success, negative on error.
    // Optional for an explicit network list; required for discovery.
    int (*networks)(void *, uint32_t *, uint32_t capacity);
    // Exact original config/mark for one already reserved network/cache pair.
    int (*routes)(
        void *, uint32_t network_id, uint32_t cache_id, struct AeDnsRoute *, uint32_t capacity);
    // Optional thread-local detail from the immediately preceding backend call.
    struct AeFailure (*failure)(void *);
    // Validate inventory and configuration in one operation. No snapshots may
    // be reused across separate ACTIVATE/CHECK requests.
    int (*validate)(void *, const struct AeCacheBinding *, uint32_t count, uint32_t discovered);
    // Arm query completion after the reader handoff. Called by the
    // writer or the last retiring reader; must be thread-safe and nonblocking.
    void (*drain_wait)(void *);
};
// All actor methods run on one background writer. Resolver readers use store.
#ifdef __cplusplus
extern "C" {
#endif
size_t ae_actor_size(void);
int ae_actor_init(void *,
                  void *store,
                  uint64_t netd_instance,
                  uint32_t seed,
                  uint32_t modes,
                  const struct AeActorBackend *);
// The input must be the validated result of ae_prepare_decode.
enum AeResult ae_actor_prepare(void *,
                               uint64_t connection,
                               const struct AeWireHeader *,
                               const struct AePrepare *);
enum AeResult ae_actor_control_until(void *,
                                     uint64_t connection,
                                     const struct AeWireHeader *,
                                     uint64_t now_ms,
                                     uint64_t request_deadline);
void ae_actor_disconnect(void *, uint64_t connection);
void ae_actor_reap(void *);
uint32_t ae_actor_phase(const void *);
uint32_t ae_actor_resource_count(const void *);
struct AeFailure ae_actor_failure(const void *);
// Borrowed until the next actor operation. A prepared offline policy has zero routes.
const struct AeDnsRoute *ae_actor_routes(const void *, uint32_t *count);
#ifdef __cplusplus
}
#endif
