package io.github.daylighth.ishdu.runtime;

import java.io.BufferedInputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.logging.Logger;
import net.minecraft.server.world.ServerWorld;

/** Opt-in local controller. The I/O thread never accesses Minecraft objects. */
final class LocalDriver implements Closeable {
    private static final Logger LOG = Logger.getLogger("ishdu");
    private final ServerSocket listener;
    private final String token = UUID.randomUUID().toString();
    private final Path file;
    private volatile Socket client;
    private volatile WorldClock owner;

    LocalDriver(Path directory, ServerWorld world) throws IOException {
        file = directory.resolve("ishdu.session");
        listener = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
        boolean created = false;
        try {
            Files.createFile(file, PosixFilePermissions.asFileAttribute(
                    PosixFilePermissions.fromString("rw-------")));
            created = true;
            String descriptor = listener.getLocalPort() + " " + token + "\n";
            Files.write(file, descriptor.getBytes(StandardCharsets.US_ASCII));
            Thread worker = new Thread(() -> serve(world), "Ishdu local driver");
            worker.setDaemon(true);
            worker.start();
        } catch (IOException | RuntimeException error) {
            listener.close();
            if (created) Files.deleteIfExists(file);
            throw error;
        }
    }

    WorldClock current() {
        return owner;
    }

    private void serve(ServerWorld world) {
        boolean managed = Boolean.getBoolean("ishdu.driverRun");
        while (!listener.isClosed()) {
            try (Socket socket = listener.accept()) {
                client = socket;
                if (listener.isClosed()) return;
                socket.setTcpNoDelay(true);
                InputStream in = new BufferedInputStream(socket.getInputStream());
                if (!("VX1 " + token).equals(line(socket, in, 3000, 64))) continue;
                WorldClock clock = new WorldClock(world);
                owner = clock;
                while (!listener.isClosed()) {
                    if (managed) {
                        // A managed driver can compute between requests. Its process owns the run.
                        socket.setSoTimeout(0);
                        in.mark(1);
                        if (in.read() == -1) break;
                        in.reset();
                    }
                    String command = line(socket, in, 15000, 16384);
                    CompletableFuture<String> pending = clock.submit(command);
                    String reply = managed && command.startsWith("SAVE ")
                            ? pending.get() : pending.get(15, TimeUnit.SECONDS);
                    socket.getOutputStream().write((reply + "\n").getBytes(StandardCharsets.US_ASCII));
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            } catch (IOException | ExecutionException | TimeoutException disconnected) {
                // EOF, bad input or timeout releases the clock on the next server cycle.
            } finally {
                owner = null;
                client = null;
            }
        }
    }

    private static String line(Socket socket, InputStream in, int timeoutMs, int limit) throws IOException {
        StringBuilder line = new StringBuilder();
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        while (line.length() < limit) {
            long ms = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
            if (ms <= 0) break;
            socket.setSoTimeout((int) ms);
            int c = in.read();
            if (c == '\n') return line.toString();
            if (c < 32 || c > 126) break;
            line.append((char) c);
        }
        throw new IOException("Incomplete driver command");
    }

    @Override
    public void close() {
        closeQuietly(listener);
        closeQuietly(client);
        owner = null;
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            LOG.warning("Cannot remove " + file);
        }
    }

    private static void closeQuietly(Closeable socket) {
        if (socket == null) return;
        try {
            socket.close();
        } catch (IOException e) {
            LOG.warning(e.toString());
        }
    }
}
