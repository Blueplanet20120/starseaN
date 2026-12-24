// Copyright 2026, Asterisk4Magisk contributors
// SPDX-License-Identifier: GPL-3.0

#include "server.h"
#include "peer_auth.h"
#include "io.h"
#include <cerrno>
#include <cstdlib>
#include <array>
#include <algorithm>
#include <cstring>
#include <poll.h>
#include <pthread.h>
#include <sys/socket.h>
#include <unistd.h>
namespace {
pthread_mutex_t single_netd = PTHREAD_MUTEX_INITIALIZER;
// First-frame budget for a newly accepted connection.
constexpr uint64_t kPendingMilliseconds = 500;
constexpr unsigned kAcceptRetryMs = 50, kMaxAcceptRetryMs = 1000;
constexpr short kTerminal = POLLERR | POLLHUP | POLLNVAL;

// Incremental framing in both directions. A partial header or body must
// never prevent servicing INFO, pending peers or the other deadlines.
struct Frame {
    uint8_t bytes[AE_WIRE_HEADER_SIZE];
    AeWireHeader header{};
    std::vector<uint8_t> body;
    size_t size = 0;
    uint64_t deadline = UINT64_MAX;

    void reset() {
        size = 0;
        deadline = UINT64_MAX;
        body.clear();
    }
    bool complete() const {
        return size == sizeof(bytes) + body.size();
    }
    bool receive(int fd, short events, bool request) {
        if (!events)
            return true;
        const bool reading_header = size < sizeof(bytes);
        const size_t offset = reading_header ? size : size - sizeof(bytes);
        auto *target = reading_header ? bytes : body.data();
        const size_t remaining = (reading_header ? sizeof(bytes) : body.size()) - offset;
        const ssize_t n = recv(fd, target + offset, remaining, MSG_DONTWAIT);
        if (n <= 0)
            return n < 0 && !(events & kTerminal) &&
                   (errno == EAGAIN || errno == EWOULDBLOCK || errno == EINTR);
        if (!size)
            deadline = ae_now_ms() + AE_CONTROL_TIMEOUT_MILLISECONDS;
        size += static_cast<size_t>(n);
        if (size == sizeof(bytes)) {
            if (!ae_wire_decode(bytes, sizeof(bytes), &header) ||
                (request && header.opcode > AE_RELEASE))
                return false;
            body.resize(header.body_length);
        }
        return true;
    }
};
struct Pending {
    int fd = -1;
    uint64_t deadline = 0;
    size_t size = 0;
    uint8_t header[AE_WIRE_HEADER_SIZE]{};

