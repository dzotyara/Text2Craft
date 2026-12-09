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
    private final String review;
    private boolean reading;
    private int firstLine;
    private java.util.List<net.minecraft.text.OrderedText> lines = java.util.List.of();
    private ButtonWidget previous, next;
    private Identifier texture;
    private int sourceWidth;
    private int sourceHeight;

    ReviewViewsScreen(Screen parent, StructureBlueprint version, String review) {
        super(Text.literal("Four Views"));
        this.parent = parent;
        this.version = version;
        this.review = review;
    }

    @Override
    protected void init() {
        if (texture == null) {
            var sheet = VoxelViews.sheet(version);
            sourceWidth = sheet.getWidth();
            sourceHeight = sheet.getHeight();
            texture = StudioThumbnail.upload(sheet);
        }
        lines =
                textRenderer.wrapLines(
                        Text.literal(review), Math.max(60, Math.min(540, width - 24)));
        firstLine = Math.min(firstLine, Math.max(0, lines.size() - pageSize()));
        int center = width / 2;
        if (!review.isBlank()) {
            addDrawableChild(
                    ButtonWidget.builder(
                                    Text.literal(reading ? "Four Views" : "Detail Check"),
                                    b -> {
                                        reading = !reading;
                                        firstLine = 0;
                                        clearAndInit();
                                    })
                            .dimensions(center - 86, height - 23, 84, 20)
                            .build());
        }
        addDrawableChild(
                ButtonWidget.builder(Text.literal("Back"), b -> close())
                        .dimensions(
                                review.isBlank() ? center - 50 : center + 2,
                                height - 23,
                                review.isBlank() ? 100 : 84,
                                20)
                        .build());
        if (reading) {
            previous =
                    addDrawableChild(
                            ButtonWidget.builder(
                                            Text.literal("‹"),
                                            b -> {
                                                firstLine = Math.max(0, firstLine - pageSize());
                                                refreshPages();
                                            })
                                    .dimensions(center - 111, height - 23, 20, 20)
                                    .build());
            next =
                    addDrawableChild(
                            ButtonWidget.builder(
                                            Text.literal("›"),
                                            b -> {
                                                firstLine =
                                                        Math.min(
                                                                Math.max(
                                                                        0,
                                                                        lines.size() - pageSize()),
                                                                firstLine + pageSize());
                                                refreshPages();
                                            })
                                    .dimensions(center + 91, height - 23, 20, 20)
                                    .build());
            refreshPages();
        }
    }

    private int pageSize() {
        return Math.max(1, (height - 60) / 12);
    }

    private void refreshPages() {
        previous.active = firstLine > 0;
        next.active = firstLine + pageSize() < lines.size();
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        super.render(context, mouseX, mouseY, delta);
        if (reading) {
            int left = Math.max(8, (width - 548) / 2);
            context.fill(left - 4, 17, width - left + 4, height - 30, 0xF0192426);
            context.drawCenteredTextWithShadow(
                    textRenderer, "Detail Check", width / 2, 5, 0xA8FFE0);
            for (int i = 0; i < pageSize() && firstLine + i < lines.size(); i++)
                context.drawTextWithShadow(
                        textRenderer, lines.get(firstLine + i), left, 22 + 12 * i, 0xEDF3ED);
            return;
        }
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
