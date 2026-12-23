package io.github.daylighth.ishdu.circuit;

import java.io.IOException;
import java.util.BitSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import net.minecraft.SharedConstants;
import net.minecraft.block.Block;
import net.minecraft.block.BlockEntityProvider;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.block.entity.LootableContainerBlockEntity;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtHelper;
import net.minecraft.structure.Structure;
import net.minecraft.util.Clearable;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.world.BlockView;

/** One VXC v1 volume. Local coordinates are relative to its minimum corner. */
public final class Circuit {
    // Placement expands the dense array into vanilla structure records on the server thread.
    private static final int MAX_VOLUME = 128 * 1024;
    private static final int DATA_VERSION = SharedConstants.getGameVersion().getWorldVersion();

    private final BlockPos size;
    private final BlockPos anchor;
    private final ListTag palette;
    private final int[] blocks;
    private final Map<Integer, CompoundTag> entities;
    private final Source source;

    static final class Source {
        final BlockPos anchor;
        final Identifier dimension;

        Source(BlockPos anchor, Identifier dimension) {
            this.anchor = anchor.toImmutable();
            this.dimension = dimension;
        }
    }

    private Circuit(BlockPos size, BlockPos anchor, ListTag palette, int[] blocks,
                    Map<Integer, CompoundTag> entities, Source source) {
        this.size = size;
        this.anchor = anchor;
        this.palette = palette;
        this.blocks = blocks;
        this.entities = entities;
        this.source = source;
    }

    Source source() {
        return source;
    }

    Circuit withSource(Source source) {
        return new Circuit(size, anchor, palette, blocks, entities, source);
    }

    public BlockPos size() {
        return size;
    }

    public BlockPos anchor() {
        return anchor;
    }

    int index(int x, int y, int z) {
        return (y * size.getZ() + z) * size.getX() + x;
    }

    BlockState[] blockStates() {
        return blockStates(palette);
    }

    private static BlockState[] blockStates(ListTag palette) {
        BlockState[] states = new BlockState[palette.size()];
        for (int i = 0; i < states.length; i++) {
            states[i] = NbtHelper.toBlockState(palette.getCompound(i));
        }
        return states;
    }

    BlockState state(int index, BlockState[] states) {
        return states[blocks[index]];
    }

    CompoundTag blockEntity(int index) {
        CompoundTag entity = entities.get(index);
        return entity == null ? null : entity.copy();
    }

    static int volume(BlockPos size) throws IOException {
        return volume(size, MAX_VOLUME);
    }

    private static int volume(BlockPos size, int limit) throws IOException {
        int x = size.getX(), y = size.getY(), z = size.getZ();
        if (x <= 0 || y <= 0 || z <= 0 || y > 256 || (long) x * z > limit / y) {
            throw new IOException("Invalid dimensions or selection exceeds " + limit + " cells");
        }
        return x * y * z;
    }

    // X changes fastest, then Z, then Y. Air occupies a cell like any other state.
    private static BlockPos local(BlockPos size, int index) {
        int row = index / size.getX();
        return new BlockPos(index % size.getX(), row / size.getZ(), row % size.getZ());
    }

    /** Expand a snapshot along one axis using the same palette and local block entity data. */
    Circuit repeat(Direction.Axis axis, int count) throws IOException {
        if (count < 1 || count > MAX_VOLUME / blocks.length) {
            throw new IOException("Stack exceeds " + MAX_VOLUME + " cells");
        }
        BlockPos repeatedSize = new BlockPos(
                size.getX() * (axis == Direction.Axis.X ? count : 1),
                size.getY() * (axis == Direction.Axis.Y ? count : 1),
                size.getZ() * (axis == Direction.Axis.Z ? count : 1));
        if (repeatedSize.getY() > 256) {
            throw new IOException("Stack exceeds world height");
        }
        int[] repeatedBlocks = new int[volume(repeatedSize)];
        Map<Integer, CompoundTag> repeatedEntities = new LinkedHashMap<>();
        for (int i = 0; i < repeatedBlocks.length; i++) {
            BlockPos pos = local(repeatedSize, i);
            int row = (pos.getY() % size.getY()) * size.getZ() + pos.getZ() % size.getZ();
            int source = row * size.getX() + pos.getX() % size.getX();
            repeatedBlocks[i] = blocks[source];
            CompoundTag data = entities.get(source);
            if (data != null) {
                repeatedEntities.put(i, data);
            }
        }
        return new Circuit(repeatedSize, BlockPos.ORIGIN, palette, repeatedBlocks, repeatedEntities, null);
    }

