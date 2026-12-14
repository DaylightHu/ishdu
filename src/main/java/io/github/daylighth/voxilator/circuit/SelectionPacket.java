package io.github.daylighth.voxilator.circuit;

import io.netty.buffer.Unpooled;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.network.packet.s2c.play.CustomPayloadS2CPacket;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;

/** Both corners are sent together, including when pos2 is selected first. */
public final class SelectionPacket {
    public static final Identifier CHANNEL = new Identifier("voxilator", "selection");

    private SelectionPacket() {}

    static CustomPayloadS2CPacket create(Identifier dimension, BlockPos first, BlockPos second) {
        PacketByteBuf data = new PacketByteBuf(Unpooled.buffer());
        data.writeIdentifier(dimension);
        writeCorner(data, first);
        writeCorner(data, second);
        return new CustomPayloadS2CPacket(CHANNEL, data);
    }

    private static void writeCorner(PacketByteBuf data, BlockPos pos) {
        data.writeBoolean(pos != null);
        if (pos != null) data.writeBlockPos(pos);
    }

    public static BlockPos readCorner(PacketByteBuf data) {
        return data.readBoolean() ? data.readBlockPos() : null;
    }
}
