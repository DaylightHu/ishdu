#pragma once

#include <voxilator/clock.hpp>
#include <array>
#include <cstddef>
#include <limits>
#include <utility>

namespace voxilator {
// Coordinates start at the minimum corner of the region, just like VXC blocks.
struct Pos { int x, y, z; };
enum class Side { north, south, east, west, up, down };

struct Sample {
    std::int64_t tick;
    int power;
    bool high() const { return power != 0; }
};

struct BusSample {
    std::int64_t tick;
    std::uint64_t value;
};

// Handles borrow their Clock. All instances on it advance together.
class Instance {
    template<std::size_t N> friend class InputBus;
    template<std::size_t N> friend class OutputBus;
    friend class Clock;
    Clock& world_;
    std::string name_;

    Instance(Clock& world, const std::string& name) : world_(world), name_(name) {
        if (name.empty() || name.size() > 24 ||
            name.find_first_not_of("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_-")
                != std::string::npos)
            throw std::invalid_argument("Invalid instance name");
    }

    std::string address(Pos p) const {
        for (int n : {p.x, p.y, p.z})
            if (n < 0 || n >= 131072) throw std::out_of_range("Invalid local coordinate");
        return name_ + " " + std::to_string(p.x) + " " + std::to_string(p.y) + " " + std::to_string(p.z);
    }

    static Sample access(Clock& world, const std::string& cmd) {
        std::string value;
        auto tick = world.request(cmd, &value);
        if (value.empty() || value.size() > 2 || value.find_first_not_of("0123456789") != std::string::npos)
            throw std::runtime_error("Invalid signal response");
        int power = std::stoi(value);
        if (power > 15) throw std::runtime_error("Signal out of range");
        return {tick, power};
    }

    template<class Pin, std::size_t N>
    static BusSample transfer(const std::array<Pin, N>& pins, const std::uint64_t* value = nullptr) {
        static_assert(N >= 1 && N <= 64, "A bus has 1..64 bits");
        if (value && *value > (std::numeric_limits<std::uint64_t>::max() >> (64 - N)))
            throw std::out_of_range("Value does not fit this unsigned input bus");

        Clock& world = pins[0].world_;
        std::string command = "BUS ";
        for (std::size_t i = 0; i < N; ++i) {
            if (&pins[i].world_ != &world) throw std::invalid_argument("Ports use different worlds");
            if (i) command += '|';
            command += pins[i].cmd_;
            if (value) command += ((*value >> i) & 1) ? " 1" : " 0";
        }

        std::string bits;
        auto tick = world.request(command, &bits);
        if (bits.size() != N || bits.find_first_not_of("01") != std::string::npos)
            throw std::runtime_error("Invalid bus response");
        std::uint64_t word = 0;
        for (std::size_t i = 0; i < N; ++i)
            if (bits[i] == '1') word |= std::uint64_t{1} << i;
        return {tick, word};
    }

public:
    class Lever {
        friend class Instance;
        Clock& world_;
        std::string cmd_;
        Lever(Clock& world, std::string cmd) : world_(world), cmd_(std::move(cmd)) {}
    public:
        Sample read() const { return access(world_, cmd_); }
        Sample write(bool on) const { return access(world_, cmd_ + (on ? " 1" : " 0")); }
    };

    class Output {
        friend class Instance;
        Clock& world_;
        std::string cmd_;
        Output(Clock& world, std::string cmd) : world_(world), cmd_(std::move(cmd)) {}
    public:
        Sample read() const { return access(world_, cmd_); }
    };

    Lever lever(Pos p) const { return Lever(world_, "LEVER " + address(p)); }

    // Side is the direction the signal travels, from the named block to its neighbor.
    Output output(Pos p, Side side) const {
        static const char* const names[] = {"north", "south", "east", "west", "up", "down"};
        auto i = static_cast<unsigned>(side);
        if (i >= 6) throw std::invalid_argument("Invalid output side");
        return Output(world_, "POWER " + address(p) + " " + names[i]);
    }
};

inline Instance Clock::instance(const std::string& name) & { return Instance(*this, name); }
using World = Clock;
using Lever = Instance::Lever;
using Output = Instance::Output;

// Pins are always listed from least to most significant bit.
template<std::size_t N>
class InputBus {
    static_assert(N >= 1 && N <= 64, "A bus has 1..64 bits");
    std::array<Lever, N> pins_;
public:
    template<class... Rest>
    explicit InputBus(Lever low, Rest... rest) : pins_{{low, rest...}} {
        static_assert(sizeof...(Rest) + 1 == N, "Supply one lever per input bit");
    }
    BusSample read() const { return Instance::transfer(pins_); }
    BusSample write(std::uint64_t value) const { return Instance::transfer(pins_, &value); }
};

template<std::size_t N>
class OutputBus {
    static_assert(N >= 1 && N <= 64, "A bus has 1..64 bits");
    std::array<Output, N> pins_;
public:
    template<class... Rest>
    explicit OutputBus(Output low, Rest... rest) : pins_{{low, rest...}} {
        static_assert(sizeof...(Rest) + 1 == N, "Supply one output per bit");
    }
    BusSample read() const { return Instance::transfer(pins_); }
};
} // namespace voxilator
