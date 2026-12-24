#include <ishdu.hpp>
#include <iostream>

using namespace ishdu;

// 你可以在这里定义自己的模块类型。

void run(World& world) {
    // 进入这里时，世界已经暂停。把你的驱动逻辑写在这里。
    auto tick = world.time();
    std::cout << "tick = " << tick << '\n';
}

int main(int argc, char** argv) {
    if (argc != 2) {
        std::cerr << "Usage: and_gate /path/to/and_gate.vxc\n";
        return 2;
    }

    try {
        World world;
        world.freeze();
        // 这里的{x, y, z}要填入你自己的坐标
        // auto my_machine = world.load_vxc_file(argv[1], {x, y, z});
        // run(world, my_machine);
        // 你也可以考虑写回
        // my_machine.writeback_save(
        //     "/path/to/saves/my_world",
        //     "minecraft:overworld",
        //     {x, y, z}   
        // );
        world.resume();
    } catch (const std::exception& error) {
        std::cerr << error.what() << '\n';
        return 1;
    }
}