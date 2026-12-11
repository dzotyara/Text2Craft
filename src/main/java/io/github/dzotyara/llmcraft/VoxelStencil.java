package io.github.dzotyara.llmcraft;

import com.google.gson.JsonObject;

import net.minecraft.util.math.BlockPos;

import java.util.Base64;
import java.util.BitSet;
import java.util.Map;
import java.util.Set;

/** Compact, editable component for a surface or stroke, independent of its position in a scene. */
record VoxelStencil(int width, int height, int depth, BitSet cells) {
    VoxelStencil {
        if (width < 1
                || height < 1
                || depth < 1
                || width > 57
                || height > 57
                || depth > 57
                || cells.isEmpty()
                || cells.length() > width * height * depth)
            throw new IllegalArgumentException("Invalid component mask");
        cells = (BitSet) cells.clone();
    }

    static BuildScene.Part part(String label, String material, Set<BlockPos> voxels) {
        var xs = voxels.stream().mapToInt(BlockPos::getX).summaryStatistics();
        var ys = voxels.stream().mapToInt(BlockPos::getY).summaryStatistics();
        var zs = voxels.stream().mapToInt(BlockPos::getZ).summaryStatistics();
        int w = xs.getMax() - xs.getMin() + 1,
                h = ys.getMax() - ys.getMin() + 1,
                d = zs.getMax() - zs.getMin() + 1;
        var bits = new BitSet(w * h * d);
        for (var p : voxels)
            bits.set(
                    p.getX()
                            - xs.getMin()
                            + w * (p.getY() - ys.getMin() + h * (p.getZ() - zs.getMin())));
        return new BuildScene.Part(
                label,
                "stencil",
                material,
                new BuildScene.Range(xs.getMin(), xs.getMax()),
                new BuildScene.Range(ys.getMin(), ys.getMax()),
                new BuildScene.Range(zs.getMin(), zs.getMax()),
                new VoxelStencil(w, h, d, bits));
    }

    JsonObject json() {
        var v = new JsonObject();
        v.addProperty("w", width);
        v.addProperty("h", height);
        v.addProperty("d", depth);
        v.addProperty("bits", Base64.getEncoder().encodeToString(cells.toByteArray()));
        return v;
    }

    static VoxelStencil read(JsonObject v) {
        return new VoxelStencil(
                v.get("w").getAsInt(),
                v.get("h").getAsInt(),
                v.get("d").getAsInt(),
                BitSet.valueOf(Base64.getDecoder().decode(v.get("bits").getAsString())));
    }

    void draw(Map<BlockPos, String> blocks, BuildScene.Part part) {
        // Fit each occupied source cell into the resized part, keeping narrow strokes continuous.
        for (int i = cells.nextSetBit(0); i >= 0; i = cells.nextSetBit(i + 1)) {
            int x = i % width, y = (i / width) % height, z = i / (width * height);
            int x1 = boundary(x, width, part.x()), x2 = end(x, width, part.x());
            int y1 = boundary(y, height, part.y()), y2 = end(y, height, part.y());
            int z1 = boundary(z, depth, part.z()), z2 = end(z, depth, part.z());
            for (int a = x1; a <= x2; a++)
                for (int b = y1; b <= y2; b++)
                    for (int c = z1; c <= z2; c++)
                        blocks.put(new BlockPos(a, b, c), part.material());
        }
    }

    private static int boundary(int i, int length, BuildScene.Range range) {
        return range.lo() + i * (range.hi() - range.lo() + 1) / length;
    }

    private static int end(int i, int length, BuildScene.Range range) {
        return Math.max(boundary(i, length, range), boundary(i + 1, length, range) - 1);
    }
}
