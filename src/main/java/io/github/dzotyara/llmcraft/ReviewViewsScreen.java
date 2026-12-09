package io.github.dzotyara.llmcraft;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;

/** Shows the same four projections as visual review, for the selected session version. */
final class ReviewViewsScreen extends Screen {
    private final Screen parent;
    private final StructureBlueprint version;
    private Identifier texture;
    private int sourceWidth;
    private int sourceHeight;

    ReviewViewsScreen(Screen parent, StructureBlueprint version) {
        super(Text.literal("Four Views"));
        this.parent = parent;
        this.version = version;
    }

    @Override
    protected void init() {
        if (texture == null) {
            var sheet = VoxelViews.sheet(version);
            sourceWidth = sheet.getWidth();
            sourceHeight = sheet.getHeight();
            texture = StudioThumbnail.upload(sheet);
        }
        addDrawableChild(
                ButtonWidget.builder(Text.literal("Back"), button -> close())
                        .dimensions(width / 2 - 50, height - 23, 100, 20)
                        .build());
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        super.render(context, mouseX, mouseY, delta);
        float zoom = Math.min((width - 16f) / sourceWidth, (height - 47f) / sourceHeight);
        int w = Math.max(1, (int) (sourceWidth * zoom));
        int h = Math.max(1, (int) (sourceHeight * zoom));
        context.drawTexture(
                texture,
                (width - w) / 2,
                18 + (height - 44 - h) / 2,
                w,
                h,
                0f,
                0f,
                sourceWidth,
                sourceHeight,
                sourceWidth,
                sourceHeight);
        context.drawCenteredTextWithShadow(textRenderer, getTitle(), width / 2, 5, 0xA8FFE0);
    }

    @Override
    public void removed() {
        if (texture != null) client.getTextureManager().destroyTexture(texture);
        texture = null;
        super.removed();
    }

    @Override
    public void close() {
        client.setScreen(parent);
    }
}
