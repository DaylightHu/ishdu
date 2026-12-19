#pragma once

#include "third_party/toml.hpp"

#include <cstdlib>
#include <filesystem>
#include <stdexcept>
#include <string>
#include <string_view>
#include <vector>

namespace ishdu {
struct RunProfile {
    std::filesystem::path driver;
    std::vector<std::string> args;
};

inline std::filesystem::path run_config_path() {
    namespace fs = std::filesystem;
    if (const char* xdg = std::getenv("XDG_CONFIG_HOME"); xdg && fs::path(xdg).is_absolute())
        return fs::path(xdg) / "ishdu/config.toml";
    if (const char* home = std::getenv("HOME"); home && fs::path(home).is_absolute())
        return fs::path(home) / ".config/ishdu/config.toml";
    throw std::runtime_error("Cannot locate ishdu/config.toml: set XDG_CONFIG_HOME or HOME");
}

inline RunProfile read_run_profile(std::string_view name) {
    const auto config = run_config_path();
    toml::table document;
    try {
        document = toml::parse_file(config.string());
    } catch (const toml::parse_error& error) {
        auto location = config.string();
        const auto line = error.source().begin.line;
        if (line) location += ":" + std::to_string(line);
        throw std::runtime_error(location + ": " + std::string(error.description()));
    }

    const auto context = config.string() + ": runs." + std::string(name);
    const auto profile = document["runs"][name];
    if (!profile) throw std::runtime_error(context + " was not found");
    if (!profile.is_table()) throw std::runtime_error(context + " is not a profile table");

    const auto driver = profile["driver"].value<std::string>();
    if (!driver || driver->empty() || driver->find('\0') != std::string::npos) {
        throw std::runtime_error(context + ".driver must be a non-empty path string");
    }
    RunProfile result{config.parent_path() / *driver, {}};

    if (const auto args = profile["args"]) {
        const auto* array = args.as_array();
        if (!array) throw std::runtime_error(context + ".args must be an array of strings");
        result.args.reserve(array->size());
        for (const auto& item : *array) {
            const auto* value = item.as_string();
            if (!value || value->get().find('\0') != std::string::npos)
                throw std::runtime_error(context + ".args must contain only strings without NUL bytes");
            result.args.push_back(value->get());
        }
    }
    return result;
}
} // namespace ishdu
