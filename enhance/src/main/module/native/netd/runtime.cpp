// Copyright 2026, Asterisk4Magisk contributors
// SPDX-License-Identifier: GPL-3.0

#include "runtime.h"
#include "resolver_backend.h"
#include "../common/session.h"
#include "../common/store.h"
#include "../broker/io.h"
#include <cerrno>
#include <cstdio>
#include "ae_build_identity.h"
#include <cstdlib>
#include <poll.h>
#include <atomic>
#include <sys/eventfd.h>
#include <unistd.h>
namespace {
std::atomic<int> change_event{-1};
void *actor = nullptr;
void *session = nullptr;
std::vector<uint8_t> runtime_info;
} // namespace
bool ae_runtime_init(uint64_t instance, uint32_t api, uint32_t modes, uint32_t flags) {
    if (session)
        return true;
    // Build the immutable INFO snapshot first: a failure must leave no partial
    // runtime behind that a later call would mistake for an initialized one.
    char text[512];
    const int length = std::snprintf(text,
                                     sizeof(text),
                                     "AE_INFO "
                                     "1\nversionCode=%s\nversion=%s\nbuildId=%s\nnetd=%llu\napi=%"
                                     "u\nmodes=%u\nflags=%u\nprotocol=7\n",
                                     AE_MODULE_VERSION_CODE,
                                     AE_MODULE_VERSION,
                                     AE_MODULE_BUILD_ID,
                                     static_cast<unsigned long long>(instance),
                                     api,
                                     modes,
                                     flags);
    if (length <= 0 || static_cast<size_t>(length) >= sizeof(text))
        return false;
    const int event = eventfd(0, EFD_CLOEXEC | EFD_NONBLOCK);
    if (event < 0)
        return false;
    actor = std::calloc(1, ae_actor_size());
    session = std::calloc(1, ae_session_size());
    const auto backend = ae_backend_callbacks();
    if (!actor || !session ||
        !ae_actor_init(actor, ae_store_global(), instance, arc4random(), modes, &backend) ||
        !ae_session_init(session, actor, instance, api, modes, flags)) {
        std::free(actor);
        std::free(session);
        close(event);
        actor = nullptr;
        session = nullptr;
        return false;
    }
    runtime_info.assign(text, text + length);
    change_event.store(event);
    return true;
}
namespace {
void signal_change() {
    const int event = change_event.load();
    if (event >= 0) {
        const uint64_t one = 1;
        ssize_t result;
        do {
            result = write(event, &one, sizeof(one));
        } while (result < 0 && errno == EINTR);
    }
}
void consume(int event) {
    uint64_t changes;
    ssize_t result;
    do {
        result = read(event, &changes, sizeof(changes));
    } while (result < 0 && errno == EINTR);
}
} // namespace
void ae_runtime_network_changed() {
    // Resolver hooks only signal the writer, never call Binder here.
    signal_change();
}
void ae_runtime_drained() {
    signal_change();
}
void ae_runtime_reap() {
    if (actor)
        ae_actor_reap(actor);
}
void ae_runtime_serve(int channel) {
    if (!session)
        return;
    // Metadata originates in the netd-loaded image, never the companion's disk image.
    AeWireHeader info{AE_INFO_REPLY, static_cast<uint32_t>(runtime_info.size()), 1, 0, 0, 0};
    if (!ae_write_frame(channel, info, runtime_info, ae_now_ms() + AE_CONTROL_TIMEOUT_MILLISECONDS))
        return;
    uint64_t current = 0;
    pollfd events[] = {{channel, POLLIN, 0}, {change_event.load(), POLLIN, 0}};
    for (;;) {
        const int ready = poll(events, 2, -1);
        if (ready < 0 && errno == EINTR)
            continue;
        if (ready < 0)
            break;
        if (events[1].revents & (POLLNVAL | POLLERR | POLLHUP))
            break;
        if (events[1].revents & POLLIN) {
            // Network changes and completed drains have the same wire event.
            consume(events[1].fd);
            ae_actor_reap(actor);
            if (current) {
                AeWireHeader changed{AE_NETWORK_CHANGED, 0, 1, 0, 0, 0};
                std::vector<uint8_t> empty;
                if (!ae_write_frame(
                        channel, changed, empty, ae_now_ms() + AE_CONTROL_TIMEOUT_MILLISECONDS))
                    break;
            }
        }
        if (!events[0].revents)
            continue;
        uint64_t deadline = ae_now_ms() + AE_CONTROL_TIMEOUT_MILLISECONDS;
        uint64_t connection = 0;
        bool disconnect = false;
        if (!ae_envelope(channel, &connection, &disconnect, false, &deadline))
            break;
        if (disconnect) {
            if (current == connection) {
                ae_session_close(session);
                current = 0;
                ae_actor_reap(actor);
            }
            continue;
        }
        AeWireHeader header{};
        std::vector<uint8_t> body;
        if (!ae_read_frame(channel, &header, &body, deadline))
            break;
        uint8_t response[AE_RESPONSE_MAX_SIZE];
        const uint64_t now = ae_now_ms();
        if (now >= deadline)
            break;
        if (current != connection) {
            ae_session_open(session, connection);
            current = connection;
        }
        const size_t length = ae_session_handle_until(
            session, &header, body.data(), body.size(), now, deadline, response, sizeof(response));
        if (header.opcode == AE_PREPARE)
            ae_backend_end_prepare();
        if (!length || !ae_io(channel, response, length, true, deadline))
            break;
        // Validation can initiate an automatic drain. PREPARE already retries
        // pending cleanup before allocating, and RELEASE owns its one attempt.
        if (header.opcode == AE_ACTIVATE || header.opcode == AE_CHECK)
            ae_actor_reap(actor);
    }
    ae_session_close(session);
    ae_actor_reap(actor);
}
