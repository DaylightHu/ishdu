#pragma once

#include <ishdu/clock.hpp>
#include <array>
#include <atomic>
#include <cstddef>
#include <limits>
#include <system_error>
#include <utility>

namespace ishdu {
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

inline void validate_vxc_name(const std::string& file) {
    if (file.empty() || file.size() > 64 ||
        file.find_first_not_of("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_-")
            != std::string::npos)
        throw std::invalid_argument("Expected a VXC file name without the .vxc suffix");
}

namespace detail {
struct StagedVxc {
    const std::filesystem::path path;

    ~StagedVxc() {
        std::error_code ignored;
        std::filesystem::remove(path, ignored);
    }
};

inline void publish_vxc(const std::filesystem::path& source,
                        const std::filesystem::path& destination, bool overwrite) {
    namespace fs = std::filesystem;
    auto name = (fs::absolute(destination).parent_path() / ".ishdu.XXXXXXXX").string();
    if (!::mkdtemp(name.data()))
        throw std::system_error(errno, std::generic_category(), "Cannot stage the VXC output");

    struct Directory {
        const std::string& path;
        ~Directory() {
            std::error_code ignored;
            fs::remove_all(path, ignored);
        }
    } dir{name};
    const auto copy = fs::path(dir.path) / "output.vxc";
    fs::copy_file(source, copy);
    if (overwrite) fs::rename(copy, destination);
    else fs::create_hard_link(copy, destination);
}
} // namespace detail

inline std::filesystem::path Clock::next_vxc_file() const {
    if (vxc_directory_.empty())
        throw std::logic_error("File-based VXC operations require a managed World()");
    static std::atomic<unsigned long> next{0};
    return vxc_directory_ / ("driver-" + std::to_string(::getpid()) + "-" +
                             std::to_string(next.fetch_add(1, std::memory_order_relaxed)) + ".vxc");
}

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

    // Capture this instance to a VXC in its world's circuit directory.
    void writeback_vxc(const std::string& file, bool overwrite = false) const {
        validate_vxc_name(file);
        std::string command = "WRITEBACK " + name_ + " " + file;
        if (overwrite) command += " overwrite";
        world_.request(command);
    }

    // Write to a path chosen by the driver. Existing files are preserved by default.
    void writeback_vxc_file(const std::filesystem::path& file, bool overwrite = false) const {
        const detail::StagedVxc staged{world_.next_vxc_file()};
        writeback_vxc(staged.path.stem().string());
        detail::publish_vxc(staged.path, file, overwrite);
    }

    // Update the matching selection in a closed Minecraft 1.16.2 save.
    void writeback_save(const std::filesystem::path& save, const std::string& dimension, Pos anchor) const {
        if (world_.vxc_directory_.empty()) throw std::logic_error("Save writeback requires a managed World()");
        if (dimension.empty() ||
            dimension.find_first_not_of("abcdefghijklmnopqrstuvwxyz0123456789_-./:") != std::string::npos) {
            throw std::invalid_argument("Expected a Minecraft dimension identifier");
        }
        if (save.empty()) throw std::invalid_argument("Expected a Minecraft save directory");
        const auto path = std::filesystem::absolute(save).string();
        const char hex[] = "0123456789abcdef";
        std::string encoded;
        encoded.reserve(path.size() * 2);
        for (unsigned char byte : path) {
            encoded += hex[byte >> 4];
            encoded += hex[byte & 15];
        }
        world_.request_save("SAVE " + name_ + " " + dimension + " "
            + std::to_string(anchor.x) + " " + std::to_string(anchor.y) + " "
            + std::to_string(anchor.z) + " " + encoded);
    }

    // Side is the direction the signal travels, from the named block to its neighbor.
    Output output(Pos p, Side side) const {
        static const char* const names[] = {"north", "south", "east", "west", "up", "down"};
        auto i = static_cast<unsigned>(side);
        if (i >= 6) throw std::invalid_argument("Invalid output side");
        return Output(world_, "POWER " + address(p) + " " + names[i]);
    }
};

inline Instance Clock::instance(const std::string& name) & { return Instance(*this, name); }

inline Instance Clock::load_vxc(const std::string& file, Pos anchor, bool replace) & {
    validate_vxc_name(file);
    std::string command = "LOAD " + file + " " + std::to_string(anchor.x) + " "
        + std::to_string(anchor.y) + " " + std::to_string(anchor.z);
    if (replace) command += " replace";
    std::string name;
    request(command, &name);
    return Instance(*this, name);
}

inline Instance Clock::load_vxc_file(const std::filesystem::path& file, Pos anchor, bool replace) & {
    const detail::StagedVxc staged{next_vxc_file()};
    std::filesystem::copy_file(file, staged.path);
    return load_vxc(staged.path.stem().string(), anchor, replace);
}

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
} // namespace ishdu
