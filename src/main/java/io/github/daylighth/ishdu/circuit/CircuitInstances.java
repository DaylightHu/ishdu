package io.github.daylighth.ishdu.circuit;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import net.minecraft.block.BlockState;
import net.minecraft.block.LeverBlock;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.registry.Registry;
import net.minecraft.util.registry.RegistryKey;
import org.apache.logging.log4j.LogManager;

/** Bindings to live blocks. Loaded regions are private to the driver connection. */
public final class CircuitInstances {
    private static final class Region {
        final ServerWorld world;
        final BlockPos origin;
        final BlockPos size;
        final BlockPos anchor;
        final Circuit.Source source;

        Region(ServerWorld world, BlockPos origin, BlockPos size, BlockPos anchor, Circuit.Source source) {
            this.world = world;
            this.origin = origin.toImmutable();
            this.size = size.toImmutable();
            this.anchor = anchor.toImmutable();
            this.source = source;
        }

        BlockPos resolve(String[] fields, boolean worldCoordinates) throws IOException {
            String error = worldCoordinates ? "coordinate-outside-instance" : "invalid-local-coordinate";
            int x = coordinate(fields[2], worldCoordinates ? origin.getX() : 0, size.getX(), error);
            int y = coordinate(fields[3], worldCoordinates ? origin.getY() : 0, size.getY(), error);
            int z = coordinate(fields[4], worldCoordinates ? origin.getZ() : 0, size.getZ(), error);
            BlockPos pos = origin.add(x, y, z);
            if (!world.getWorldBorder().contains(pos)) throw new IOException("outside-world-border");
            if (!world.isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4)) {
                throw new IOException("port-chunk-unloaded");
            }
            return pos;
        }

