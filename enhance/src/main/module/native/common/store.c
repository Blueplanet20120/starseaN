// Copyright 2026, Asterisk4Magisk contributors
// SPDX-License-Identifier: GPL-3.0

#include "store.h"

#include <stdatomic.h>

#define AE_STORE_EMPTY 0U
#define AE_WAITING (1U << 31)
#define AE_SLOTS 2U
struct AePolicyStorage {
    uint32_t uids[AE_MAX_UIDS], bypass[AE_MAX_UIDS];
    struct AeCacheBinding caches[AE_MAX_NETWORKS];
};
struct AeStore {
    // active is a one-based view index, zero when withdrawn. Each slot has
    // a normal view and a guard at index + AE_SLOTS, sharing immutable UIDs.
    _Atomic uint32_t active;
    _Atomic uint32_t readers[2 * AE_SLOTS];
    uint32_t reserved; // Writer only, unchanged from PREPARE through the last CHECK.
    void (*drain_wait)(void *);
    void *opaque;
    struct AePolicy views[2 * AE_SLOTS];
    struct AePolicyStorage slots[AE_SLOTS];
};
static struct AeStore global_store;
void *ae_store_global(void) {
    return &global_store;
}
void ae_store_set_drain_wait(void *memory, void (*wait)(void *), void *opaque) {
    struct AeStore *store = memory;
    store->drain_wait = wait;
    store->opaque = opaque;
}
static void reader_done(struct AeStore *store, uint32_t view) {
    // Piggyback the waiter bit on the existing decrement. No extra load or
    // exchange on the normal DNS path, including the last uncontended reader.
    if (atomic_fetch_sub(&store->readers[view], 1) == (AE_WAITING | 1U) &&
        (atomic_fetch_and(&store->readers[view], ~AE_WAITING) & AE_WAITING))
        store->drain_wait(store->opaque);
}
static uint32_t guard_view(uint32_t slot) {
    return slot + AE_SLOTS;
}
static int view_drained(struct AeStore *store, uint32_t view) {
    uint32_t readers = atomic_load(&store->readers[view]);
    while (readers) {
        if (!store->drain_wait || (readers & AE_WAITING))
            return 0;
        // A concurrent final decrement either sees the bit or makes this
        // compare fail with zero. No timer is needed to retry a busy PREPARE.
        if (atomic_compare_exchange_strong(&store->readers[view], &readers,
                                           readers | AE_WAITING))
            return 0;
    }
    return 1;
}
static int slot_available(struct AeStore *store, uint32_t slot, int arm) {
    const uint32_t guard = guard_view(slot);
    if (arm)
        return view_drained(store, slot) && view_drained(store, guard);
    return !atomic_load(&store->readers[slot]) && !atomic_load(&store->readers[guard]);
}
static uint32_t find_slot(struct AeStore *store) {
    const uint32_t active = atomic_load(&store->active);
    // First try all eligible slots without arming a needless wakeup. If all
    // are pinned, recheck while arming each possible handoff.
    for (int arm = 0; arm <= 1; ++arm) {
        for (uint32_t slot = 0; slot < AE_SLOTS; ++slot) {
            if (active && (active - 1U) % AE_SLOTS == slot)
                continue;
            if (slot_available(store, slot, arm))
                return slot;
        }
    }
    return AE_SLOTS;
}
int ae_store_retired_drained(void *memory) {
    struct AeStore *store = memory;
    // Only a zero-cache guard can remain published during release. All old
    // cache readers must leave, but only one writable slot is needed next.
    for (uint32_t slot = 0; slot < AE_SLOTS; ++slot)
        if (!view_drained(store, slot))
            return 0;
    return find_slot(store) != AE_SLOTS;
}
int ae_store_reserve(void *memory) {
    struct AeStore *store = memory;
    store->reserved = find_slot(store);
    return store->reserved != AE_SLOTS;
}
int ae_store_stage(void *memory, const struct AePolicy *policy) {
    if (!ae_policy_valid(policy))
        return 0;
    struct AeStore *store = memory;
    const uint32_t target = store->reserved;
    struct AePolicyStorage *slot = &store->slots[target];
    for (uint32_t i = 0; i < policy->uid_count; ++i)
        slot->uids[i] = policy->uids[i];
    for (uint32_t i = 0; i < policy->bypass_count; ++i)
        slot->bypass[i] = policy->bypass_uids[i];
    for (uint32_t i = 0; i < policy->cache_count; ++i)
        slot->caches[i] = policy->caches[i];
    struct AePolicy *view = &store->views[target];
    *view = *policy;
    view->uids = slot->uids;
    view->bypass_uids = slot->bypass;
    view->caches = slot->caches;
    struct AePolicy *guard = &store->views[guard_view(target)];
    *guard = *view;
    guard->cache_count = 0;
    guard->caches = NULL;
    return 1;
}
void ae_store_publish(void *memory, int guard) {
    struct AeStore *store = memory;
    const uint32_t slot = store->reserved;
    const uint32_t view = (guard || !store->views[slot].cache_count) ? guard_view(slot) : slot;
    atomic_store(&store->active, view + 1U);
}
enum AeDecision ae_store_apply(void *memory,
                               uint64_t instance,
                               struct AeContext *context,
                               void (*retain_query)(void)) {
    if (!memory)
        return AE_ORIGINAL;
    struct AeStore *store = memory;
    for (unsigned attempt = 0; attempt < 32; ++attempt) {
        const uint32_t active = atomic_load_explicit(&store->active, memory_order_seq_cst);
        if (active == AE_STORE_EMPTY)
            return AE_ORIGINAL;
        const uint32_t view = active - 1U;
        atomic_fetch_add_explicit(&store->readers[view], 1, memory_order_seq_cst);
        if (atomic_load_explicit(&store->active, memory_order_seq_cst) != active) {
            reader_done(store, view);
            continue;
        }
        const enum AeDecision result = ae_policy_apply(&store->views[view], instance, context);
        if (result == AE_PROXY)
            retain_query();
        reader_done(store, view);
        return result;
    }
    return AE_ORIGINAL;
}
void ae_store_revoke(void *memory) {
    if (memory) {
        struct AeStore *store = memory;
        atomic_store_explicit(&store->active, AE_STORE_EMPTY, memory_order_seq_cst);
    }
}
