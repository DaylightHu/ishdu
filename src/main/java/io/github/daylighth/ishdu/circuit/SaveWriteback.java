package io.github.daylighth.ishdu.circuit;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.SharedConstants;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtHelper;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.ShortTag;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.registry.Registry;
import net.minecraft.util.registry.RegistryKey;
import net.minecraft.util.collection.PackedIntegerArray;
import net.minecraft.world.Heightmap;
import net.minecraft.world.World;
import net.minecraft.world.chunk.ChunkSection;
import net.minecraft.world.chunk.ChunkStatus;
import net.minecraft.world.dimension.DimensionType;
import net.minecraft.world.level.storage.SessionLock;
import net.minecraft.world.storage.RegionFile;

/** Update existing chunks while holding Minecraft's save lock. No target world is ticked. */
final class SaveWriteback {
    private SaveWriteback() {}

    static void write(Path save, Identifier dimension, BlockPos anchor, Circuit snapshot) throws IOException {
        Path root = save.toRealPath();
        if (!Files.isRegularFile(root.resolve("level.dat"))) {
            throw new IOException("Expected a Minecraft save with level.dat");
        }

        BlockPos origin = CircuitEditor.placementOrigin(snapshot, anchor);
        BlockPos size = snapshot.size();
        if (origin.getY() < 0 || (long) origin.getY() + size.getY() > 256
                || origin.getX() < -30_000_000 || (long) origin.getX() + size.getX() > 30_000_000
                || origin.getZ() < -30_000_000 || (long) origin.getZ() + size.getZ() > 30_000_000) {
            throw new IOException("Writeback selection outside world bounds");
        }
        for (String part : dimension.getPath().split("/", -1)) {
            if (part.isEmpty() || part.equals(".") || part.equals("..")) {
                throw new IOException("Invalid dimension path");
            }
        }
        RegistryKey<World> key = RegistryKey.of(Registry.DIMENSION, dimension);
        Path regions = DimensionType.getSaveDirectory(key, root.toFile()).toPath().resolve("region").toRealPath();
        if (!regions.startsWith(root)) throw new IOException("Dimension is outside the target save");

        try (SessionLock lock = SessionLock.create(root)) {
            if (!lock.isValid()) throw new IOException("Cannot lock Minecraft save");
            updateRegions(regions, origin, snapshot);
        }
    }

