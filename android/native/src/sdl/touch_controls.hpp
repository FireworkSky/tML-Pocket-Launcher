#pragma once

#include <array>
#include <cstdint>
#include <deque>
#include <limits>

namespace sdl_touch {
enum Phase : int { Cancel, Down, Move, Up };

// SDL device/finger ids are 64-bit. A new press gets a fresh logical id,
// including when Android reuses an id before the next game update.
struct Sample {
    int id;
    Phase phase;
    float x, y;
};
static_assert(sizeof(Sample) == 16);

class Contacts {
    struct Finger {
        std::uint64_t device{}, finger{};
        Sample latest{};
        std::deque<Sample> edges;
        bool held{};
    };
    std::array<Finger, 32> fingers{};
    int sequence{};

public:
    void record(std::uint64_t device, std::uint64_t finger, Phase phase, float x, float y) {
        Finger* slot = nullptr;
        Finger* free = nullptr;
        for (auto& current : fingers) {
            if (current.device == device && current.finger == finger) { slot = &current; break; }
            if (!free && !current.held && current.edges.empty()) free = &current;
        }
        if (phase == Down) {
            if (!slot) slot = free;
            if (!slot) return;
            if (slot->held || slot->edges.size() >= 16) slot->edges.clear();
            slot->device = device;
            slot->finger = finger;
            slot->held = true;
            sequence = sequence == std::numeric_limits<int>::max() ? 1 : sequence + 1;
            slot->latest = {sequence, Down, x, y};
            slot->edges.push_back(slot->latest);
        } else if (slot && slot->held) {
            slot->latest = {slot->latest.id, phase, x, y};
            if (phase != Move) {
                slot->held = false;
                if (phase == Cancel) slot->edges.clear();
                slot->edges.push_back(slot->latest);
            }
        }
    }

    // Deliver at most one edge per finger per update. Never drop a fast tap
    // between polls. Held contacts continue to advance long-press timers.
    int sample(Sample* output, int capacity) {
        int count = 0;
        for (auto& f : fingers) {
            if (count >= capacity) break;
            if (!f.edges.empty()) {
                output[count++] = f.edges.front();
                f.edges.pop_front();
            } else if (f.held) {
                output[count++] = {f.latest.id, Move, f.latest.x, f.latest.y};
            }
        }
        return count;
    }

    bool motion(int id, float* x, float* y) const {
        for (const auto& f : fingers) {
            if (f.held && f.latest.id == id) {
                *x = f.latest.x;
                *y = f.latest.y;
                return true;
            }
        }
        return false;
    }

    void clear() {
        for (auto& f : fingers) {
            f.held = false;
            f.edges.clear();
        }
    }
};
} // namespace sdl_touch
