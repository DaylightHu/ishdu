package io.github.daylighth.voxilator.circuit;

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

    Circuit selection(ServerWorld world, BlockPos anchor) throws IOException {
        BlockPos[] points = corners.get(world);
        if (points == null || points[0] == null || points[1] == null) {
            throw new IOException("Select two blocks with a wooden axe (left and right click) in this dimension");
        }
        return capture(world, points[0], points[1], anchor);
    }

    static Circuit capture(ServerWorld world, BlockPos a, BlockPos b, BlockPos anchor) throws IOException {
        BlockPos origin = new BlockPos(Math.min(a.getX(), b.getX()), Math.min(a.getY(), b.getY()),
                Math.min(a.getZ(), b.getZ()));
        BlockPos size = dimensions(a, b);
        checkRegion(world, origin, size);
        return Circuit.capture(world, origin, size, anchor == null ? origin : anchor);
    }

    void copy(Circuit circuit, boolean skipAir) {
        this.clipboard = circuit;
        this.skipAir = skipAir;
    }

    String paste(ServerWorld world, BlockPos target, boolean ignoreAir, boolean replace) throws IOException {
        if (clipboard == null) {
            throw new IOException("Clipboard empty. Use //copy or //schem load <name>");
        }
        return place(world, clipboard, target, skipAir || ignoreAir, replace);
    }

    static String xyz(BlockPos pos) {
        return pos.getX() + " " + pos.getY() + " " + pos.getZ();
    }

    private static void checkRegion(ServerWorld world, BlockPos origin, BlockPos size) throws IOException {
        Circuit.volume(size);
        BlockPos end = origin.add(size).add(-1, -1, -1);
        if (World.isHeightInvalid(origin) || World.isHeightInvalid(end)
                || !world.getWorldBorder().contains(origin) || !world.getWorldBorder().contains(end)) {
            throw new IOException("Selection outside world bounds");
        }
        for (int x = origin.getX() >> 4; x <= (end.getX() >> 4); x++) {
            for (int z = origin.getZ() >> 4; z <= (end.getZ() >> 4); z++) {
                if (!world.isChunkLoaded(x, z)) {
                    throw new IOException("Chunk not loaded: " + x + " " + z);
                }
            }
        }
    }

    static String place(ServerWorld world, Circuit circuit, BlockPos target,
                        boolean skipAir, boolean replace) throws IOException {
        BlockPos origin = target.subtract(circuit.anchor());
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
