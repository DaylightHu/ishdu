#include "run_profile.hpp"

#include <cerrno>
#include <chrono>
#include <csignal>
#include <cstdio>
#include <cstdlib>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <optional>
#include <stdexcept>
#include <string>
#include <string_view>
#include <system_error>
#include <thread>
#include <utility>
#include <vector>

#include <fcntl.h>
#include <sys/wait.h>
#include <unistd.h>

namespace fs = std::filesystem;
using namespace std::chrono_literals;

namespace {
volatile std::sig_atomic_t interrupted = 0;

void interrupt(int signal) {
    interrupted = signal;
}

void check_interrupt() {
    if (interrupted) throw std::runtime_error("Run interrupted");
}

class TemporaryDirectory {
    fs::path path_;

public:
    explicit TemporaryDirectory(const fs::path& parent) {
        auto name = (parent / "run.XXXXXXXX").string();
        char* result = ::mkdtemp(name.data());
        if (!result) throw std::system_error(errno, std::generic_category(), "mkdtemp");
        path_ = result;
    }

    ~TemporaryDirectory() {
        std::error_code ignored;
        fs::remove_all(path_, ignored);
    }

    const fs::path& path() const { return path_; }
};

struct DriverEnvironment {
    fs::path session;
    fs::path circuits;
};

class Process {
    pid_t pid_;
    std::optional<int> exit_code_;

public:
    Process(std::vector<std::string> command, const fs::path& log = {},
            const DriverEnvironment* environment = nullptr, bool background = false) {
        std::vector<char*> arguments;
        for (auto& argument : command) arguments.push_back(argument.data());
        arguments.push_back(nullptr);

        pid_ = ::fork();
        if (pid_ < 0) throw std::system_error(errno, std::generic_category(), "fork");
        if (pid_ == 0) {
            if (background && ::setpgid(0, 0) != 0) _exit(126);
            // Foreground driver and compiler use the terminal's process group.
            std::signal(SIGINT, SIG_DFL);
            std::signal(SIGTERM, SIG_DFL);
            if (!log.empty()) {
                const int output = ::open(log.c_str(), O_WRONLY | O_CREAT | O_EXCL, 0600);
                const int input = ::open("/dev/null", O_RDONLY);
                if (output < 0 || input < 0 ||
                    ::dup2(input, STDIN_FILENO) < 0 ||
                    ::dup2(output, STDOUT_FILENO) < 0 ||
                    ::dup2(output, STDERR_FILENO) < 0) _exit(126);
                if (input > STDERR_FILENO) ::close(input);
                if (output > STDERR_FILENO) ::close(output);
            }
            if (environment &&
                (::setenv("ISHDU_SESSION", environment->session.c_str(), 1) != 0 ||
                 ::setenv("ISHDU_VXC_DIR", environment->circuits.c_str(), 1) != 0)) _exit(126);

            ::execvp(arguments.front(), arguments.data());
            ::perror(arguments.front());
            _exit(127);
        }
        if (background) ::setpgid(pid_, pid_);
        background_ = background;
    }

    Process(const Process&) = delete;
    Process& operator=(const Process&) = delete;

    std::optional<int> poll() {
        if (exit_code_) return exit_code_;
        int status;
        const pid_t result = ::waitpid(pid_, &status, WNOHANG);
        if (result == 0 || (result < 0 && errno == EINTR)) return std::nullopt;
        if (result < 0) throw std::system_error(errno, std::generic_category(), "waitpid");
        exit_code_ = WIFEXITED(status) ? WEXITSTATUS(status) : 128 + WTERMSIG(status);
        return exit_code_;
    }

    int wait() {
        for (;;) {
            check_interrupt();
            if (auto result = poll()) return *result;
            std::this_thread::sleep_for(25ms);
        }
    }

