package io.github.daylighth.voxilator.mixin;

import io.github.daylighth.voxilator.runtime.DriverRuntime;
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
    private final DriverRuntime voxilator$driver = new DriverRuntime();

    @Override
    public DriverRuntime voxilator$runtime() {
        return voxilator$driver;
    }

    @Inject(method = "tickWorlds", at = @At("HEAD"))
    private void voxilator$begin(BooleanSupplier keepTicking, CallbackInfo ci) {
        voxilator$driver.begin(((MinecraftServer) (Object) this).getOverworld().getTime());
    }

    @Inject(method = "tickWorlds", at = @At("RETURN"))
    private void voxilator$end(BooleanSupplier keepTicking, CallbackInfo ci) {
        voxilator$driver.end(((MinecraftServer) (Object) this).getOverworld().getTime());
    }

    @Inject(method = "shutdown", at = @At("HEAD"))
    private void voxilator$stop(CallbackInfo ci) {
        voxilator$driver.stop();
    }
}