    public static Circuit capture(BlockView world, BlockPos origin, BlockPos size,
                                  BlockPos anchor) throws IOException {
        return capture(world, origin, size, anchor, MAX_VOLUME);
    }

    // A move's history can cover both the source and the destination.
    static Circuit captureEdit(BlockView world, BlockPos origin, BlockPos size) throws IOException {
        return capture(world, origin, size, origin, 2 * MAX_VOLUME);
    }

    private static Circuit capture(BlockView world, BlockPos origin, BlockPos size, BlockPos anchor,
                                   int limit) throws IOException {
        int[] blocks = new int[volume(size, limit)];
        Map<BlockState, Integer> indices = new HashMap<>();
        ListTag palette = new ListTag();
        Map<Integer, CompoundTag> entities = new LinkedHashMap<>();
        for (int i = 0; i < blocks.length; i++) {
            BlockPos pos = origin.add(local(size, i));
            BlockState state = world.getBlockState(pos);
            blocks[i] = indices.computeIfAbsent(state, value -> {
                palette.add(NbtHelper.fromBlockState(value));
                return palette.size() - 1;
            });
            if (state.getBlock() instanceof BlockEntityProvider) {
                BlockEntity entity = world.getBlockEntity(pos);
                if (entity == null) {
                    throw new IOException("Missing block entity at " + pos);
                }
                entities.put(i, entityData(entity));
            }
        }
        return new Circuit(size, anchor.subtract(origin), palette, blocks, entities, null);
    }

    private static CompoundTag entityData(BlockEntity entity) {
        CompoundTag tag = entity.toTag(new CompoundTag());
        tag.remove("x");
        tag.remove("y");
        tag.remove("z");
        return tag;
    }

    private static int[] xyz(BlockPos pos) {
        return new int[] {pos.getX(), pos.getY(), pos.getZ()};
    }

    CompoundTag encode() {
        CompoundTag root = new CompoundTag();
        root.putInt("FormatVersion", 1);
        root.putInt("DataVersion", DATA_VERSION);
        root.putIntArray("Size", xyz(size));
        root.putIntArray("Anchor", xyz(anchor));
        if (source != null) {
            CompoundTag location = new CompoundTag();
            location.putIntArray("Anchor", xyz(source.anchor));
            location.putString("Dimension", source.dimension.toString());
            root.put("Source", location);
        }
        root.put("Palette", palette);
        root.putIntArray("Blocks", blocks);
        ListTag records = new ListTag();
        entities.forEach((index, data) -> {
            CompoundTag record = new CompoundTag();
            record.putInt("Index", index);
            record.put("Data", data);
            records.add(record);
        });
        root.put("BlockEntities", records);
        return root;
    }

    private static BlockPos vector(CompoundTag tag, String name) throws IOException {
        int[] values = tag.getIntArray(name);
        if (values.length != 3) {
            throw new IOException("Expected three integers in " + name);
        }
        return new BlockPos(values[0], values[1], values[2]);
    }

    private static ListTag records(CompoundTag root, String name) throws IOException {
        if (!(root.get(name) instanceof ListTag)) {
            throw new IOException("Missing list: " + name);
        }
        ListTag list = (ListTag) root.get(name);
        if (!list.isEmpty() && !(list.get(0) instanceof CompoundTag)) {
            throw new IOException("Invalid list: " + name);
        }
        return list;
    }

