package io.github.dzotyara.llmcraft;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.client.gui.widget.TextWidget;
import net.minecraft.text.Text;
import net.minecraft.util.Util;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;

final class StudioScreen extends Screen {
    enum Panel { STUDIO, BUILD, MODEL, MODELS, LIBRARY, MATERIALS }

    private final StudioSession session;
    private final Panel panel;
    private final int requestedPage;
    private final Screen returnScreen;
    private int top;
    private int left;
    private int panelWidth;
    private ButtonWidget generateAction;
    private ButtonWidget previewAction;
    private ButtonWidget saveAction;
    private ButtonWidget modelAction;
    private ButtonWidget chooseModel;

    StudioScreen(StudioSession session, Panel panel) {
        this(session, panel, 0, null);
    }

    static StudioScreen modelSetup(StudioSession session, Screen returnScreen) {
        return new StudioScreen(session, Panel.MODEL, 0, returnScreen);
    }

    private StudioScreen(StudioSession session, Panel panel, int page, Screen returnScreen) {
        super(Text.literal(switch (panel) {
            case STUDIO -> "Text2Craft Studio";
            case BUILD -> "Build";
            case MODEL -> "Ollama Setup";
            case MODELS -> "Choose a Model";
            case LIBRARY -> "Structure Library";
            case MATERIALS -> "Structure Materials";
        }));
        this.session = session;
        this.panel = panel;
        this.requestedPage = page;
        this.returnScreen = returnScreen;
    }

    @Override
    protected void init() {
        panelWidth = Math.min(width - 24, 348);
        left = (width - panelWidth) / 2;
        top = Math.max(8, (height - 214) / 2);
        switch (panel) {
            case STUDIO -> studio();
            case BUILD -> build();
            case MODEL -> model();
            case MODELS -> modelCatalog();
            case LIBRARY -> library();
            case MATERIALS -> materials();
        }
    }

    private void studio() {
        fullButton("Get Hammer", 48, () -> {
            if (StudioClient.onLocalServer(client, player -> {
                if (LlmCraft.isStudio(player.getServer())) StudioArena.giveHammer(player);
            })) close();
        });
        fullButton("Build", 73, () -> change(Panel.BUILD));
        fullButton("Structure Library", 98, () -> change(Panel.LIBRARY));
        fullButton("Ollama Setup", 123, this::openModelSetup);
        fullButton("Back to Arena", 162, this::close);
    }

    private void build() {
        TextFieldWidget field = new TextFieldWidget(textRenderer, left, top + 44, panelWidth, 20,
                Text.literal("Describe a structure"));
        field.setMaxLength(1000);
        field.setPlaceholder(Text.literal("e.g. 5x5x1 quartz gate with a lantern"));
        field.setText(session.prompt);
        field.setChangedListener(value -> session.prompt = value);
        addDrawableChild(field);
        setInitialFocus(field);

        generateAction = fullButton("Generate", 72, () -> {
            if (session.cancel()) {
                refreshBuildActions();
            } else if (!session.ready) {
                openModelSetup();
            } else if (session.generate(client)) {
                close();
            }
        });
        previewAction = splitButton("Preview Result", 105, false, () -> {
            if (session.draft() != null) BuildPreview.open(client, session.draft());
        });
        saveAction = splitButton("Save to Library", 105, true, () -> session.save(client));
        refreshBuildActions();
        splitButton("Undo Placement", 130, false, () -> {
            BuildPreview.undo(client);
            close();
        });
        splitButton("Ollama Setup", 130, true, this::openModelSetup);
        splitButton("Try Lantern Gate", 162, false, () -> {
            var gate = StructureBlueprint.parse(StructureBlueprint.LANTERN_GATE);
            session.useDraft(gate, "Example ready");
            BuildPreview.open(client, gate);
        });
        splitButton("Back to Studio", 162, true, () -> change(Panel.STUDIO));
    }

    private void refreshBuildActions() {
        generateAction.setMessage(Text.literal(session.generating() ? "Cancel Generation" : "Generate"));
        previewAction.active = session.draft() != null;
        saveAction.setMessage(Text.literal(session.saveLabel()));
        saveAction.active = session.canSave();
    }

    private void openModelSetup() {
        client.setScreen(modelSetup(session, this));
    }

    private void model() {
        chooseModel = fullButton("Choose Model", 46, () ->
                client.setScreen(new StudioScreen(session, Panel.MODELS, 0, this)));
        splitButton("Check Connection", 72, false, () -> session.discover(client));
        splitButton("Official Installer", 72, true, () ->
                Util.getOperatingSystem().open(URI.create("https://ollama.com/download")));
        modelAction = fullButton("Download Model", 104, () -> session.download(client));
        refreshModelActions();
        fullButton("Back", 162, () -> {
            if (returnScreen != null) close();
            else change(Panel.BUILD);
        });
    }

    private void modelCatalog() {
        var names = new LinkedHashSet<>(ModelProvider.DOWNLOADABLE);
        names.addAll(session.installedModels);
        var models = new ArrayList<>(names);
        int last = (models.size() - 1) / 5;
        int page = Math.min(requestedPage, last);
        for (int index = 0; index < 5 && page * 5 + index < models.size(); index++) {
            String name = models.get(page * 5 + index);
            String detail = session.installedModels.contains(name) ? "Installed" : modelSize(name);
            String label = name + " · " + detail;
            fullButton(textRenderer.trimToWidth(label, panelWidth - 12), 40 + index * 21, () -> {
                session.choose(name);
                close();
            }).active = !session.busy();
        }
        pageButtons(page, last);
        fullButton("Back", 173, this::close);
    }

