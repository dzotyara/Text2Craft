package io.github.dzotyara.llmcraft;

import net.minecraft.util.math.BlockPos;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import javax.imageio.ImageIO;

/** Renders only the occupied voxels, including cuts, without a world or a graphics context. */
final class VoxelViews {
    static final int TILE = 224;
    private static final Map<String, Integer> PALETTE = new ConcurrentHashMap<>();
    private static final int[][][] FACES = {
        {{1, 0, 0}, {1, 0, 1}, {1, 1, 1}, {1, 1, 0}},
        {{0, 0, 0}, {0, 1, 0}, {1, 1, 0}, {1, 0, 0}},
        {{0, 1, 0}, {1, 1, 0}, {1, 1, 1}, {0, 1, 1}}
    };

    private static int textureColor(String id) {
        for (String suffix : new String[] {"", "_side", "_top", "_block"}) {
            String path = "/assets/minecraft/textures/block/" + id + suffix + ".png";
            try (var in = VoxelViews.class.getResourceAsStream(path)) {
                if (in == null) continue;
                var img = ImageIO.read(in);
                if (img == null) continue;
                long r = 0, g = 0, b = 0, total = 0;
                for (int y = 0; y < Math.min(img.getHeight(), img.getWidth()); y++)
                    for (int x = 0; x < img.getWidth(); x++) {
                        int pixel = img.getRGB(x, y), alpha = pixel >>> 24;
                        r += alpha * ((pixel >> 16) & 255);
                        g += alpha * ((pixel >> 8) & 255);
                        b += alpha * (pixel & 255);
                        total += alpha;
                    }
                if (total > 0) return (int) ((r / total) << 16 | (g / total) << 8 | b / total);
            } catch (IOException ignored) {
            }
        }
        return 0x92908b;
    }

    static BufferedImage isometric(StructureBlueprint version, int turn) {
        return isometric(version.blockIds(), turn);
    }

    private static BufferedImage isometric(Map<BlockPos, String> blocks, int turn) {
        var colors = new HashMap<BlockPos, Integer>();
        blocks.forEach(
                (original, id) -> {
                    BlockPos p = original;
                    for (int i = 0; i < turn; i++) p = new BlockPos(-p.getZ(), p.getY(), p.getX());
                    colors.put(p, PALETTE.computeIfAbsent(id, VoxelViews::textureColor));
                });
        double xMin = Double.POSITIVE_INFINITY, xMax = -xMin, yMin = xMin, yMax = -yMin;
        for (var p : colors.keySet()) {
            double x = screenX(p.getX(), p.getZ()), y = screenY(p.getX(), p.getY(), p.getZ());
            xMin = Math.min(xMin, x);
            xMax = Math.max(xMax, x + 1.55);
            yMin = Math.min(yMin, y - 1.40);
            yMax = Math.max(yMax, y + .38);
        }
        double zoom = Math.min((TILE - 16) / (xMax - xMin), (TILE - 16) / (yMax - yMin));
        double left = (TILE - (xMin + xMax) * zoom) / 2, top = (TILE - (yMin + yMax) * zoom) / 2;
        var pixels = new BufferedImage(TILE, TILE, BufferedImage.TYPE_INT_ARGB);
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

    static BufferedImage sheet(StructureBlueprint build) {
        return sheet(build.blockIds());
    }

    static BufferedImage sheet(Map<BlockPos, String> build) {
        var sheet = new BufferedImage(2 * TILE, 2 * (TILE + 23), BufferedImage.TYPE_INT_RGB);
        var g = sheet.createGraphics();
        try {
            g.setColor(new Color(0xe9ecef));
            g.fillRect(0, 0, sheet.getWidth(), sheet.getHeight());
            String[] labels = {
                "Front (X / Y)", "Right (Z / Y)", "Top (X / Z)", "Rear three-quarter"
            };
            for (int i = 0; i < 4; i++) {
                int x = (i % 2) * TILE, y = (i / 2) * (TILE + 23);
                g.setColor(new Color(0x293d49));
                g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 16));
                g.drawString(labels[i], x + 8, y + 18);
                if (i == 3) g.drawImage(isometric(build, 2), x, y + 23, null);
                else projection(g, build, i, x, y + 23);
            }
        } finally {
            g.dispose();
        }
        return sheet;
    }

    private static void projection(
            Graphics2D g, Map<BlockPos, String> blocks, int view, int x, int y) {
        var xs = blocks.keySet().stream().mapToInt(BlockPos::getX).summaryStatistics();
        var ys = blocks.keySet().stream().mapToInt(BlockPos::getY).summaryStatistics();
        var zs = blocks.keySet().stream().mapToInt(BlockPos::getZ).summaryStatistics();
        int w = xs.getMax() - xs.getMin() + 1,
                h = ys.getMax() - ys.getMin() + 1,
                d = zs.getMax() - zs.getMin() + 1;
        int cols = view == 1 ? d : w, rows = view == 2 ? d : h;
        int cell = (TILE - 12) / Math.max(w, Math.max(h, d));
        int left = x + (TILE - cell * cols) / 2, top = y + (TILE - cell * rows) / 2;
        int[][] depths = new int[cols][rows];
        for (var col : depths) java.util.Arrays.fill(col, Integer.MIN_VALUE);
        blocks.forEach(
                (p, id) -> {
                    int a = view == 1 ? p.getZ() - zs.getMin() : p.getX() - xs.getMin();
                    int b = view == 2 ? zs.getMax() - p.getZ() : ys.getMax() - p.getY();
                    int depth = view == 0 ? -p.getZ() : view == 1 ? p.getX() : p.getY();
                    if (depth <= depths[a][b]) return;
                    depths[a][b] = depth;
                    int rgb = PALETTE.computeIfAbsent(id, VoxelViews::textureColor);
                    g.setColor(new Color(rgb));
                    g.fillRect(left + a * cell, top + b * cell, cell, cell);
                    g.setColor(shade(rgb, .89));
                    g.drawRect(left + a * cell, top + b * cell, cell - 1, cell - 1);
                });
    }

    static String encode(BufferedImage image) throws IOException {
        var out = new ByteArrayOutputStream();
        if (!ImageIO.write(image, "png", out)) throw new IOException("PNG encoder unavailable");
        return Base64.getEncoder().encodeToString(out.toByteArray());
    }
}