    ~Process() {
        if (!background_ && exit_code_) return;
        const pid_t target = background_ ? -pid_ : pid_;
        if (::kill(target, SIGTERM) == 0) {
            // Allow the dedicated server's shutdown hook to finish.
            const auto deadline = std::chrono::steady_clock::now() + 5s;
            while (std::chrono::steady_clock::now() < deadline) {
                try {
                    poll();
                } catch (const std::system_error&) {
                    break;
                }
                if (::kill(target, 0) != 0) break;
                std::this_thread::sleep_for(50ms);
            }
            ::kill(target, SIGKILL);
        }
        if (!exit_code_) {
            int status;
            while (::waitpid(pid_, &status, 0) < 0 && errno == EINTR) {}
        }
    }

private:
    bool background_;
};

void write_file(const fs::path& path, std::string_view content) {
    std::ofstream out;
    out.exceptions(std::ios::failbit | std::ios::badbit);
    out.open(path);
    out << content;
    out.close();
}

int run_cpp(const fs::path& root, const fs::path& source, std::vector<std::string> arguments) {
    const auto driver_source = fs::absolute(source);
    if (!fs::is_regular_file(driver_source))
        throw std::runtime_error("Expected a driver source file at " + driver_source.string());
    const auto runs = root / "build/ishdu-runs";
    fs::create_directories(runs);
    const TemporaryDirectory run(runs);
    const auto binary = run.path() / "driver";
    const char* cxx = std::getenv("CXX");
    {
        Process compile({cxx && *cxx ? cxx : "c++", "-std=c++17", "-O2",
                         "-I", (root / "driver/include").string(), driver_source.string(),
                         "-o", binary.string()});
        if (const int status = compile.wait()) return status;
    }

    const DriverEnvironment environment{run.path() / "ishdu.session",
                                        run.path() / "world/ishdu/circuits"};
    fs::create_directories(environment.circuits);
    write_file(run.path() / "eula.txt", "eula=true\n");
    write_file(run.path() / "server.properties",
               "server-ip=127.0.0.1\nserver-port=0\nonline-mode=false\n"
               "level-name=world\nlevel-type=flat\nlevel-seed=1\n"
               "generate-structures=false\nspawn-animals=false\nspawn-monsters=false\n"
               "spawn-npcs=false\nview-distance=4\n");

    auto log = run.path();
    log += ".log";
    Process server({"./gradlew", "--no-daemon", "--console=plain", "runServer",
                    "-PishduRunDirectory=" + run.path().lexically_relative(root).string()},
                   log, nullptr, true);
    const auto deadline = std::chrono::steady_clock::now() + 10min;
    while (!fs::is_regular_file(run.path() / "ishdu.ready")) {
        check_interrupt();
        if (server.poll() || std::chrono::steady_clock::now() >= deadline)
            throw std::runtime_error("Minecraft server did not become ready. Log: " + log.string());
        std::this_thread::sleep_for(100ms);
    }

    arguments.insert(arguments.begin(), binary.string());
    Process driver(std::move(arguments), {}, &environment);
    const int result = driver.wait();
    if (!result && server.poll())
        throw std::runtime_error("Minecraft server exited during the driver run. Log: " + log.string());
    if (result) std::cerr << "Server log: " << log << '\n';
    return result;
}
} // namespace

int main(int argc, char** argv) {
    const bool from_profile = argc >= 4 && std::string_view(argv[3]) == "--profile";
    if (argc < 4 || std::string_view(argv[1]) != "run-cpp" ||
        std::string_view(argv[2]) != "--accept-eula" ||
        (from_profile && (argc < 5 || !*argv[4]))) {
        std::cerr << "Usage: ishdu run-cpp --accept-eula DRIVER.cpp [ARG ...]\n"
                     "       ishdu run-cpp --accept-eula --profile NAME [ARG ...]\n"
                     "--accept-eula confirms the Minecraft EULA (https://www.minecraft.net/eula).\n";
        return 2;
    }
    std::signal(SIGINT, interrupt);
    std::signal(SIGTERM, interrupt);
    try {
        const auto root = fs::current_path();
        if (!fs::is_regular_file(root / "gradlew") || !fs::is_directory(root / "driver/include"))
            throw std::runtime_error("Run this command from the Išdu repository root");
        if (from_profile) {
            auto profile = ishdu::read_run_profile(argv[4]);
            profile.args.insert(profile.args.end(), argv + 5, argv + argc);
            return run_cpp(root, profile.driver, std::move(profile.args));
        }
        return run_cpp(root, argv[3], {argv + 4, argv + argc});
    } catch (const std::exception& error) {
        std::cerr << error.what() << '\n';
        return interrupted ? 128 + interrupted : 1;
    }
}
