package io.github.daylighth.voxilator.mixin;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayNetworkHandler;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.network.ClientPlayerInteractionManager;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.PlayerInteractBlockC2SPacket;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ClientPlayerInteractionManager.class)
abstract class ClientSelectionMixin {
    @Shadow @Final private MinecraftClient client;
    @Shadow @Final private ClientPlayNetworkHandler networkHandler;

    @Unique
    private boolean voxilator$selecting() {
        return client.player != null && client.player.isCreative()
                && client.player.getMainHandStack().getItem() == Items.WOODEN_AXE
                && networkHandler.getCommandDispatcher().getRoot().getChild("voxilator") != null;
    }

    // The creative attack packet has already been sent. Skip local block removal.
    @Inject(method = "breakBlock", at = @At("HEAD"), cancellable = true)
    private void voxilator$keepBlock(BlockPos pos, CallbackInfoReturnable<Boolean> cir) {
        if (voxilator$selecting()) cir.setReturnValue(false);
    }

    // Forward the normal click after the hotbar sync, before predicting a block or axe action.
    @Inject(method = "interactBlock", cancellable = true, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/network/ClientPlayerInteractionManager;syncSelectedSlot()V",
            shift = At.Shift.AFTER))
    private void voxilator$keepState(ClientPlayerEntity player, ClientWorld world, Hand hand,
                                     BlockHitResult hit, CallbackInfoReturnable<ActionResult> cir) {
        if (hand == Hand.MAIN_HAND && voxilator$selecting()) {
            networkHandler.sendPacket(new PlayerInteractBlockC2SPacket(hand, hit));
            cir.setReturnValue(ActionResult.SUCCESS);
        }
    }
}