    bool complete() const {
        return size == sizeof(header);
    }
    bool receive(short events) {
        if (complete())
            return !events; // A queued HELLO expects no input before its reply.
        // The poll snapshot may predate a queued header. At expiry always
        // make one final nonblocking pass, even when another peer woke us.
        if (!events && ae_now_ms() < deadline)
            return true;
        while (!complete()) {
            const size_t target = size < 8 ? 8 : sizeof(header);
            const ssize_t n = recv(fd, header + size, target - size, MSG_DONTWAIT);
            if (n < 0 && errno == EINTR)
                return true; // Preserve the absolute deadline for the next poll.
            if (n <= 0)
                return n < 0 && !(events & kTerminal) &&
                       (errno == EAGAIN || errno == EWOULDBLOCK) && ae_now_ms() < deadline;
            size += static_cast<size_t>(n);
            if (size == 8) {
                constexpr uint8_t info[] = {'A', 'E', 'N', '1', 1, 0, AE_INFO, 0};
                constexpr uint8_t hello[] = {'A', 'E', 'N', '1', 1, 0, AE_HELLO, 0};
                if (std::memcmp(header, info, 8) && std::memcmp(header, hello, 8))
                    return false;
            }
        }
        return true;
    }
};
void close_pending(Pending &slot) {
    if (slot.fd >= 0)
        close(slot.fd);
    slot = Pending{};
}
} // namespace
void ae_broker_serve(int channel) {
    if (pthread_mutex_trylock(&single_netd))
        return;
    // The private netd channel sends a bounded immutable loaded-image snapshot.
    AeWireHeader metadata{};
    uint8_t metadata_header[AE_WIRE_HEADER_SIZE];
    const uint64_t startup_deadline = ae_now_ms() + AE_CONTROL_TIMEOUT_MILLISECONDS;
    if (!ae_io(channel, metadata_header, sizeof(metadata_header), false, startup_deadline) ||
        !ae_wire_decode(metadata_header, sizeof(metadata_header), &metadata) ||
        metadata.opcode != AE_INFO_REPLY) {
        pthread_mutex_unlock(&single_netd);
        return;
    }
    std::vector<uint8_t> information(metadata.body_length);
    if (!ae_io(channel, information.data(), information.size(), false, startup_deadline)) {
        pthread_mutex_unlock(&single_netd);
        return;
    }
    std::array<Pending, 8> pending{};
    const int listener = ae_abstract_listener("asterisk.enhance.dns");
    int client = -1;
    uint64_t connection = 0;
    arc4random_buf(&connection, sizeof(connection));
    if (connection == UINT64_MAX)
        --connection;
    // At most one forwarded request is outstanding; netd serves them serially.
    // While it is outstanding the broker keeps answering INFO and accepting
    // connections instead of blocking on the netd reply.
    bool inflight = false;
    AeWireHeader request{};
    uint64_t inflight_deadline = 0;
    Frame input, reply;
    uint64_t accept_after = 0;
    unsigned retry_ms = kAcceptRetryMs;
    // Set when the client slot frees up, so a waiting HELLO is served at once.
    bool revisit = false;
    // Drops only the control client. The private channel stays up; netd
    // withdraws this connection's policy when it reads the disconnect.
    auto drop_client = [&]() {
        if (client >= 0)
            close(client);
        client = -1;
        input.reset();
        bool disconnect = true;
        uint64_t deadline = ae_now_ms() + AE_CONTROL_TIMEOUT_MILLISECONDS;
        return ae_envelope(channel, &connection, &disconnect, true, &deadline);
    };
    auto forward = [&](const AeWireHeader &header, std::vector<uint8_t> &body) {
        bool disconnect = false;
        uint64_t deadline = ae_now_ms() + AE_CONTROL_TIMEOUT_MILLISECONDS;
        if (!ae_envelope(channel, &connection, &disconnect, true, &deadline) ||
            !ae_write_frame(channel, header, body, deadline))
            return false;
        request = header;
        inflight_deadline = deadline;
        inflight = true;
        return true;
    };
    if (listener >= 0)
        for (;;) {
            std::array<pollfd, 11> events{};
            events[0] = {channel, POLLIN, 0};
            const uint64_t now = ae_now_ms();
            const bool paused = now < accept_after;
            events[1] = {paused ? -1 : listener, POLLIN, 0};
            events[2] = {inflight ? -1 : client, POLLIN, 0};
            for (size_t i = 0; i < pending.size(); ++i)
                events[3 + i] = {pending[i].fd, POLLIN, 0};
            uint64_t wake = std::min(input.deadline, reply.deadline);
            if (inflight)
                wake = std::min(wake, inflight_deadline);
            if (paused)
                wake = std::min(wake, accept_after);
            for (const auto &slot : pending)
                if (slot.fd >= 0 && slot.deadline < wake)
                    wake = slot.deadline;
            int timeout = -1;
            if (wake != UINT64_MAX)
                timeout = wake > now ? static_cast<int>(wake - now) : 0;
            if (revisit)
                timeout = 0;
            const int count = poll(events.data(), events.size(), timeout);
            if (count < 0 && errno == EINTR)
                continue;
            if (count < 0)
                break;
            revisit = false;
            if (events[1].revents & kTerminal)
                break;
            if (!reply.receive(channel, events[0].revents, false))
                break;
            const uint64_t deadline = inflight ? std::min(reply.deadline, inflight_deadline)
                                               : reply.deadline;
            if (deadline != UINT64_MAX && ae_now_ms() >= deadline)
                break;
            if (reply.complete()) {
                const auto &frame = reply.header;
                auto &payload = reply.body;
                if (frame.opcode == AE_NETWORK_CHANGED) {
                    if (client >= 0 && !ae_write_frame(client, frame, payload, deadline) &&
                        !drop_client())
                        break;
                } else {
                    // Any reply must answer the outstanding request exactly.
                    if (!inflight || frame.request_id != request.request_id ||
                        frame.instance != request.instance || frame.cycle != request.cycle ||
                        frame.generation != request.generation ||
                        (frame.opcode != AE_ACK && frame.opcode != AE_ERROR &&
                         frame.opcode != AE_CAPABILITIES))
                        break;
                    if (client >= 0 && !ae_write_frame(client, frame, payload, deadline)) {
                        if (ae_now_ms() >= deadline || !drop_client())
                            break;
                    }
                    inflight = false;
                }
                reply.reset();
            }
            if (events[1].revents & POLLIN) {
                const int incoming =
                    accept4(listener, nullptr, nullptr, SOCK_CLOEXEC | SOCK_NONBLOCK);
                if (incoming < 0) {
                    if (errno == EMFILE || errno == ENFILE || errno == ENOMEM || errno == ENOBUFS) {
                        // A queued connection keeps POLLIN asserted. Pause only
                        // the listener and keep the current session responsive.
                        accept_after = ae_now_ms() + retry_ms;
                        retry_ms = std::min(2 * retry_ms, kMaxAcceptRetryMs);
                    } else if (errno != EAGAIN && errno != EWOULDBLOCK && errno != EINTR &&
                               errno != ECONNABORTED) {
                        break;
                    }
                } else {
                    retry_ms = kAcceptRetryMs;
                    bool queued = false;
                    if (ae_authorize_root(incoming))
                        for (auto &slot : pending)
                            if (slot.fd < 0) {
                                slot = Pending{};
                                slot.fd = incoming;
                                slot.deadline = ae_now_ms() + kPendingMilliseconds;
                                queued = true;
                                break;
                            }
                    if (!queued)
                        close(incoming);
                }
            }
            bool start_hello = false;
            AeWireHeader hello{};
            for (size_t i = 0; i < pending.size(); ++i) {
                auto &slot = pending[i];
                if (slot.fd < 0)
                    continue;
                bool finished = !slot.receive(events[3 + i].revents);
                if (!finished && slot.complete()) {
                    AeWireHeader first{};
                    if (!ae_wire_decode(slot.header, sizeof(slot.header), &first)) {
                        finished = true;
                    } else if (first.opcode == AE_INFO) {
                        // One tiny nonblocking write: a slow reader never stalls control
                        // requests.
                        uint8_t reply[AE_WIRE_HEADER_SIZE + 512];
                        AeWireHeader header{AE_INFO_REPLY,
                                            static_cast<uint32_t>(information.size()),
                                            first.request_id,
                                            0,
                                            0,
                                            0};
                        if (ae_wire_encode(&header, reply, sizeof(reply))) {
                            std::memcpy(
                                reply + AE_WIRE_HEADER_SIZE, information.data(), information.size());
                            send(slot.fd,
                                 reply,
                                 AE_WIRE_HEADER_SIZE + information.size(),
                                 MSG_DONTWAIT | MSG_NOSIGNAL);
                        }
                        finished = true;
                    } else if (first.opcode != AE_HELLO || start_hello ||
                               connection == UINT64_MAX) {
                        finished = true;
                    } else if (client < 0 && !inflight) {
                        // A current client or a reply still owed to a dropped one
                        // delays HELLO within its first-header deadline: a
                        // restarting supervisor's HELLO may arrive before the
                        // broker has observed the old connection closing.
                        if (ae_authorize_control_owner(slot.fd)) {
                            client = slot.fd;
                            hello = first;
                            start_hello = true;
                            slot.fd = -1;
                            ++connection;
                        }
                        finished = true;
                    } else {
                        finished = ae_now_ms() >= slot.deadline;
                    }
                }
                if (finished)
                    close_pending(slot);
            }
            if (start_hello) {
                // HELLO was authorized against the listener owner when it was read.
                std::vector<uint8_t> empty;
                if (!forward(hello, empty))
                    break;
                continue;
            }
            if (client < 0 || inflight)
                continue;
            bool failed = !input.receive(client, events[2].revents, true) ||
                          (input.size && ae_now_ms() >= input.deadline);
            if (!failed && input.complete()) {
                // Re-check ownership for every complete control request.
                if (!ae_authorize_control_owner(client))
                    failed = true;
                else if (!forward(input.header, input.body))
                    break;
                input.reset();
            }
            if (failed) {
                if (!drop_client())
                    break;
                // Only this drop happens after scanning the pending peers.
                revisit = true;
            }
        }
    for (auto &slot : pending)
        close_pending(slot);
    if (client >= 0)
        close(client);
    if (listener >= 0)
        close(listener);
    pthread_mutex_unlock(&single_netd);
}
