package io.github.daylighth.ishdu.mixin;

import io.github.daylighth.ishdu.runtime.DriverRuntime;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import net.minecraft.server.dedicated.MinecraftDedicatedServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(MinecraftDedicatedServer.class)
abstract class DedicatedDriverServerMixin {
    @Inject(method = "setupServer", at = @At("RETURN"))
    private void ishdu$startHeadlessDriver(CallbackInfoReturnable<Boolean> callback) throws IOException {
        if (!callback.getReturnValue() || !Boolean.getBoolean("ishdu.driverRun")) return;

        MinecraftDedicatedServer server = (MinecraftDedicatedServer) (Object) this;
        Path directory = server.getRunDirectory().toPath();
        DriverRuntime.of(server).start(directory, server.getOverworld());
        Files.createFile(directory.resolve("ishdu.ready"));
    }
}
