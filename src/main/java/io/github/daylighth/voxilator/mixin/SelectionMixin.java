package io.github.daylighth.voxilator.mixin;

import io.github.daylighth.voxilator.circuit.CircuitEditor;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.network.ServerPlayerInteractionManager;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ServerPlayerInteractionManager.class)
abstract class SelectionMixin {
    @Shadow public ServerPlayerEntity player;

    // Vanilla has checked reach and permissions and will acknowledge the cancelled break.
    @Inject(method = "tryBreakBlock", at = @At("HEAD"), cancellable = true)
    private void voxilator$firstCorner(BlockPos pos, CallbackInfoReturnable<Boolean> cir) {
        if (player.isCreativeLevelTwoOp() && player.getMainHandStack().getItem() == Items.WOODEN_AXE) {
            CircuitEditor.select(player, player.getServerWorld(), 1, pos);
            cir.setReturnValue(false);
        }
    }

    @Inject(method = "interactBlock", at = @At("HEAD"), cancellable = true)
    private void voxilator$secondCorner(ServerPlayerEntity user, World world, ItemStack stack,
                                        Hand hand, BlockHitResult hit, CallbackInfoReturnable<ActionResult> cir) {
        if (hand == Hand.MAIN_HAND && user.isCreativeLevelTwoOp() && stack.getItem() == Items.WOODEN_AXE) {
            CircuitEditor.select(user, user.getServerWorld(), 2, hit.getBlockPos());
            cir.setReturnValue(ActionResult.SUCCESS);
        }
    }
}
