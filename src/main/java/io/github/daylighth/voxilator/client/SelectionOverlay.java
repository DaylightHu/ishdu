package io.github.daylighth.voxilator.client;

import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.render.WorldRenderer;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;

public final class SelectionOverlay {
    public interface Source {
        SelectionOverlay voxilator$getSelection(Identifier dimension);
    }

    private final Box first;
    private final Box second;
    private final Box bounds;

    public SelectionOverlay(BlockPos pos1, BlockPos pos2) {
        // Union of two unit cubes includes the entire far block, in either selection order.
        Box a = pos1 == null ? null : new Box(pos1);
        Box b = pos2 == null ? null : new Box(pos2);
        boolean same = a != null && a.equals(b);
        bounds = a != null && b != null ? a.union(b).expand(0.005) : null;
        first = a == null || same ? null : a.expand(0.012);
        second = b == null || same ? null : b.expand(0.012);
    }

    public void draw(MatrixStack matrices, VertexConsumer lines, double x, double y, double z) {
        // Offset in double precision before conversion to vertex floats, even far from spawn.
        if (bounds != null) {
            WorldRenderer.drawBox(matrices, lines, bounds.offset(-x, -y, -z), 0.75F, 0.60F, 1.0F, 1.0F);
        }
        if (first != null) {
            WorldRenderer.drawBox(matrices, lines, first.offset(-x, -y, -z), 0.10F, 0.92F, 1.0F, 1.0F);
        }
        if (second != null) {
            WorldRenderer.drawBox(matrices, lines, second.offset(-x, -y, -z), 1.0F, 0.72F, 0.13F, 1.0F);
        }
    }
}
