package io.github.daylighth.voxilator.mixin;

import io.github.daylighth.voxilator.client.SelectionOverlay;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.debug.DebugRenderer;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.item.Items;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(DebugRenderer.class)
abstract class SelectionRendererMixin {
    // This pass runs every frame and shares vanilla's depth-tested line buffer.
    @Inject(method = "render", at = @At("TAIL"))
    private void voxilator$drawSelection(MatrixStack matrices, VertexConsumerProvider.Immediate consumers,
                                         double x, double y, double z, CallbackInfo ci) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.world == null || client.player == null || client.options.hudHidden
                || client.player.getMainHandStack().getItem() != Items.WOODEN_AXE) return;

        SelectionOverlay.Source source = (SelectionOverlay.Source) client.getNetworkHandler();
        if (source == null) return;
        SelectionOverlay selection = source.voxilator$getSelection(client.world.getRegistryKey().getValue());
        if (selection != null) {
            selection.draw(matrices, consumers.getBuffer(RenderLayer.getLines()), x, y, z);
        }
    }
}
