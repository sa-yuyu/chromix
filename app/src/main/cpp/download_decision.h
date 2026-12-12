// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <atomic>
#include <cstddef>
#include <cstdint>
#include <unordered_map>

namespace chromix::download {

// BindStateBase layout for the verified arm64 build. Chrome invokes and drops
// its reference to the proxy synchronously. Only the original state may escape.
struct State {
    std::atomic<int> refs;
    void (*invoke)(State*, bool);
    void (*destroy)(State*);
};
static_assert(offsetof(State, invoke) == 8 && offsetof(State, destroy) == 16);
using Release = void (*)(State**);

class Decisions {
    State* current_ = nullptr;
    uint64_t held_ = 0;
    uint64_t next_ = 0;
    std::unordered_map<uint64_t, State*> pending_;

    static void complete(State* state, bool allow, Release release) {
        state->invoke(state, allow);
        release(&state);
    }

public:
    void begin(State* state) { current_ = state; }

    uint64_t hold() {
        if (!current_ || held_) return 0;
        held_ = ++next_;
        return held_;
    }

    void decide(bool allowed, Release release) {
        State* state = current_;
        current_ = nullptr;
        if (!state) return;
        if (held_) {
            pending_.emplace(held_, state);
            held_ = 0;
        } else {
            complete(state, allowed, release);
        }
    }

    bool finish(uint64_t id, bool allow, Release release) {
        auto it = pending_.find(id);
        if (it == pending_.end()) return false;
        State* state = it->second;
        pending_.erase(it);  // Completion can re-enter Chrome.
        complete(state, allow, release);
        return true;
    }
};
}  // namespace chromix::download
