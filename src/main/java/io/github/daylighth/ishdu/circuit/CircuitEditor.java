package io.github.daylighth.ishdu.circuit;

import java.io.IOException;
import java.util.Map;
import java.util.Random;
import java.util.WeakHashMap;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.structure.Structure;
import net.minecraft.structure.StructurePlacementData;
import net.minecraft.text.LiteralText;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.world.World;

/** Server-thread state for one connected player. A clipboard can cross dimensions. */
public final class CircuitEditor {
    private static final Map<ServerPlayerEntity, CircuitEditor> EDITORS = new WeakHashMap<>();

    private final Map<ServerWorld, BlockPos[]> corners = new WeakHashMap<>();
    private Circuit clipboard;
    private boolean skipAir;

    private CircuitEditor() {}

    static CircuitEditor of(ServerPlayerEntity player) {
        return EDITORS.computeIfAbsent(player, ignored -> new CircuitEditor());
    }

    public static void select(ServerPlayerEntity player, ServerWorld world, int number, BlockPos pos) {
        BlockPos[] points = of(player).corners.computeIfAbsent(world, ignored -> new BlockPos[2]);
        points[number - 1] = pos.toImmutable();
        player.networkHandler.sendPacket(SelectionPacket.create(world.getRegistryKey().getValue(), points[0], points[1]));
        String message = "pos" + number + ": " + xyz(pos);
        if (points[0] != null && points[1] != null) {
            message += " / size " + xyz(dimensions(points[0], points[1]));
        }
        player.sendMessage(new LiteralText(message), false);
    }

    private static BlockPos dimensions(BlockPos a, BlockPos b) {
        return new BlockPos(Math.abs(a.getX() - b.getX()) + 1, Math.abs(a.getY() - b.getY()) + 1,
                Math.abs(a.getZ() - b.getZ()) + 1);
    }

    private BlockPos[] selectionCorners(ServerWorld world) throws IOException {
        BlockPos[] points = corners.get(world);
        if (points == null || points[0] == null || points[1] == null) {
            throw new IOException("Select two blocks with a wooden axe (left and right click) in this dimension");
        }
        return points;
    }

    Circuit selection(ServerWorld world, BlockPos anchor) throws IOException {
        BlockPos[] points = selectionCorners(world);
        return capture(world, points[0], points[1], anchor);
    }

    private static BlockPos minCorner(BlockPos a, BlockPos b) {
        return new BlockPos(Math.min(a.getX(), b.getX()), Math.min(a.getY(), b.getY()),
                Math.min(a.getZ(), b.getZ()));
    }

    static Circuit capture(ServerWorld world, BlockPos a, BlockPos b, BlockPos anchor) throws IOException {
        BlockPos origin = minCorner(a, b);
        BlockPos size = dimensions(a, b);
        checkRegion(world, origin, size);
        BlockPos worldAnchor = anchor == null ? origin : anchor;
        return Circuit.capture(world, origin, size, worldAnchor)
                .withSource(new Circuit.Source(worldAnchor, world.getRegistryKey().getValue()));
    }

    void copy(Circuit circuit, boolean skipAir) {
        this.clipboard = circuit;
        this.skipAir = skipAir;
    }

    String paste(ServerWorld world, BlockPos target, boolean ignoreAir, boolean replace) throws IOException {
        if (clipboard == null) {
            throw new IOException("Clipboard empty. Use //copy or /ishdu load <name>");
        }
        return place(world, clipboard, target, skipAir || ignoreAir, replace);
    }

    // A named paste uses the clipboard anchor. A selection binds in place without copying blocks.
    String bind(ServerWorld world, CircuitInstances instances, String name, BlockPos target) throws IOException {
        instances.checkName(name);
        BlockPos origin;
        BlockPos size;
        if (target == null) {
            BlockPos[] points = selectionCorners(world);
            origin = minCorner(points[0], points[1]);
            size = dimensions(points[0], points[1]);
            checkRegion(world, origin, size);
        } else {
            if (clipboard == null) throw new IOException("Clipboard empty. Use //copy or /ishdu load <name>");
            origin = target.subtract(clipboard.anchor());
            size = clipboard.size();
            paste(world, target, false, false);
        }
        instances.add(name, world, origin, size);
        return "Bound " + name + " / origin " + xyz(origin) + " / size " + xyz(size);
    }

