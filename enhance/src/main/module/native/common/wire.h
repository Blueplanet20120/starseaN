// Copyright 2026, Asterisk4Magisk contributors
// SPDX-License-Identifier: GPL-3.0

#pragma once
#include <stdint.h>
#include <stddef.h>

#define AE_CONTROL_TIMEOUT_MILLISECONDS 2000U
#define AE_WIRE_MAGIC 0x314e4541U
#define AE_WIRE_VERSION 1U
#define AE_WIRE_HEADER_SIZE 40U
#define AE_WIRE_MAX_BODY 1048576U
enum AeResult {
    AE_OK = 0,
    AE_INVALID = 1,
    AE_UNSUPPORTED = 2,
    AE_STALE = 3,
    AE_BUSY = 4,
    AE_CACHE_ERROR = 5,
    AE_DRAINING = 6,
    AE_EXHAUSTED = 7,
    AE_IO_ERROR = 8
};
enum AeOpcode {
    AE_HELLO = 1,
    AE_PREPARE = 2,
    AE_ACTIVATE = 3,
    AE_CHECK = 4,
    AE_DEACTIVATE = 5,
    AE_RELEASE = 6,
    AE_ACK = 7,
    AE_ERROR = 8,
    AE_CAPABILITIES = 9,
    AE_INFO = 10,
    AE_INFO_REPLY = 11,
    AE_NETWORK_CHANGED = 12
};
struct AeWireHeader {
    uint16_t opcode;
    uint32_t body_length, request_id;
    uint64_t instance, cycle, generation;
};
#ifdef __cplusplus
extern "C" {
#endif
int ae_wire_header_valid(const struct AeWireHeader *);
int ae_wire_decode(const void *bytes, size_t length, struct AeWireHeader *output);
int ae_wire_encode(const struct AeWireHeader *header, void *bytes, size_t capacity);
#ifdef __cplusplus
}
#endif
