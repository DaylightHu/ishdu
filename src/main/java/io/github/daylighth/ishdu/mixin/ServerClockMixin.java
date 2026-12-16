package io.github.daylighth.ishdu.mixin;

import io.github.daylighth.ishdu.runtime.DriverRuntime;
import java.util.function.BooleanSupplier;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MinecraftServer.class)
abstract class ServerClockMixin implements DriverRuntime.Host {
    @Unique
    private final DriverRuntime ishdu$driver = new DriverRuntime();

    @Override
    public DriverRuntime ishdu$runtime() {
        return ishdu$driver;
    }

    @Inject(method = "tickWorlds", at = @At("HEAD"))
    private void ishdu$begin(BooleanSupplier keepTicking, CallbackInfo ci) {
        ishdu$driver.begin(((MinecraftServer) (Object) this).getOverworld().getTime());
    }

    @Inject(method = "tickWorlds", at = @At("RETURN"))
    private void ishdu$end(BooleanSupplier keepTicking, CallbackInfo ci) {
        ishdu$driver.end(((MinecraftServer) (Object) this).getOverworld().getTime());
    }

    @Inject(method = "shutdown", at = @At("HEAD"))
    private void ishdu$stop(CallbackInfo ci) {
        ishdu$driver.stop();
    }
}
