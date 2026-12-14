package io.github.daylighth.voxilator.mixin;

import io.github.daylighth.voxilator.runtime.DriverRuntime;
import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import java.util.function.BooleanSupplier;
import net.minecraft.block.BlockState;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.WorldSavePath;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraft.world.chunk.WorldChunk;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerWorld.class)
abstract class ServerWorldMixin {
    @Unique
    private static final Logger VOXILATOR_LOGGER = LogManager.getLogger("Voxilator");

    @Unique
    private Map<String, BlockPos> voxilator$points;

    @Unique
    private final Map<String, BlockState> voxilator$previousStates = new HashMap<>();

    // Only gate the world simulation. Keep the server loop and command handling alive.
    @Inject(method = "tick", at = @At("HEAD"), cancellable = true)
    private void voxilator$gateTick(BooleanSupplier shouldKeepTicking, CallbackInfo ci) {
        ServerWorld world = (ServerWorld) (Object) this;
        if (!DriverRuntime.of(world.getServer()).allowTick()) ci.cancel();
    }

    @Inject(method = "tick", at = @At("TAIL"))
    private void voxilator$afterWorldTick(BooleanSupplier shouldKeepTicking, CallbackInfo ci) {
        ServerWorld world = (ServerWorld) (Object) this;
        if (!World.OVERWORLD.equals(world.getRegistryKey())) {
            return;
        }

        if (voxilator$points == null) {
            voxilator$points = voxilator$loadPoints(world.getServer().getSavePath(WorldSavePath.ROOT));
        }

        long tick = world.getTime();
        for (Map.Entry<String, BlockPos> point : voxilator$points.entrySet()) {
            String name = point.getKey();
            BlockPos pos = point.getValue();
            BlockState current = voxilator$readLoadedBlock(world, pos);
            if (current == null) {
                voxilator$previousStates.remove(name);
                continue;
            }

            BlockState previous = voxilator$previousStates.put(name, current);
            if (previous == null) {
                VOXILATOR_LOGGER.info("Voxilator probe baseline tick={} point={} pos={} state={}",
                        tick, name, pos, current);
            } else if (!current.equals(previous)) {
                VOXILATOR_LOGGER.info("Voxilator probe tick={} point={} pos={} from={} to={}",
                        tick, name, pos, previous, current);
            }
        }
    }

    @Unique
    private static Map<String, BlockPos> voxilator$loadPoints(Path saveDirectory) {
        Path config = saveDirectory.resolve("voxilator-probe.properties");
        Properties properties = new Properties();
        Map<String, BlockPos> points = new TreeMap<>();
        try (Reader reader = Files.newBufferedReader(config)) {
            properties.load(reader);
            for (String name : properties.stringPropertyNames()) {
                if (name.isEmpty()) {
                    throw new IllegalArgumentException("Each observation point needs a name");
                }
                points.put(name, voxilator$parsePosition(name, properties.getProperty(name)));
            }
        } catch (NoSuchFileException ignored) {
            return Collections.emptyMap();
        } catch (IOException | IllegalArgumentException e) {
            VOXILATOR_LOGGER.warn("Voxilator could not read probe config {}: {}", config, e.getMessage());
            return Collections.emptyMap();
        }

        if (!points.isEmpty()) {
            VOXILATOR_LOGGER.info("Voxilator probe points: {}", points);
        }
        return points;
    }

    @Unique
    private static BlockPos voxilator$parsePosition(String name, String value) {
        String error = "Expected " + name + "=x y z with integer coordinates";
        String[] parts = value.trim().split("\\s+");
        if (parts.length != 3) {
            throw new IllegalArgumentException(error);
        }
        try {
            return new BlockPos(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]),
                    Integer.parseInt(parts[2]));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(error, e);
        }
    }

    @Unique
    private static BlockState voxilator$readLoadedBlock(ServerWorld world, BlockPos pos) {
        WorldChunk chunk = world.getChunkManager().getWorldChunk(pos.getX() >> 4, pos.getZ() >> 4);
        return chunk == null ? null : chunk.getBlockState(pos);
    }
}
