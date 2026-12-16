package io.github.daylighth.ishdu.mixin;

import io.github.daylighth.ishdu.circuit.SelectionPacket;
import io.github.daylighth.ishdu.client.SelectionOverlay;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.client.network.ClientPlayNetworkHandler;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.network.packet.s2c.play.CustomPayloadS2CPacket;
import net.minecraft.network.packet.s2c.play.PlayerRespawnS2CPacket;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPlayNetworkHandler.class)
abstract class SelectionNetworkMixin implements SelectionOverlay.Source {
    @Unique
    private final Map<Identifier, SelectionOverlay> ishdu$selections = new HashMap<>();

    @Override
    public SelectionOverlay ishdu$getSelection(Identifier dimension) {
        return ishdu$selections.get(dimension);
    }

    // Vanilla has already transferred packet handling to the client thread here.
    @Inject(method = "onCustomPayload", cancellable = true, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/network/packet/s2c/play/CustomPayloadS2CPacket;getChannel()Lnet/minecraft/util/Identifier;"))
    private void ishdu$receive(CustomPayloadS2CPacket packet, CallbackInfo ci) {
        if (!SelectionPacket.CHANNEL.equals(packet.getChannel())) return;
        ci.cancel();
        PacketByteBuf data = packet.getData();
        try {
            Identifier dimension = data.readIdentifier();
            BlockPos first = SelectionPacket.readCorner(data);
            BlockPos second = SelectionPacket.readCorner(data);
            ishdu$selections.put(dimension, new SelectionOverlay(first, second));
        } finally {
            data.release();
        }
    }

    @Inject(method = "onPlayerRespawn", at = @At("TAIL"))
    private void ishdu$respawn(PlayerRespawnS2CPacket packet, CallbackInfo ci) {
        if (!packet.shouldKeepPlayerAttributes()) ishdu$selections.clear();
    }
}
