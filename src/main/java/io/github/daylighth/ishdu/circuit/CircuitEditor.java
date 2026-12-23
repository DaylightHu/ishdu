package io.github.daylighth.ishdu.circuit;

import io.github.daylighth.ishdu.runtime.DriverRuntime;
import java.io.IOException;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.WeakHashMap;
import net.minecraft.block.Block;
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
    private static final int HISTORY_LIMIT = 15;
    private static final Map<ServerPlayerEntity, CircuitEditor> EDITORS = new WeakHashMap<>();

    private final Map<ServerWorld, BlockPos[]> corners = new WeakHashMap<>();
    private final Map<ServerWorld, History> histories = new WeakHashMap<>();
    private Circuit clipboard;
    private boolean skipAir;

    private static final class RegionEdit {
        final BlockPos origin;
        final Circuit before;
        final Circuit after;
        final BitSet cells;

        RegionEdit(BlockPos origin, Circuit before, Circuit after, BitSet cells) {
            this.origin = origin.toImmutable();
            this.before = before;
            this.after = after;
            this.cells = cells;
        }
    }

    private static final class Edit {
        final List<RegionEdit> regions;
        final CircuitInstances.Binding binding;

        Edit(List<RegionEdit> regions, CircuitInstances.Binding binding) {
            this.regions = regions;
            this.binding = binding;
        }
    }

    private static final class History {
        final List<Edit> edits = new ArrayList<>();
        int cursor;

        void record(Edit edit) {
            edits.subList(cursor, edits.size()).clear();
            edits.add(edit);
            if (edits.size() > HISTORY_LIMIT) edits.remove(0);
            cursor = edits.size();
        }
    }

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
        return placeEdit(world, clipboard, target, skipAir || ignoreAir, replace);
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
            origin = placementOrigin(clipboard, target);
            size = clipboard.size();
        }
        CircuitInstances.Binding binding = instances.new Binding(name, world, origin, size);
        if (target != null) {
            place(world, clipboard, target, skipAir, false, this, binding);
        }
        binding.apply(true);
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
        String placed = placeEdit(world, repeated, target, skipAir, replace);
        return "Stacked " + count + " copies " + direction.getName() + " / " + placed;
    }

    String move(ServerWorld world, int distance, Direction direction, boolean skipAir, boolean replace)
            throws IOException {
        BlockPos[] points = selectionCorners(world);
        BlockPos origin = minCorner(points[0], points[1]);
        Circuit snapshot = capture(world, points[0], points[1], origin);
        BlockPos size = snapshot.size();
        BlockPos target;
        try {
            target = new BlockPos(Math.addExact(origin.getX(), direction.getOffsetX() * distance),
                    Math.addExact(origin.getY(), direction.getOffsetY() * distance),
                    Math.addExact(origin.getZ(), direction.getOffsetZ() * distance));
        } catch (ArithmeticException invalid) {
            throw new IOException("Selection outside world bounds", invalid);
        }
        checkRegion(world, target, size);
        BitSet moved = snapshot.placementCells(skipAir);
        if (moved.isEmpty()) throw new IOException("Selection contains only air");
        if (!replace) {
            BlockPos occupied = snapshot.firstOccupied(world, target, moved, origin);
            if (occupied != null) {
                throw new IOException("Occupied at " + xyz(occupied) + ". Append replace to overwrite");
            }
        }

        List<RegionEdit> regions = new ArrayList<>(2);
        int axisLength = direction.getAxis().choose(size.getX(), size.getY(), size.getZ());
        BitSet writes = new BitSet();
        if (distance <= axisLength) {
            // Place touching regions together so vanilla sees the complete move during neighbor updates.
            BlockPos start = minCorner(origin, target);
            BlockPos end = origin.equals(start) ? target : origin;
            BlockPos moveSize = size.add(end.subtract(start));
            Circuit before = Circuit.captureEdit(world, start, moveSize);
            Circuit after = snapshot.movePlacement(moveSize, origin.subtract(start), target.subtract(start),
                    moved, writes);
            regions.add(new RegionEdit(start, before, after, writes));
        } else {
            // Snapshot only the endpoints of a long move.
            Circuit cleared = snapshot.movePlacement(size, BlockPos.ORIGIN, null, moved, writes);
            regions.add(new RegionEdit(origin, snapshot, cleared, writes));
            Circuit before = Circuit.capture(world, target, size, target);
            regions.add(new RegionEdit(target, before, snapshot, moved));
        }
        List<RegionEdit> recorded = applyRegions(world, regions, true);
        if (!recorded.isEmpty()) {
            histories.computeIfAbsent(world, ignored -> new History()).record(new Edit(recorded, null));
        }
        return "Moved " + distance + " blocks " + direction.getName() + " / origin " + xyz(target);
    }

    String replace(ServerWorld world, Block from, Block to) throws IOException {
        BlockPos[] points = selectionCorners(world);
        BlockPos origin = minCorner(points[0], points[1]);
        BlockPos size = dimensions(points[0], points[1]);
        checkRegion(world, origin, size);
        if (from == to) return "Replaced: 0 blocks";

        Circuit before = Circuit.capture(world, origin, size, origin);
        BitSet cells = new BitSet();
        Circuit after = before.replacing(world, from, to, cells);
        if (cells.isEmpty()) return "Replaced: 0 blocks";

        List<RegionEdit> recorded = applyRegions(world,
                Collections.singletonList(new RegionEdit(origin, before, after, cells)), true);
        if (recorded.isEmpty()) return "Replaced: 0 blocks";
        histories.computeIfAbsent(world, ignored -> new History()).record(new Edit(recorded, null));
        cells.and(recorded.get(0).cells);
        return "Replaced: " + cells.cardinality() + " blocks";
    }

    String replay(ServerWorld world, boolean redo) throws IOException {
        History history = histories.get(world);
        int index = history == null ? -1 : history.cursor - (redo ? 0 : 1);
        if (history == null || index < 0 || index >= history.edits.size()) {
            throw new IOException(redo ? "No region edit to redo" : "No region edit to undo");
        }
        Edit edit = history.edits.get(index);
        if (edit.binding != null) {
            DriverRuntime.of(world.getServer()).editInstances();
            edit.binding.checkReplay(redo);
        }
        List<RegionEdit> replay = new ArrayList<>(edit.regions.size());
        for (RegionEdit region : edit.regions) {
            Circuit target = redo ? region.after : region.before;
            checkLoadedRegion(world, region.origin, target.size());
            if (!region.cells.isEmpty()) {
                Circuit previous = Circuit.captureEdit(world, region.origin, target.size());
                replay.add(new RegionEdit(region.origin, previous, target, region.cells));
            }
        }
        applyRegions(world, replay, false);
        if (edit.binding != null) edit.binding.apply(redo);
        history.cursor += redo ? 1 : -1;
        return (redo ? "Redid" : "Undid") + " edit at " + xyz(edit.regions.get(0).origin);
    }

    static String xyz(BlockPos pos) {
        return pos.getX() + " " + pos.getY() + " " + pos.getZ();
    }

    private static BlockPos checkBounds(ServerWorld world, BlockPos origin, BlockPos size) throws IOException {
        BlockPos end = origin.add(size).add(-1, -1, -1);
        if (World.isHeightInvalid(origin) || World.isHeightInvalid(end)
                || !world.getWorldBorder().contains(origin) || !world.getWorldBorder().contains(end)) {
            throw new IOException("Selection outside world bounds");
        }
        return end;
    }

    private static void checkRegion(ServerWorld world, BlockPos origin, BlockPos size) throws IOException {
        Circuit.volume(size);
        checkLoadedRegion(world, origin, size);
    }

    private static void checkLoadedRegion(ServerWorld world, BlockPos origin, BlockPos size) throws IOException {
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
        Circuit.volume(size);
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
        return place(world, circuit, target, skipAir, replace, null, null);
    }

    String placeEdit(ServerWorld world, Circuit circuit, BlockPos target,
                     boolean skipAir, boolean replace) throws IOException {
        return place(world, circuit, target, skipAir, replace, this, null);
    }

    private static String place(ServerWorld world, Circuit circuit, BlockPos target,
                                boolean skipAir, boolean replace, CircuitEditor editor,
                                CircuitInstances.Binding binding) throws IOException {
        BlockPos origin = placementOrigin(circuit, target);
        checkRegion(world, origin, circuit.size());
        BitSet cells = circuit.placementCells(skipAir);
        if (!replace) {
            BlockPos occupied = circuit.firstOccupied(world, origin, cells, null);
            if (occupied != null) {
                throw new IOException("Occupied at " + xyz(occupied) + ". Append replace to overwrite");
            }
        }
        Structure structure = circuit.toStructure(cells);
        Circuit previous = Circuit.capture(world, origin, circuit.size(), origin);
        try {
            // Clear replaced inventories before vanilla can drop their contents.
            if (editor != null) previous.clearBlockEntities(world, origin, cells);
            placeStructure(world, origin, structure);
            if (editor != null) {
                Circuit after = Circuit.capture(world, origin, circuit.size(), origin);
                BitSet changed = previous.changedCells(after);
                if (!changed.isEmpty() || binding != null) {
                    editor.histories.computeIfAbsent(world, ignored -> new History())
                            .record(new Edit(Collections.singletonList(new RegionEdit(origin, previous, after, changed)),
                                    binding));
                }
            }
        } catch (IOException | RuntimeException failure) {
            rollback(world, origin, previous, failure);
            throw failure;
        }
        return "Placed at " + xyz(origin) + " / size " + xyz(circuit.size());
    }

    private static List<RegionEdit> applyRegions(ServerWorld world, List<RegionEdit> regions, boolean record)
            throws IOException {
        List<Structure> structures = new ArrayList<>(regions.size());
        for (RegionEdit region : regions) structures.add(region.after.toStructure(region.cells));
        int applied = 0;
        try {
            while (applied < regions.size()) {
                Structure structure = structures.get(applied);
                RegionEdit region = regions.get(applied++);
                region.before.clearBlockEntities(world, region.origin, region.cells);
                placeStructure(world, region.origin, structure);
                region.after.restoreLootTables(world, region.origin, region.cells);
            }
            if (!record) return Collections.emptyList();
            List<RegionEdit> recorded = new ArrayList<>(regions.size());
            for (RegionEdit region : regions) {
                Circuit after = Circuit.captureEdit(world, region.origin, region.before.size());
                BitSet changed = region.before.changedCells(after);
                if (!changed.isEmpty()) recorded.add(new RegionEdit(region.origin, region.before, after, changed));
            }
            return recorded;
        } catch (IOException | RuntimeException failure) {
            while (applied > 0) {
                RegionEdit region = regions.get(--applied);
                rollback(world, region.origin, region.before, failure);
            }
            throw failure;
        }
    }

    private static void rollback(ServerWorld world, BlockPos origin, Circuit previous, Exception failure) {
        // Best effort: neighbor updates can also affect the surrounding world.
        try {
            BitSet cells = previous.placementCells(false);
            placeStructure(world, origin, previous.toStructure(cells));
            previous.restoreLootTables(world, origin, cells);
        } catch (RuntimeException rollback) {
            failure.addSuppressed(rollback);
        }
    }

    private static void placeStructure(ServerWorld world, BlockPos origin, Structure structure) {
        StructurePlacementData settings = new StructurePlacementData().setIgnoreEntities(true);
        // Notify listeners. Structure.place performs the final neighbor update pass.
        if (!structure.place(world, origin, origin, settings, new Random(), 2)) {
            throw new IllegalStateException("Vanilla structure placement failed");
        }
    }
}
