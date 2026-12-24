package io.github.daylighth.ishdu.circuit;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.Path;
import java.util.zip.GZIPInputStream;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.PositionTracker;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.WorldSavePath;

public final class CircuitFile {
    private CircuitFile() {}

    static Path directory(MinecraftServer server) {
        return server.getSavePath(WorldSavePath.ROOT).resolve("ishdu/circuits");
    }

    public static Path path(Path directory, String name) throws IOException {
        if (!name.matches("[a-zA-Z0-9_-]{1,64}")) {
            throw new IOException("Use 1-64 letters, digits, - or _ without the .vxc suffix");
        }
        return directory.resolve(name + ".vxc");
    }

    public static Circuit read(Path file) throws IOException {
        if (!Files.isRegularFile(file)) {
            throw new IOException("Missing circuit: " + file.getFileName());
        }
        try (InputStream stream = Files.newInputStream(file);
             DataInputStream input = new DataInputStream(new BufferedInputStream(new GZIPInputStream(stream)))) {
            CompoundTag root = NbtIo.read(input, new PositionTracker(64L * 1024 * 1024));
            // Consume the trailer so GZIP verifies its length and checksum.
            if (input.read() != -1) {
                throw new IOException("Unexpected data after VXC root");
            }
            return Circuit.decode(root);
        } catch (RuntimeException e) {
            throw new IOException("Invalid VXC file: " + file.getFileName(), e);
        }
    }

    public static void write(Path file, Circuit circuit, boolean overwrite) throws IOException {
        Path directory = file.toAbsolutePath().getParent();
        Files.createDirectories(directory);
        if (!overwrite && Files.exists(file)) {
            throw new IOException("Circuit already exists: " + file.getFileName());
        }
        Path temp = Files.createTempFile(directory, "vxc-", ".tmp");
        try {
            NbtIo.writeCompressed(circuit.encode(), temp.toFile());
            read(temp);
            if (overwrite) {
                Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } else {
                Files.move(temp, file);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