    private static void updateRegions(Path directory, BlockPos origin, Circuit snapshot) throws IOException {
        BlockPos end = origin.add(snapshot.size()).add(-1, -1, -1);
        Map<String, List<ChunkPos>> regions = new LinkedHashMap<>();
        for (int x = origin.getX() >> 4; x <= end.getX() >> 4; x++) {
            for (int z = origin.getZ() >> 4; z <= end.getZ() >> 4; z++) {
                String name = "r." + (x >> 5) + "." + (z >> 5) + ".mca";
                regions.computeIfAbsent(name, ignored -> new ArrayList<>()).add(new ChunkPos(x, z));
            }
        }

        Path stage = Files.createTempDirectory(directory, ".ishdu-writeback-");
        List<String> changedFiles = new ArrayList<>();
        List<String> replaced = new ArrayList<>();
        boolean keepBackups = false;
        try {
            BlockState[] states = snapshot.blockStates();
            for (Map.Entry<String, List<ChunkPos>> entry : regions.entrySet()) {
                String name = entry.getKey();
                Path original = directory.resolve(name);
                if (!Files.isRegularFile(original, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IOException("Missing target region " + name);
                }
                Path modified = stage.resolve(name);
                Files.copy(original, modified, StandardCopyOption.COPY_ATTRIBUTES);
                try (RegionFile region = new RegionFile(modified.toFile(), stage.toFile(), true)) {
                    for (ChunkPos chunk : entry.getValue()) {
                        String external = "c." + chunk.x + "." + chunk.z + ".mcc";
                        Path externalOriginal = directory.resolve(external);
                        boolean hadExternal = Files.exists(externalOriginal, LinkOption.NOFOLLOW_LINKS);
                        if (hadExternal) {
                            if (!Files.isRegularFile(externalOriginal, LinkOption.NOFOLLOW_LINKS)) {
                                throw new IOException("Invalid external chunk " + external);
                            }
                            Files.copy(externalOriginal, stage.resolve(external), StandardCopyOption.COPY_ATTRIBUTES);
                        }
                        CompoundTag data;
                        try (DataInputStream input = region.getChunkInputStream(chunk)) {
                            if (input == null) throw new IOException("Missing target chunk " + chunk);
                            data = NbtIo.read(input);
                        }
                        updateChunk(data, chunk, origin, end, snapshot, states);
                        try (DataOutputStream output = region.getChunkOutputStream(chunk)) {
                            NbtIo.write(data, output);
                        }
                        if (hadExternal || Files.exists(stage.resolve(external))) changedFiles.add(external);
                    }
                }
                changedFiles.add(name);
            }
            // Preserve existing inodes before any of the live files change.
            for (String name : changedFiles) {
                Path original = directory.resolve(name);
                if (Files.exists(original)) Files.createLink(stage.resolve(name + ".original"), original);
            }
            for (String name : changedFiles) {
                replace(directory.resolve(name), stage.resolve(name));
                replaced.add(name);
            }
        } catch (IOException | RuntimeException failure) {
            IOException error = new IOException("Save writeback failed: " + failure.getMessage(), failure);
            for (String name : replaced) {
                try {
                    replace(directory.resolve(name), stage.resolve(name + ".original"));
                } catch (IOException rollback) {
                    keepBackups = true;
                    error.addSuppressed(rollback);
                }
            }
            if (keepBackups) {
                throw new IOException(error.getMessage() + "; original regions retained in " + stage, error);
            }
            throw error;
        } finally {
            if (!keepBackups) {
                try (DirectoryStream<Path> files = Files.newDirectoryStream(stage)) {
                    for (Path file : files) Files.deleteIfExists(file);
                    Files.deleteIfExists(stage);
                } catch (IOException cleanup) {
                    // The region files already record the outcome. Keep any leftovers for inspection.
                }
            }
        }
    }

    private static void replace(Path destination, Path staged) throws IOException {
        if (Files.exists(staged)) {
            Files.move(staged, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } else {
            Files.deleteIfExists(destination);
        }
    }

    private static void updateChunk(CompoundTag data, ChunkPos chunk, BlockPos origin, BlockPos end,
                                    Circuit snapshot, BlockState[] states) throws IOException {
        CompoundTag level = data.getCompound("Level");
        if (data.getInt("DataVersion") != SharedConstants.getGameVersion().getWorldVersion()
                || level.getInt("xPos") != chunk.x || level.getInt("zPos") != chunk.z
                || ChunkStatus.byId(level.getString("Status")) != ChunkStatus.FULL) {
            throw new IOException("Expected a fully generated Minecraft 1.16.2 chunk at " + chunk);
        }
        int baseX = chunk.x << 4;
        int baseZ = chunk.z << 4;
        int minX = Math.max(baseX, origin.getX()), maxX = Math.min(baseX + 15, end.getX());
        int minZ = Math.max(baseZ, origin.getZ()), maxZ = Math.min(baseZ + 15, end.getZ());
        ListTag records = level.getList("Sections", 10);
        ChunkSection[] sections = new ChunkSection[16];
        CompoundTag[] sectionTags = new CompoundTag[16];
        for (int i = 0; i < records.size(); i++) {
            CompoundTag record = records.getCompound(i);
            record.remove("BlockLight");
            record.remove("SkyLight");
            int y = record.getByte("Y");
            if (y >= 0 && y < sections.length) {
                sectionTags[y] = record;
                if (record.contains("Palette", 9)) {
                    ListTag palette = record.getList("Palette", 10);
                    for (int entry = 0; entry < palette.size(); entry++) {
                        CompoundTag encodedState = palette.getCompound(entry);
                        if (!NbtHelper.fromBlockState(NbtHelper.toBlockState(encodedState)).equals(encodedState)) {
                            throw new IOException("Unsupported block state in target chunk " + chunk);
                        }
                    }
                    ChunkSection section = new ChunkSection(y << 4);
                    section.getContainer().read(palette, record.getLongArray("BlockStates"));
                    sections[y] = section;
                }
            }
        }
        ListTag entities = level.getList("TileEntities", 10);
        entities.removeIf(tag -> {
            CompoundTag entity = (CompoundTag) tag;
            return inside(entity.getInt("x"), entity.getInt("y"), entity.getInt("z"), origin, end);
        });

        for (int y = origin.getY(); y <= end.getY(); y++) {
            int sectionY = y >> 4;
            if (sections[sectionY] == null) {
                sections[sectionY] = new ChunkSection(sectionY << 4);
                if (sectionTags[sectionY] == null) {
                    CompoundTag record = new CompoundTag();
                    record.putByte("Y", (byte) sectionY);
                    records.add(record);
                    sectionTags[sectionY] = record;
                }
            }
            for (int z = minZ; z <= maxZ; z++) {
                for (int x = minX; x <= maxX; x++) {
                    int cell = snapshot.index(x - origin.getX(), y - origin.getY(), z - origin.getZ());
                    sections[sectionY].setBlockState(x - baseX, y & 15, z - baseZ, snapshot.state(cell, states));
                    CompoundTag entity = snapshot.blockEntity(cell);
                    if (entity != null) {
                        entity.putInt("x", x);
                        entity.putInt("y", y);
                        entity.putInt("z", z);
                        entities.add(entity);
                    }
                }
            }
        }
        for (int y = origin.getY() >> 4; y <= end.getY() >> 4; y++) {
            sections[y].getContainer().write(sectionTags[y], "Palette", "BlockStates");
        }
        level.put("Sections", records);
        level.put("TileEntities", entities);
        level.remove("isLightOn");
        updateHeightmaps(level, sections, minX - baseX, maxX - baseX, minZ - baseZ, maxZ - baseZ);
        clearTicks(level, "TileTicks", "ToBeTicked", baseX, baseZ, origin, end);
        clearTicks(level, "LiquidTicks", "LiquidsToBeTicked", baseX, baseZ, origin, end);
    }

    private static void updateHeightmaps(CompoundTag level, ChunkSection[] sections,
                                         int minX, int maxX, int minZ, int maxZ) {
        CompoundTag maps = level.getCompound("Heightmaps");
        for (Heightmap.Type type : ChunkStatus.FULL.getHeightmapTypes()) {
            long[] previous = maps.getLongArray(type.getName());
            if (previous.length == 0) continue; // Vanilla computes missing heightmaps when loading.
            PackedIntegerArray heights = new PackedIntegerArray(9, 256, previous);
            for (int z = minZ; z <= maxZ; z++) {
                for (int x = minX; x <= maxX; x++) {
                    int y = 255;
                    while (y >= 0) {
                        ChunkSection section = sections[y >> 4];
                        BlockState state = section == null ? Blocks.AIR.getDefaultState()
                                : section.getBlockState(x, y & 15, z);
                        if (type.getBlockPredicate().test(state)) break;
                        y--;
                    }
                    heights.set(z * 16 + x, y + 1);
                }
            }
            maps.putLongArray(type.getName(), heights.getStorage());
        }
    }

    private static void clearTicks(CompoundTag level, String absolute, String packed, int baseX, int baseZ,
                                   BlockPos origin, BlockPos end) {
        level.getList(absolute, 10).removeIf(tag -> {
            CompoundTag tick = (CompoundTag) tag;
            return inside(tick.getInt("x"), tick.getInt("y"), tick.getInt("z"), origin, end);
        });
        ListTag sections = level.getList(packed, 9);
        for (int section = 0; section < sections.size(); section++) {
            int baseY = section << 4;
            sections.getList(section).removeIf(tag -> {
                int pos = ((ShortTag) tag).getShort();
                return inside(baseX + (pos & 15), baseY + ((pos >> 4) & 15),
                        baseZ + ((pos >> 8) & 15), origin, end);
            });
        }
    }

    private static boolean inside(int x, int y, int z, BlockPos first, BlockPos last) {
        return first.getX() <= x && x <= last.getX() && first.getY() <= y && y <= last.getY()
                && first.getZ() <= z && z <= last.getZ();
    }
}
