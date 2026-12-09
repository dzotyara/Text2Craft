package io.github.dzotyara.llmcraft;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.texture.NativeImageBackedTexture;
import net.minecraft.util.Identifier;

import java.awt.image.BufferedImage;

/** One cached isometric texture per open editor, drawn from the version's actual voxels. */
final class StudioThumbnail implements AutoCloseable {
    private static final int SIZE = VoxelViews.TILE;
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
            var pixels = VoxelViews.isometric(version, quarterTurns);
            texture = upload(pixels);
            displayed = version;
        }
        context.drawTexture(texture, x, y, side, side, 0f, 0f, SIZE, SIZE, SIZE, SIZE);
    }

    static Identifier upload(BufferedImage pixels) {
        var image = new NativeImage(pixels.getWidth(), pixels.getHeight(), false);
        for (int j = 0; j < pixels.getHeight(); j++)
            for (int i = 0; i < pixels.getWidth(); i++) {
                int argb = pixels.getRGB(i, j);
                image.setColor(
                        i, j, (argb & 0xff00ff00) | ((argb & 0xff) << 16) | ((argb >> 16) & 0xff));
            }
        return MinecraftClient.getInstance()
                .getTextureManager()
                .registerDynamicTexture("text2craft_preview", new NativeImageBackedTexture(image));
    }

    @Override
    public void close() {
        if (texture != null)
            MinecraftClient.getInstance().getTextureManager().destroyTexture(texture);
        texture = null;
        displayed = null;
    }
}