    String stack(ServerWorld world, int count, Direction direction, boolean skipAir, boolean replace)
            throws IOException {
        BlockPos[] points = selectionCorners(world);
        BlockPos origin = minCorner(points[0], points[1]);
        Circuit snapshot = capture(world, points[0], points[1], origin);
        if (skipAir && snapshot.isAllAir()) {
            throw new IOException("Selection contains only air");
        }
        Direction.Axis axis = direction.getAxis();
        Circuit repeated = snapshot.repeat(axis, count);
        BlockPos size = snapshot.size();
        int stride = axis.choose(size.getX(), size.getY(), size.getZ());
        int offset = direction.getDirection() == Direction.AxisDirection.NEGATIVE ? stride * count : stride;
        // The copies form one contiguous volume. Preflight that entire volume before writing.
        BlockPos target = origin.offset(direction, offset);
        String placed = place(world, repeated, target, skipAir, replace);
        return "Stacked " + count + " copies " + direction.getName() + " / " + placed;
    }

    static String xyz(BlockPos pos) {
        return pos.getX() + " " + pos.getY() + " " + pos.getZ();
    }

    private static BlockPos checkBounds(ServerWorld world, BlockPos origin, BlockPos size) throws IOException {
        Circuit.volume(size);
        BlockPos end = origin.add(size).add(-1, -1, -1);
        if (World.isHeightInvalid(origin) || World.isHeightInvalid(end)
                || !world.getWorldBorder().contains(origin) || !world.getWorldBorder().contains(end)) {
            throw new IOException("Selection outside world bounds");
        }
        return end;
    }

    private static void checkRegion(ServerWorld world, BlockPos origin, BlockPos size) throws IOException {
        BlockPos end = checkBounds(world, origin, size);
        for (int x = origin.getX() >> 4; x <= (end.getX() >> 4); x++) {
            for (int z = origin.getZ() >> 4; z <= (end.getZ() >> 4); z++) {
                if (!world.isChunkLoaded(x, z)) {
                    throw new IOException("Chunk not loaded: " + x + " " + z);
                }
            }
        }
    }

    static void forceDriverChunks(ServerWorld world, BlockPos origin, BlockPos size) throws IOException {
        BlockPos end = checkBounds(world, origin, size);
        for (int x = origin.getX() >> 4; x <= end.getX() >> 4; x++) {
            for (int z = origin.getZ() >> 4; z <= end.getZ() >> 4; z++) {
                world.setChunkForced(x, z, true);
            }
        }
    }

    static BlockPos placementOrigin(Circuit circuit, BlockPos target) throws IOException {
        BlockPos anchor = circuit.anchor();
        try {
            return new BlockPos(Math.subtractExact(target.getX(), anchor.getX()),
                    Math.subtractExact(target.getY(), anchor.getY()),
                    Math.subtractExact(target.getZ(), anchor.getZ()));
        } catch (ArithmeticException invalid) {
            throw new IOException("Placement outside world bounds", invalid);
        }
    }

    static String place(ServerWorld world, Circuit circuit, BlockPos target,
                        boolean skipAir, boolean replace) throws IOException {
        BlockPos origin = placementOrigin(circuit, target);
        checkRegion(world, origin, circuit.size());
        if (!replace) {
            BlockPos occupied = circuit.firstOccupied(world, origin, skipAir);
            if (occupied != null) {
                throw new IOException("Occupied at " + xyz(occupied) + ". Append replace to overwrite");
            }
        }
        Structure structure = circuit.toStructure(skipAir);
        Circuit previous = Circuit.capture(world, origin, circuit.size(), origin);
        try {
            placeStructure(world, origin, structure);
        } catch (RuntimeException failure) {
            // Best effort: neighbor updates can also affect the surrounding world.
            try {
                placeStructure(world, origin, previous.toStructure(false));
            } catch (RuntimeException rollback) {
                failure.addSuppressed(rollback);
            }
            throw failure;
        }
        return "Placed at " + xyz(origin) + " / size " + xyz(circuit.size());
    }

    private static void placeStructure(ServerWorld world, BlockPos origin, Structure structure) {
        StructurePlacementData settings = new StructurePlacementData().setIgnoreEntities(true);
        // Notify listeners. Structure.place performs the final neighbor update pass.
        if (!structure.place(world, origin, origin, settings, new Random(), 2)) {
            throw new IllegalStateException("Vanilla structure placement failed");
        }
    }
}