    @Override
    public void tick() {
        if (panel == Panel.MODEL) refreshModelActions();
        if (panel == Panel.BUILD) refreshBuildActions();
    }

    private void refreshModelActions() {
        modelAction.setMessage(Text.literal(session.endpoint == null ? "Install Ollama & Model" : "Download Model"));
        modelAction.active = !session.busy() && !session.ready
                && (session.endpoint != null || session.canInstall());
        chooseModel.active = !session.busy();
    }

    private static String modelSize(String name) {
        return switch (name) {
            case "qwen2.5-coder:1.5b" -> "986 MB";
            case "qwen2.5-coder:3b" -> "1.9 GB";
            case ModelProvider.LOCAL_MODEL -> "4.7 GB";
            default -> "";
        };
    }

    private void library() {
        var blueprints = new ArrayList<>(LlmCraft.STRUCTURES.entries().values());
        Collections.reverse(blueprints);
        int pageSize = 5;
        int last = Math.max(0, (blueprints.size() - 1) / pageSize);
        int page = Math.min(requestedPage, last);
        if (blueprints.isEmpty()) {
            var empty = fullButton("Save a structure in the Studio to add it here", 54, () -> {});
            empty.active = false;
        }
        for (int i = 0; i < pageSize && page * pageSize + i < blueprints.size(); i++) {
            var blueprint = blueprints.get(page * pageSize + i);
            fullButton(textRenderer.trimToWidth(blueprint.name(), panelWidth - 12), 40 + i * 21,
                    () -> BuildPreview.open(client, blueprint));
        }
        pageButtons(page, last);
        splitButton("Undo Placement", 173, false, () -> {
            BuildPreview.undo(client);
            close();
        });
        splitButton("Back", 173, true, () -> {
            if (StudioClient.inStudio(client)) change(Panel.STUDIO);
            else close();
        });
    }

    private void materials() {
        var amounts = BuildPreview.materials(client);
        int last = Math.max(0, (amounts.size() - 1) / 8);
        int page = Math.min(requestedPage, last);
        for (int i = 0; i < 8 && page * 8 + i < amounts.size(); i++) {
            var text = Text.literal(textRenderer.trimToWidth(amounts.get(page * 8 + i), panelWidth - 6));
            addDrawableChild(new TextWidget(left, top + 44 + i * 12, panelWidth, 10, text, textRenderer).alignLeft());
        }
        pageButtons(page, last);
        fullButton("Back to Preview", 173, this::close);
    }

    private void pageButtons(int page, int last) {
        splitButton("Previous", 149, false, () -> showPage(page - 1)).active = page > 0;
        splitButton("Next", 149, true, () -> showPage(page + 1)).active = page < last;
    }

    private void showPage(int page) {
        client.setScreen(new StudioScreen(session, panel, page, returnScreen));
    }

    private void change(Panel next) {
        client.setScreen(new StudioScreen(session, next));
    }

    private ButtonWidget fullButton(String title, int y, Runnable action) {
        return button(title, left, top + y, panelWidth, action);
    }

    private ButtonWidget splitButton(String title, int y, boolean right, Runnable action) {
        int half = (panelWidth - 4) / 2;
        return button(title, left + (right ? half + 4 : 0), top + y, half, action);
    }

    private ButtonWidget button(String title, int x, int y, int width, Runnable action) {
        return addDrawableChild(ButtonWidget.builder(Text.literal(title), button -> action.run())
                .dimensions(x, y, width, 20).build());
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        context.fill(left - 8, top - 5, left + panelWidth + 8, top + 209, 0xEB182327);
        context.fill(left - 8, top - 5, left + panelWidth + 8, top - 4, 0xFFA8FFE0);
        super.render(context, mouseX, mouseY, delta);
        context.drawCenteredTextWithShadow(textRenderer, getTitle(), width / 2, top + 6, 0xA8FFE0);
        String subtitle = switch (panel) {
            case LIBRARY -> "Select a saved structure to place it";
            case MATERIALS -> "In your inventory / required";
            case MODELS -> "Installed models and available downloads";
            case BUILD -> session.draft() == null ? session.modelLabel() : session.draft().name();
            default -> session.modelLabel();
        };
        context.drawCenteredTextWithShadow(textRenderer, textRenderer.trimToWidth(subtitle, panelWidth),
                width / 2, top + 24, 0xE0E0E0);
        if (panel == Panel.MODEL) {
            String selected = session.selected == null ? ModelProvider.LOCAL_MODEL : session.selected;
            String size = session.installedModels.contains(selected) ? "Installed" : modelSize(selected);
            String packageSize = session.endpoint == null ? session.runtimeDownloadSize() : "";
            String summary = selected + (size.isEmpty() ? "" : " · " + size)
                    + (packageSize.isEmpty() ? "" : " + " + packageSize + " Ollama");
            context.drawCenteredTextWithShadow(textRenderer, textRenderer.trimToWidth(summary, panelWidth),
                    width / 2, top + 137, 0xA8FFE0);
        }
        if (panel == Panel.BUILD) {
            String status = session.generating() ? "Generating… " + session.elapsedSeconds() + "s" : session.status;
            context.drawCenteredTextWithShadow(textRenderer, textRenderer.trimToWidth(status, panelWidth),
                    width / 2, top + 192, 0xA8FFE0);
        }
    }

    @Override
    public boolean shouldPause() {
        return false;
    }

    @Override
    public void close() {
        if (returnScreen != null) client.setScreen(returnScreen);
        else super.close();
    }

}