    public static Circuit decode(CompoundTag root) throws IOException {
        if (!root.contains("FormatVersion", 3) || root.getInt("FormatVersion") != 1
                || !root.contains("DataVersion", 3) || root.getInt("DataVersion") != DATA_VERSION) {
            throw new IOException("Expected VXC v1, Minecraft data version " + DATA_VERSION);
        }
        BlockPos size = vector(root, "Size");
        BlockPos anchor = vector(root, "Anchor");
        int[] blocks = root.getIntArray("Blocks");
        ListTag palette = records(root, "Palette");
        if (blocks.length != volume(size) || palette.isEmpty() || palette.size() > blocks.length) {
            throw new IOException("Invalid Blocks or Palette length");
        }
        BlockState[] states = blockStates(palette);
        for (int i = 0; i < states.length; i++) {
            CompoundTag entry = palette.getCompound(i);
            // Vanilla silently substitutes defaults for unknown blocks and properties.
            if (!NbtHelper.fromBlockState(states[i]).equals(entry)) {
                throw new IOException("Unknown or incomplete block state at Palette[" + i + "]: " + entry);
            }
        }
        Map<Integer, CompoundTag> entities = new LinkedHashMap<>();
        ListTag records = records(root, "BlockEntities");
        for (int i = 0; i < records.size(); i++) {
            CompoundTag record = records.getCompound(i);
            int index = record.getInt("Index");
            CompoundTag data = record.getCompound("Data");
            if (!record.contains("Index", 3) || index < 0 || index >= blocks.length
                    || data.isEmpty() || entities.put(index, data) != null) {
                throw new IOException("Invalid block entity at record " + i);
            }
        }
        for (int i = 0; i < blocks.length; i++) {
            if (blocks[i] < 0 || blocks[i] >= states.length) {
                throw new IOException("Invalid palette index at cell " + i);
            }
            BlockState state = states[blocks[i]];
            CompoundTag data = entities.get(i);
            if ((state.getBlock() instanceof BlockEntityProvider) != (data != null)) {
                throw new IOException("Block entity mismatch at cell " + i);
            }
            if (data != null) {
                BlockEntity entity = BlockEntity.createFromTag(state, data.copy());
                if (entity == null || !entity.getType().supports(state.getBlock())) {
                    throw new IOException("Invalid block entity type at cell " + i);
                }
            }
        }
        Source source = null;
        if (root.contains("Source")) {
            if (!root.contains("Source", 10)) throw new IOException("Invalid VXC source location");
            CompoundTag location = root.getCompound("Source");
            Identifier dimension = Identifier.tryParse(location.getString("Dimension"));
            if (dimension == null || !location.contains("Dimension", 8)
                    || location.getString("Dimension").isEmpty()) {
                throw new IOException("Invalid VXC source dimension");
            }
            source = new Source(vector(location, "Anchor"), dimension);
        }
        return new Circuit(size, anchor, palette, blocks, entities, source);
    }

    private static ListTag coordinates(BlockPos pos) {
        ListTag list = new ListTag();
        for (int value : xyz(pos)) {
            list.add(IntTag.of(value));
        }
        return list;
    }

    private boolean[] airStates() {
        boolean[] air = new boolean[palette.size()];
        for (int i = 0; i < air.length; i++) {
            air[i] = NbtHelper.toBlockState(palette.getCompound(i)).isAir();
        }
        return air;
    }

    boolean isAllAir() {
        boolean[] air = airStates();
        for (int block : blocks) {
            if (!air[block]) return false;
        }
        return true;
    }

    BlockPos firstOccupied(BlockView world, BlockPos origin, BitSet cells, BlockPos movingFrom) {
        for (int i = cells.nextSetBit(0); i >= 0; i = cells.nextSetBit(i + 1)) {
            BlockPos pos = origin.add(local(size, i));
            if (movingFrom != null && contains(pos.subtract(movingFrom))) continue;
            if (!world.getBlockState(pos).isAir()) return pos;
        }
        return null;
    }

    private boolean contains(BlockPos pos) {
        return pos.getX() >= 0 && pos.getX() < size.getX() && pos.getY() >= 0 && pos.getY() < size.getY()
                && pos.getZ() >= 0 && pos.getZ() < size.getZ();
    }

    BitSet placementCells(boolean skipAir) {
        boolean[] air = skipAir ? airStates() : null;
        BitSet cells = new BitSet(blocks.length);
        for (int i = 0; i < blocks.length; i++) {
            if (!skipAir || !air[blocks[i]]) cells.set(i);
        }
        return cells;
    }

    // A null destination builds only the source clearing for a disjoint move.
    Circuit movePlacement(BlockPos regionSize, BlockPos from, BlockPos to, BitSet moved, BitSet writes)
            throws IOException {
        int[] result = new int[volume(regionSize, 2 * MAX_VOLUME)];
        ListTag states = palette.copy();
        CompoundTag airState = NbtHelper.fromBlockState(Blocks.AIR.getDefaultState());
        int air = states.indexOf(airState);
        if (air < 0) {
            air = states.size();
            states.add(airState);
        }
        Map<Integer, CompoundTag> movedEntities = new LinkedHashMap<>();
        int width = regionSize.getX();
        int depth = regionSize.getZ();
        for (int i = moved.nextSetBit(0); i >= 0; i = moved.nextSetBit(i + 1)) {
            BlockPos pos = from.add(local(size, i));
            int index = (pos.getY() * depth + pos.getZ()) * width + pos.getX();
            result[index] = air;
            writes.set(index);
        }
        // Destination cells take precedence in the overlap, including air in an unmasked move.
        if (to != null) {
            for (int i = moved.nextSetBit(0); i >= 0; i = moved.nextSetBit(i + 1)) {
                BlockPos pos = to.add(local(size, i));
                int index = (pos.getY() * depth + pos.getZ()) * width + pos.getX();
                result[index] = blocks[i];
                writes.set(index);
                CompoundTag data = entities.get(i);
                if (data != null) movedEntities.put(index, data);
            }
        }
        return new Circuit(regionSize, BlockPos.ORIGIN, states, result, movedEntities, null);
    }

