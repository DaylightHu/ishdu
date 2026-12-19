#pragma once

#include <arpa/inet.h>
#include <sys/socket.h>
#include <sys/time.h>
#include <unistd.h>
#include <cerrno>
#include <cstdint>
#include <cstdlib>
#include <filesystem>
#include <fstream>
#include <sstream>
#include <stdexcept>
#include <string>

namespace ishdu {
class Instance;
struct Pos;

class Clock {
    friend class Instance;
    struct Socket {
        int fd = ::socket(AF_INET, SOCK_STREAM | SOCK_CLOEXEC, 0);
        ~Socket() { if (fd >= 0) ::close(fd); }
    } socket_;
    std::filesystem::path vxc_directory_;

    static const char* run_environment(const char* key) {
        if (const char* value = std::getenv(key); value && *value) return value;
        throw std::runtime_error("Run the driver with ishdu run-cpp");
    }

    std::filesystem::path next_vxc_file() const;

    void send_line(std::string line) {
        line += '\n';
        for (std::size_t offset = 0; offset < line.size();) {
            auto n = ::send(socket_.fd, line.data() + offset, line.size() - offset, MSG_NOSIGNAL);
            if (n < 0 && errno == EINTR) continue;
            if (n <= 0) throw std::runtime_error("Cannot send to local driver");
            offset += static_cast<std::size_t>(n);
        }
    }

    void request_save(const std::string& command) {
        // A save can outlast an ordinary clock request. Wait for its actual result.
        timeval original{};
        socklen_t length = sizeof original;
        if (::getsockopt(socket_.fd, SOL_SOCKET, SO_RCVTIMEO, &original, &length) < 0)
            throw std::runtime_error("Cannot read driver socket timeout");
        const timeval blocking{};
        if (::setsockopt(socket_.fd, SOL_SOCKET, SO_RCVTIMEO, &blocking, sizeof blocking) < 0)
            throw std::runtime_error("Cannot set save writeback timeout");
        struct RestoreTimeout {
            int socket;
            timeval original;
            ~RestoreTimeout() {
                ::setsockopt(socket, SOL_SOCKET, SO_RCVTIMEO, &original, sizeof original);
            }
        } restore{socket_.fd, original};
        request(command);
    }

    std::int64_t request(const std::string& command, std::string* value = nullptr) {
        send_line(command);
        std::string line;
        for (;;) {
            char c;
            auto n = ::recv(socket_.fd, &c, 1, 0);
            if (n < 0 && errno == EINTR) continue;
            if (n != 1) throw std::runtime_error("Driver disconnected or timed out");
            if (c == '\n') break;
            if (line.size() >= 4096) throw std::runtime_error("Long response");
            line += c;
        }
        std::istringstream reply(line);
        std::string status, mode, extra;
        std::int64_t tick;
        if (!(reply >> status >> tick >> mode) || status != "OK" ||
            (value && (mode != "frozen" || !(reply >> *value))) ||
            reply >> extra ||
            (mode != "running" && mode != "frozen")) {
            throw std::runtime_error("Driver response: " + line);
        }
        return tick;
    }

public:
    Clock() : Clock(run_environment("ISHDU_SESSION")) {
        vxc_directory_ = run_environment("ISHDU_VXC_DIR");
    }

    explicit Clock(const std::string& path) {
        unsigned port;
        std::string token;
        std::ifstream session(path);
        if (!(session >> port >> token) || port == 0 || port > 65535 || token.size() != 36)
            throw std::runtime_error("Check the session path and run /ishdu driver start");
        sockaddr_in addr{};
        addr.sin_family = AF_INET;
        addr.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
        addr.sin_port = htons(static_cast<std::uint16_t>(port));
        timeval timeout{20, 0};
        for (int option : {SO_RCVTIMEO, SO_SNDTIMEO}) {
            if (::setsockopt(socket_.fd, SOL_SOCKET, option, &timeout, sizeof timeout) < 0)
                throw std::runtime_error("Cannot configure driver socket");
        }
        if (::connect(socket_.fd, reinterpret_cast<sockaddr*>(&addr), sizeof addr) != 0)
            throw std::runtime_error("Cannot connect to Ishdu on this computer");
        send_line("VX1 " + token);
    }

    Clock(const Clock&) = delete;
    Clock& operator=(const Clock&) = delete;

    Instance instance(const std::string& name) &; // defined in circuit.hpp
    // Load a VXC by its stem at an anchor in the dimension that started the driver.
    Instance load_vxc(const std::string& file, Pos anchor, bool replace = false) &;
    // Load from the driver's filesystem in a managed run.
    Instance load_vxc_file(const std::filesystem::path& file, Pos anchor, bool replace = false) &;
    // Place a VXC at the world coordinates recorded when it was exported.
    Instance load_vxc_file_at_source(const std::filesystem::path& file, bool replace = false) &;

    std::int64_t time()   { return request("TIME"); }
    std::int64_t freeze() { return request("FREEZE"); }
    std::int64_t resume() { return request("RESUME"); }
    std::int64_t step(unsigned ticks = 1) {
        if (!ticks || ticks > 100) throw std::out_of_range("Expected 1..100 ticks");
        return request("STEP " + std::to_string(ticks));
    }
};
} // namespace ishdu
