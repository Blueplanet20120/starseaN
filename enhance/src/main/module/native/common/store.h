// Copyright 2026, Asterisk4Magisk contributors
// SPDX-License-Identifier: GPL-3.0

#pragma once
#include "policy.h"
#include <stddef.h>

#ifdef __cplusplus
extern "C" {
#endif
// Single writer. Reserve before resolver work, then stage an immutable copy.
// A busy store arms a completion notification without consuming a generation.
int ae_store_reserve(void *store);
int ae_store_stage(void *store, const struct AePolicy *policy);
// Publish the staged slot on ACTIVATE or switch that slot to its guard on CHECK.
void ae_store_publish(void *store, int guard);
// A selected query acquires its reference before the snapshot reader leaves.
enum AeDecision ae_store_apply(void *store,
                               uint64_t instance,
                               struct AeContext *context,
                               void (*retain_query)(void));
void ae_store_revoke(void *store);
// Bind once before publication. The last reader hands off to the query drain.
void ae_store_set_drain_wait(void *store, void (*wait)(void *), void *opaque);
int ae_store_retired_drained(void *store);
void *ae_store_global(void);
#ifdef __cplusplus
}
#endif
