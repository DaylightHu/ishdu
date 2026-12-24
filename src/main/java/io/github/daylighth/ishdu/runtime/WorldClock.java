package io.github.daylighth.ishdu.runtime;

import io.github.daylighth.ishdu.circuit.CircuitInstances;
import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.server.world.ServerWorld;

/** One connection, one clock. Only the server thread changes stepping state. */
final class WorldClock {
    private static final class Request {
        final String command;
        final CompletableFuture<String> reply = new CompletableFuture<>();

        Request(String command) {
            this.command = command;
        }
    }

    private final AtomicReference<Request> inbox = new AtomicReference<>();
    private final ServerWorld world;
    private CircuitInstances instances;
    private boolean frozen;
    private Request stepping;
    private int left;
    private long target;

    WorldClock(ServerWorld world) {
        this.world = world;
    }

    // The driver thread waits for the answer before sending another command.
    CompletableFuture<String> submit(String command) {
        Request request = new Request(command);
        if (!inbox.compareAndSet(null, request)) throw new IllegalStateException("Clock busy");
        return request.reply;
    }

    // One decision for ALL dimensions, before the first world tick.
    boolean begin(long time, CircuitInstances manualBindings) {
        Request request = inbox.getAndSet(null);
        if (request == null) return !frozen || stepping != null;

        String cmd = request.command;
        if ("FREEZE".equals(cmd)) {
            frozen = true;
        } else if ("RESUME".equals(cmd)) {
            frozen = false;
        } else if (cmd.matches("STEP ([1-9][0-9]?|100)")) {
            if (!frozen) {
                request.reply.complete("ERR freeze-first");
                return true;
            }
            stepping = request;
            left = Integer.parseInt(cmd.substring(5));
            target = time + left;
            return true;
        } else if (cmd.startsWith("LEVER ") || cmd.startsWith("POWER ")
                || cmd.startsWith("LEVER_AT ") || cmd.startsWith("POWER_AT ")
                || cmd.startsWith("BUS ") || cmd.startsWith("LOAD ")
                || cmd.startsWith("WRITEBACK ") || cmd.startsWith("SAVE ")) {
            if (!frozen) {
                request.reply.complete("ERR freeze-first");
                return true;
            }
            try {
                if (instances == null) instances = manualBindings.forConnection();
                if (cmd.startsWith("WRITEBACK ") || cmd.startsWith("SAVE ")) {
                    if (cmd.startsWith("SAVE ")) instances.writebackSave(cmd.substring(5));
                    else instances.writebackVxc(cmd.substring(10));
                    request.reply.complete("OK " + time + " frozen");
                    return false;
                }
                String value;
                if (cmd.startsWith("LOAD ")) {
                    value = instances.loadVxc(world, cmd.substring(5));
                } else if (cmd.startsWith("BUS ")) {
                    value = instances.bus(cmd.substring(4));
                } else {
                    value = Integer.toString(instances.access(cmd));
                }
                request.reply.complete("OK " + time + " frozen " + value);
            } catch (IOException invalid) {
                String message = String.valueOf(invalid.getMessage()).replace('\n', ' ').replace('\r', ' ');
                request.reply.complete("ERR " + message);
            }
            return false;
        } else if (!"TIME".equals(cmd)) {
            request.reply.complete("ERR invalid-command");
            return !frozen;
        }
        request.reply.complete("OK " + time + (frozen ? " frozen" : " running"));
        return !frozen;
    }

    // Acknowledge only after all dimensions have completed the last step.
    void end(long time) {
        if (stepping != null && --left == 0) {
            Request done = stepping;
            stepping = null;
            done.reply.complete(time == target ? "OK " + time + " frozen" : "ERR world-time-changed");
        }
    }
}
