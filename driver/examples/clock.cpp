#include <voxilator/clock.hpp>
#include <iostream>

int main(int argc, char** argv) {
    if (argc != 2) {
        std::cerr << "Usage: clock /path/to/voxilator.session\n";
        return 2;
    }
    try {
        voxilator::Clock world(argv[1]);
        auto start = world.freeze();
        std::cout << "freeze  " << start << std::endl;
        if (world.time() != start) throw std::runtime_error("Clock did not freeze");

        auto first = world.step();
        std::cout << "step 1  " << first << std::endl;
        auto last = world.step(7);
        std::cout << "step 7  " << last << std::endl;
        if (first != start + 1 || last != start + 8 || world.time() != last)
            throw std::runtime_error("Unexpected step count");

        auto resumed = world.resume();
        auto now = world.time();
        std::cout << "running " << now << std::endl;
        if (resumed != last || now <= resumed) throw std::runtime_error("Clock did not resume");
        std::cout << "PASS: +8 gt, clock resumed\n";
    } catch (const std::exception& e) {
        std::cerr << e.what() << '\n';
        return 1;
    }
}
