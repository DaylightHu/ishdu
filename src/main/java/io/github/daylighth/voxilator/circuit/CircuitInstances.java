package io.github.daylighth.voxilator.circuit;

import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import net.minecraft.block.BlockState;
import net.minecraft.block.LeverBlock;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

/** Server-lifetime bindings to live blocks. No copied circuit state or separate clocks. */
public final class CircuitInstances {
    private static final class Region {
        final ServerWorld world;
        final BlockPos origin;
        final BlockPos size;

        Region(ServerWorld world, BlockPos origin, BlockPos size) {
            this.world = world;
            this.origin = origin.toImmutable();
            this.size = size.toImmutable();
        }

        BlockPos resolve(String[] fields) throws IOException {
            int x = coordinate(fields[2], size.getX());
            int y = coordinate(fields[3], size.getY());
            int z = coordinate(fields[4], size.getZ());
            BlockPos pos = origin.add(x, y, z);
            if (!world.getWorldBorder().contains(pos)) throw new IOException("outside-world-border");
            if (!world.isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4)) {
                throw new IOException("port-chunk-unloaded");
            }
            return pos;
        }

        private static int coordinate(String text, int limit) throws IOException {
            try {
                int value = Integer.parseInt(text);
                if (value >= 0 && value < limit) return value;
            } catch (NumberFormatException ignored) {
                // Overflow and invalid coordinates are rejected before touching the world.
            }
            throw new IOException("invalid-local-coordinate");
        }
    }

    private final Map<String, Region> regions = new HashMap<>();

    void checkName(String name) throws IOException {
        if (!name.matches("[A-Za-z0-9_-]{1,24}")) throw new IOException("Use 1-24 letters, digits, _ or -");
        if (regions.containsKey(name)) throw new IOException("Already bound. Use /voxilator unbind " + name);
    }

    void add(String name, ServerWorld world, BlockPos origin, BlockPos size) {
        regions.put(name, new Region(world, origin, size));
    }

    void remove(String name) throws IOException {
        if (regions.remove(name) == null) throw new IOException("Unknown instance " + name);
    }

    // Each entry is resolved on the server thread. A bus validates all endpoints
    // before applying any change. Vanilla neighbor updates still run in write order.
    private static final class Port {
        final ServerWorld world;
        final BlockPos pos;
        final Direction side;
        final Boolean target;

        Port(ServerWorld world, BlockPos pos, Direction side, Boolean target) {
            this.world = world;
            this.pos = pos;
            this.side = side;
            this.target = target;
        }

        BlockState lever() throws IOException {
            BlockState state = world.getBlockState(pos);
            if (!(state.getBlock() instanceof LeverBlock)) throw new IOException("expected-lever");
            return state;
        }

        int apply() throws IOException {
            if (side != null) {
                // API side points out of the source. Vanilla queries from receiver to source.
                return world.getEmittedRedstonePower(pos, side.getOpposite());
            }
            BlockState state = lever();
            if (target != null && !target.equals(state.get(LeverBlock.POWERED))) {
                // Yarn 1.16.2+build.47: vanilla toggle including support block notifications.
                ((LeverBlock) state.getBlock()).method_21846(state, world, pos);
                state = lever();
                if (!target.equals(state.get(LeverBlock.POWERED))) throw new IOException("lever-write-failed");
            }
            return state.get(LeverBlock.POWERED) ? 1 : 0;
        }
    }

    private Port resolve(String command) throws IOException {
        String[] fields = command.split(" ", -1);
        boolean signal = fields[0].equals("POWER");
        if (signal) {
            if (fields.length != 6) throw new IOException("invalid-port-command");
        } else if (!fields[0].equals("LEVER") || (fields.length != 5 && fields.length != 6)) {
            throw new IOException("invalid-port-command");
        }
        Region region = regions.get(fields[1]);
        if (region == null) throw new IOException("unknown-instance");
        BlockPos pos = region.resolve(fields);
        if (signal) {
            for (Direction side : Direction.values()) {
                if (side.getName().equals(fields[5])) return new Port(region.world, pos, side, null);
            }
            throw new IOException("invalid-output-side");
        }
        Boolean target = null;
        if (fields.length == 6) {
            if (!fields[5].equals("0") && !fields[5].equals("1")) throw new IOException("expected-bit");
            target = fields[5].equals("1");
        }
        return new Port(region.world, pos, null, target);
    }

    public int access(String command) throws IOException {
        return resolve(command).apply();
    }

    // BUS contains either reads or writes. The first endpoint is bit zero.
    public String bus(String command) throws IOException {
        String[] entries = command.split("[|]", 65);
        if (entries.length > 64) throw new IOException("bus-too-wide");
        Port[] ports = new Port[entries.length];
        Map<ServerWorld, Set<BlockPos>> written = new HashMap<>();
        for (int i = 0; i < entries.length; ++i) {
            Port port = resolve(entries[i]);
            ports[i] = port;
            if ((port.target == null) != (ports[0].target == null)) throw new IOException("mixed-bus");
            if (port.target != null) {
                port.lever();
                if (!written.computeIfAbsent(port.world, w -> new HashSet<>()).add(port.pos)) {
                    throw new IOException("duplicate-input");
                }
            }
        }
        StringBuilder bits = new StringBuilder(ports.length);
        for (Port port : ports) bits.append(port.apply() > 0 ? '1' : '0');
        return bits.toString();
    }
}
