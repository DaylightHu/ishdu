package io.github.daylighth.ishdu.mixin;

import io.github.daylighth.ishdu.circuit.CircuitCommands;
import net.minecraft.server.command.CommandManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(CommandManager.class)
abstract class CommandManagerMixin {
    @Inject(method = "<init>", at = @At("RETURN"))
    private void ishdu$registerCommands(CommandManager.RegistrationEnvironment environment, CallbackInfo ci) {
        CircuitCommands.register(((CommandManager) (Object) this).getDispatcher());
    }
}
