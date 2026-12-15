#include <voxilator.hpp>
#include <iostream>

using namespace voxilator;

// 你可以在这里定义自己的模块类型。

void run(World& world) {
    // 进入这里时，世界已经暂停。把你的驱动逻辑写在这里。
    auto tick = world.time();
    std::cout << "tick = " << tick << '\n';
}

int main(int argc, char** argv) {
    if (argc != 2) {
        std::cerr << "Usage: starter /path/to/voxilator.session\n";
        return 2;
    }

    try {
        World world(argv[1]);
        world.freeze();
        run(world);
        world.resume();
    } catch (const std::exception& error) {
        // 连接断开后，服务端会释放世界时钟。已经写入的输入会保留。
        std::cerr << error.what() << '\n';
        return 1;
    }
}
