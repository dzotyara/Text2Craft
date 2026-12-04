package io.github.dzotyara.llmcraft;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.texture.NativeImageBackedTexture;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.EmptyBlockView;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;

/** One cached isometric texture per open editor, drawn from the version's actual voxels. */
final class StudioThumbnail implements AutoCloseable {
    private static final int SIZE = 256;
    private static final int[][][] FACES = {
        {{1, 0, 0}, {1, 0, 1}, {1, 1, 1}, {1, 1, 0}},
        {{0, 0, 0}, {0, 1, 0}, {1, 1, 0}, {1, 0, 0}},
        {{0, 1, 0}, {1, 1, 0}, {1, 1, 1}, {0, 1, 1}}
    };
    private Identifier texture;
    private StructureBlueprint displayed;
    private int quarterTurns;

    void rotate() {
        quarterTurns = (quarterTurns + 1) % 4;
        displayed = null;
    }

    void draw(DrawContext context, StructureBlueprint version, int x, int y, int side) {
        if (version == null) return;
        if (displayed != version) {
            close();
            var pixels = rasterize(version, quarterTurns);
            var image = new NativeImage(SIZE, SIZE, false);
            for (int j = 0; j < SIZE; j++)
                for (int i = 0; i < SIZE; i++) {
                    int argb = pixels.getRGB(i, j);
                    image.setColor(
                            i,
                            j,
                            (argb & 0xff00ff00) | ((argb & 0xff) << 16) | ((argb >> 16) & 0xff));
                }
            texture =
                    MinecraftClient.getInstance()
                            .getTextureManager()
                            .registerDynamicTexture(
                                    "text2craft_preview", new NativeImageBackedTexture(image));
            displayed = version;
        }
        context.drawTexture(texture, x, y, side, side, 0f, 0f, SIZE, SIZE, SIZE, SIZE);
    }

    private static BufferedImage rasterize(StructureBlueprint version, int turn) {
        var colors = new HashMap<BlockPos, Integer>();
        version.blocks()
                .forEach(
                        (original, state) -> {
                            BlockPos p = original;
                            for (int i = 0; i < turn; i++)
                                p = new BlockPos(-p.getZ(), p.getY(), p.getX());
                            int rgb =
                                    state.getMapColor(EmptyBlockView.INSTANCE, BlockPos.ORIGIN)
                                            .color;
                            colors.put(p, rgb == 0 ? 0xa9d2d7 : rgb);
                        });
        double xMin = Double.POSITIVE_INFINITY, xMax = -xMin, yMin = xMin, yMax = -yMin;
        for (var p : colors.keySet()) {
            double x = screenX(p.getX(), p.getZ()), y = screenY(p.getX(), p.getY(), p.getZ());
            xMin = Math.min(xMin, x);
            xMax = Math.max(xMax, x + 1.55);
            yMin = Math.min(yMin, y - 1.40);
            yMax = Math.max(yMax, y + .38);
        }
        double zoom = Math.min((SIZE - 16) / (xMax - xMin), (SIZE - 16) / (yMax - yMin));
        double left = (SIZE - (xMin + xMax) * zoom) / 2, top = (SIZE - (yMin + yMax) * zoom) / 2;
        var pixels = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_ARGB);
        var graphics = pixels.createGraphics();
        try {
            var cells = new ArrayList<>(colors.keySet());
            cells.sort(
                    Comparator.comparingDouble(
                            p -> p.getX() * .71 - p.getZ() * .84 + p.getY() * .70));
            for (var p : cells) {
                int rgb = colors.get(p);
                for (int face = 0; face < FACES.length; face++) {
                    BlockPos neighbor =
                            switch (face) {
                                case 0 -> p.east();
                                case 1 -> p.north();
                                default -> p.up();
                            };
                    if (colors.containsKey(neighbor)) continue;
                    int[] xs = new int[4], ys = new int[4];
                    for (int i = 0; i < 4; i++) {
                        int[] vertex = FACES[face][i];
                        int x = p.getX() + vertex[0],
                                y = p.getY() + vertex[1],
                                z = p.getZ() + vertex[2];
                        xs[i] = (int) Math.round(left + zoom * screenX(x, z));
                        ys[i] = (int) Math.round(top + zoom * screenY(x, y, z));
                    }
                    double light =
                            switch (face) {
                                case 0 -> .76;
                                case 1 -> .91;
                                default -> 1.08;
                            };
                    graphics.setColor(shade(rgb, light));
                    graphics.fillPolygon(xs, ys, 4);
                    graphics.setColor(shade(rgb, light * .93));
                    graphics.drawPolygon(xs, ys, 4);
                }
            }
        } finally {
            graphics.dispose();
        }
        return pixels;
    }

    private static double screenX(int x, int z) {
        return .84 * x + .71 * z;
    }

    private static double screenY(int x, int y, int z) {
        return .38 * x - .46 * z - .94 * y;
    }

    private static Color shade(int rgb, double light) {
        return new Color(
                Math.min(255, (int) (((rgb >> 16) & 255) * light)),
                Math.min(255, (int) (((rgb >> 8) & 255) * light)),
                Math.min(255, (int) ((rgb & 255) * light)));
    }

    @Override
    public void close() {
        if (texture != null)
            MinecraftClient.getInstance().getTextureManager().destroyTexture(texture);
        texture = null;
        displayed = null;
    }
}
