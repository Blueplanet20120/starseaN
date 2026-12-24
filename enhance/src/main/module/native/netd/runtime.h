// Copyright 2026, Asterisk4Magisk contributors
// SPDX-License-Identifier: GPL-3.0

#pragma once
#include <cstdint>
// Only background_runtime owns the session, actor and resolver writes.
bool ae_runtime_init(uint64_t instance, uint32_t api, uint32_t modes, uint32_t flags);
void ae_runtime_serve(int companion_channel);
void ae_runtime_reap();
// Resolver threads notify the owner through eventfd.
void ae_runtime_network_changed();
// Called from resolver threads when a waiting release can proceed.
void ae_runtime_drained();