        private static int coordinate(String text, int origin, int limit, String error) throws IOException {
            try {
                long local = (long) Integer.parseInt(text) - origin;
                if (local >= 0 && local < limit) return (int) local;
            } catch (NumberFormatException ignored) {
                // Overflow and invalid coordinates are rejected before touching the world.
            }
            throw new IOException(error);
        }
    }

    private final Map<String, Region> regions = new HashMap<>();
    private int nextLoadedId = 1;

    // Manual bindings are read-only while the listener is open.
    public CircuitInstances forConnection() {
        CircuitInstances instances = new CircuitInstances();
        instances.regions.putAll(regions);
        return instances;
    }

    public String loadVxc(ServerWorld world, String command) throws IOException {
        String[] fields = command.split(" ", -1);
        boolean atSource = fields.length >= 2 && fields[1].equals("source");
        int arguments = atSource ? 2 : 4;
        boolean replace = fields.length == arguments + 1 && fields[arguments].equals("replace");
        if (fields.length != arguments && !replace) throw new IOException("invalid-load-command");

        Circuit circuit = CircuitFile.read(CircuitFile.path(
                CircuitFile.directory(world.getServer()), fields[0]));
        BlockPos target;
        if (atSource) {
            if (!Boolean.getBoolean("ishdu.driverRun")) throw new IOException("Managed run required");
            if (circuit.source() == null) throw new IOException("VXC has no saved source location");
            target = circuit.source().anchor;
            world = world.getServer().getWorld(RegistryKey.of(Registry.DIMENSION, circuit.source().dimension));
            if (world == null) throw new IOException("Source dimension is unavailable in the managed world");
        } else {
            try {
                target = coordinates(fields, 1);
            } catch (NumberFormatException invalid) {
                throw new IOException("invalid-anchor", invalid);
            }
        }
        BlockPos origin = CircuitEditor.placementOrigin(circuit, target);
        try {
            if (Boolean.getBoolean("ishdu.driverRun")) {
                CircuitEditor.forceDriverChunks(world, origin, circuit.size());
            }
            CircuitEditor.place(world, circuit, target, false, replace);
        } catch (RuntimeException failure) {
            LogManager.getLogger("Ishdu").error("Failed to place driver circuit " + fields[0], failure);
            throw new IOException("placement-failed", failure);
        }

        String name;
        do {
            name = "vxc-" + nextLoadedId++;
        } while (regions.containsKey(name));
        regions.put(name, new Region(world, origin, circuit.size(), target, circuit.source()));
        return name;
    }

    public void writebackVxc(String command) throws IOException {
        String[] fields = command.split(" ", -1);
        boolean overwrite = fields.length == 3 && fields[2].equals("overwrite");
        if (fields.length != 2 && !overwrite) throw new IOException("invalid-writeback-command");

        Region region = regions.get(fields[0]);
        if (region == null) throw new IOException("unknown-instance");
        CircuitFile.write(CircuitFile.path(CircuitFile.directory(region.world.getServer()), fields[1]),
                snapshot(region), overwrite);
    }

    public void writebackSave(String command) throws IOException {
        if (!Boolean.getBoolean("ishdu.driverRun")) throw new IOException("Managed run required");
        String[] fields = command.split(" ", -1);
        if (fields.length != 2 && fields.length != 6) throw new IOException("Invalid save writeback arguments");
        Region region = regions.get(fields[0]);
        if (region == null) throw new IOException("unknown-instance");

        try {
            Circuit.Source target = region.source;
            if (fields.length == 6) {
                target = new Circuit.Source(coordinates(fields, 2), new Identifier(fields[1]));
            }
            if (target == null) throw new IOException("VXC has no saved source location");
            Path save = decodePath(fields[fields.length - 1]);
            SaveWriteback.write(save, target.dimension, target.anchor, snapshot(region));
        } catch (RuntimeException failure) {
            throw new IOException("Save writeback failed: " + failure.getMessage(), failure);
        }
    }

    private static BlockPos coordinates(String[] fields, int start) {
        return new BlockPos(Integer.parseInt(fields[start]), Integer.parseInt(fields[start + 1]),
                Integer.parseInt(fields[start + 2]));
    }

    private static Circuit snapshot(Region region) throws IOException {
        BlockPos end = region.origin.add(region.size).add(-1, -1, -1);
        return CircuitEditor.capture(region.world, region.origin, end, region.anchor).withSource(region.source);
    }

    private static Path decodePath(String encoded) throws IOException {
        if (encoded.isEmpty() || encoded.length() % 2 != 0) {
            throw new IOException("Invalid save path");
        }
        byte[] path = new byte[encoded.length() / 2];
        for (int i = 0; i < path.length; i++) {
            int high = Character.digit(encoded.charAt(2 * i), 16);
            int low = Character.digit(encoded.charAt(2 * i + 1), 16);
            if (high < 0 || low < 0) throw new IOException("Invalid save path");
            path[i] = (byte) (16 * high + low);
        }
        Path result = Paths.get(new String(path, StandardCharsets.UTF_8));
        if (!result.isAbsolute()) throw new IOException("Expected an absolute save path");
        return result;
    }

    void checkName(String name) throws IOException {
        if (!name.matches("[A-Za-z0-9_-]{1,24}")) throw new IOException("Use 1-24 letters, digits, _ or -");
        if (regions.containsKey(name)) throw new IOException("Already bound. Use /ishdu unbind " + name);
    }

    final class Binding {
        private final String name;
        private final Region region;

        Binding(String name, ServerWorld world, BlockPos origin, BlockPos size) {
            this.name = name;
            region = new Region(world, origin, size, origin, null);
        }

        void checkReplay(boolean redo) throws IOException {
            if (redo) {
                checkName(name);
            } else if (regions.get(name) != region) {
                throw new IOException("Binding changed since paste: " + name);
            }
        }

        void apply(boolean present) {
            if (present) {
                regions.put(name, region);
            } else {
                regions.remove(name);
            }
        }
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
        boolean worldCoordinates = fields[0].equals("POWER_AT") || fields[0].equals("LEVER_AT");
        boolean signal = fields[0].equals("POWER") || fields[0].equals("POWER_AT");
        if (signal) {
            if (fields.length != 6) throw new IOException("invalid-port-command");
        } else if ((!fields[0].equals("LEVER") && !fields[0].equals("LEVER_AT"))
                || (fields.length != 5 && fields.length != 6)) {
            throw new IOException("invalid-port-command");
        }
        Region region = regions.get(fields[1]);
        if (region == null) throw new IOException("unknown-instance");
        BlockPos pos = region.resolve(fields, worldCoordinates);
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