    BitSet changedCells(Circuit after) {
        BlockState[] beforeStates = blockStates();
        BlockState[] afterStates = after.blockStates();
        BitSet changed = new BitSet(blocks.length);
        for (int i = 0; i < blocks.length; i++) {
            if (state(i, beforeStates) != after.state(i, afterStates)
                    || !Objects.equals(entities.get(i), after.entities.get(i))) {
                changed.set(i);
            }
        }
        return changed;
    }

    Circuit replacing(BlockView world, Block from, Block to, BitSet writes) throws IOException {
        BlockState[] originalStates = blockStates();
        for (int i = 0; i < blocks.length; i++) {
            if (state(i, originalStates).isOf(from)) writes.set(i);
        }
        if (writes.isEmpty()) return this;

        BlockState target = to.getDefaultState();
        CompoundTag targetData = null;
        if (to instanceof BlockEntityProvider) {
            BlockEntity entity = ((BlockEntityProvider) to).createBlockEntity(world);
            if (entity == null || !entity.getType().supports(to)) {
                throw new IOException("Cannot create a block entity for " + to);
            }
            targetData = entityData(entity);
        }
        ListTag states = palette.copy();
        CompoundTag targetState = NbtHelper.fromBlockState(target);
        int targetIndex = states.indexOf(targetState);
        if (targetIndex < 0) {
            targetIndex = states.size();
            states.add(targetState);
        }
        int[] replaced = blocks.clone();
        Map<Integer, CompoundTag> replacedEntities = new LinkedHashMap<>(entities);
        for (int i = writes.nextSetBit(0); i >= 0; i = writes.nextSetBit(i + 1)) {
            replaced[i] = targetIndex;
            if (targetData == null) replacedEntities.remove(i);
            else replacedEntities.put(i, targetData);
        }
        return new Circuit(size, anchor, states, replaced, replacedEntities, source);
    }

    void clearBlockEntities(BlockView world, BlockPos origin, BitSet cells) {
        for (int index : entities.keySet()) {
            if (cells.get(index)) Clearable.clear(world.getBlockEntity(origin.add(local(size, index))));
        }
    }

    // Vanilla structure placement picks a new seed for lootable containers.
    void restoreLootTables(BlockView world, BlockPos origin, BitSet cells) {
        entities.forEach((index, tag) -> {
            if (!cells.get(index) || !tag.contains("LootTable", 8)) return;
            BlockEntity entity = world.getBlockEntity(origin.add(local(size, index)));
            if (entity instanceof LootableContainerBlockEntity) {
                ((LootableContainerBlockEntity) entity).setLootTable(
                        new Identifier(tag.getString("LootTable")), tag.getLong("LootTableSeed"));
                entity.markDirty();
            }
        });
    }

    public Structure toStructure(boolean skipAir) {
        return toStructure(placementCells(skipAir));
    }

    // Let vanilla order supports, redstone and block entities and apply neighbor updates.
    Structure toStructure(BitSet included) {
        CompoundTag template = new CompoundTag();
        template.put("size", coordinates(size));
        template.put("palette", palette);
        template.put("entities", new ListTag());
        ListTag cells = new ListTag();
        for (int i = included.nextSetBit(0); i >= 0; i = included.nextSetBit(i + 1)) {
            CompoundTag cell = new CompoundTag();
            cell.put("pos", coordinates(local(size, i)));
            cell.putInt("state", blocks[i]);
            if (entities.containsKey(i)) {
                cell.put("nbt", entities.get(i).copy());
            }
            cells.add(cell);
        }
        template.put("blocks", cells);
        Structure structure = new Structure();
        structure.fromTag(template);
        return structure;
    }
}
