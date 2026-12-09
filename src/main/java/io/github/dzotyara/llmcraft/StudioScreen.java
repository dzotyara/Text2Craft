package io.github.dzotyara.llmcraft;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.EditBoxWidget;
import net.minecraft.client.gui.widget.TextWidget;
import net.minecraft.text.Text;
import net.minecraft.util.Util;
import org.lwjgl.glfw.GLFW;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;

final class StudioScreen extends Screen {
    enum Panel { STUDIO, BUILD, SESSIONS, VERSIONS, MODEL, MODELS, LIBRARY, MATERIALS }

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
    private ButtonWidget versionsAction;
    private ButtonWidget exampleAction;
    private EditBoxWidget promptField;
    private int promptHeight;
    private int rowStep;
    private int panelBottom;
    private int displayedVersion;
    private long displayedHistory;
    private String geometry = "";
    private String lastInstruction = "";
    private final StudioThumbnail thumbnail = new StudioThumbnail();
    private int thumbnailWidth;
    private ButtonWidget rotateView;
    private ButtonWidget reviewViews;
    private int sidebarWidth;
    private int sidebarLeft;
    private final ArrayList<ButtonWidget> shortcuts = new ArrayList<>();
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
            case STUDIO -> "Studio Tools";
            case BUILD -> "Text2Craft Studio";
            case SESSIONS -> "Build Sessions";
            case VERSIONS -> "Version History";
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
        sidebarWidth = panel == Panel.BUILD && width >= 475 ? 148 : 0;
        int gutter = sidebarWidth == 0 ? 0 : 20;
        panelWidth = Math.min(panelWidth, width - 24 - sidebarWidth - gutter);
        thumbnailWidth = panel == Panel.BUILD && width >= 660
                ? Math.min(196, width - 48 - sidebarWidth - gutter - panelWidth) : 0;
        sidebarLeft = (width - panelWidth - sidebarWidth - gutter - (thumbnailWidth == 0 ? 0 : thumbnailWidth + 18)) / 2;
        left = sidebarLeft + sidebarWidth + gutter;
        promptHeight = Math.clamp(height - 196, 28, 62);
        rowStep = height >= 213 ? 22 : 18;
        panelBottom = panel == Panel.BUILD ? buildRow(5) + 27 : 209;
        top = panel == Panel.BUILD ? Math.max(5, (height - panelBottom) / 2) : Math.max(8, (height - 214) / 2);
        switch (panel) {
            case STUDIO -> studio();
            case BUILD -> build();
            case SESSIONS -> sessions();
            case VERSIONS -> versions();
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
        fullButton("Back to Editor", 73, () -> change(Panel.BUILD));
        fullButton("Structure Library", 98, () -> change(Panel.LIBRARY));
        fullButton("Ollama Setup", 123, this::openModelSetup);
        fullButton("Back to Arena", 162, this::close);
    }

    private int buildRow(int row) {
        return 48 + promptHeight + row * rowStep;
    }

    private void build() {
        promptField = new EditBoxWidget(textRenderer, left, top + 34, panelWidth, promptHeight,
                Text.literal("Describe a structure or a change…"), Text.literal("Structure request or edit"));
        promptField.setMaxLength(ModelProvider.MAX_PROMPT_LENGTH);
        promptField.setText(session.prompt);
        promptField.setChangeListener(value -> session.prompt = value);
        addDrawableChild(promptField);
        setInitialFocus(promptField);

        generateAction = splitButton("Generate", buildRow(0), false, this::submit);
        exampleAction = splitButton("Try Lantern Gate", buildRow(0), true, () -> {
            if (session.draft() == null) {
                var gate = StructureBlueprint.parse(StructureBlueprint.LANTERN_GATE);
                session.useDraft(gate, "Lantern Gate example");
                BuildPreview.open(client, gate);
            } else if (sidebarWidth > 0) {
                openModelSetup();
            } else {
                session.newProject();
                change(Panel.BUILD);
            }
        });
        previewAction = splitButton("Preview & Place", buildRow(1), false, () -> {
            if (session.draft() != null) BuildPreview.open(client, session.draft());
        });
        splitButton("Undo Placement", buildRow(1), true, () -> {
            BuildPreview.undo(client);
            close();
        });
        if (sidebarWidth == 0) splitButton("Sessions", buildRow(2), false, () -> change(Panel.SESSIONS));
        else splitButton("Structure Library", buildRow(2), false, () -> change(Panel.LIBRARY));
        versionsAction = splitButton("Versions", buildRow(2), true, () -> change(Panel.VERSIONS));
        saveAction = splitButton("Save to Library", buildRow(3), false, () -> session.save(client));
        splitButton("Studio Tools", buildRow(3), true, () -> change(Panel.STUDIO));
        fullButton("Back to Arena", buildRow(4), this::close);
        displayedHistory = -1;
        shortcuts.clear();
        if (sidebarWidth > 0) sidebar();
        if (thumbnailWidth > 0) {
            int x = left + panelWidth + 18;
            rotateView = button("Rotate View", x, top + panelBottom - rowStep * 2 - 8, thumbnailWidth, thumbnail::rotate);
            reviewViews = button("Four Views", x, top + panelBottom - rowStep - 8, thumbnailWidth, this::openViews);
        }
        displayedVersion = -1;
        refreshBuildActions();
    }

    private void submit() {
        if (session.cancel()) {
            refreshBuildActions();
        } else if (session.prompt.isBlank()) {
            session.status = "Enter a request in the field above.";
        } else if (!session.ready) {
            openModelSetup();
        } else if (session.generate(client)) {
            setFocused(promptField);
            refreshBuildActions();
        }
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (panel == Panel.BUILD && promptField.isFocused()
                && (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER)) {
            if ((modifiers & GLFW.GLFW_MOD_SHIFT) != 0) return promptField.keyPressed(keyCode, scanCode, modifiers);
            if (!session.generating()) submit();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public void removed() {
        thumbnail.close();
        if (panel == Panel.BUILD) session.rememberPrompt();
        super.removed();
    }

    private void refreshBuildActions() {
        boolean hasDraft = session.draft() != null;
        if (displayedVersion != session.history.current().selected()) {
            displayedVersion = session.history.current().selected();
            if (hasDraft) {
                var blocks = session.draft().blockIds();
                geometry = BuildSize.measured(blocks.keySet()) + " · " + blocks.size() + " blocks";
                var version = session.history.current().versions().get(displayedVersion - 1);
                lastInstruction = "v" + displayedVersion + " · " + version.instruction().replace('\n', ' ');
            }
            promptField.setText(session.prompt);
        }
        String action = hasDraft ? "Apply Edit" : "Generate";
        generateAction.setMessage(Text.literal(session.generating() ? "Cancel Generation" : action));
        String secondaryAction = hasDraft && sidebarWidth > 0 ? "Ollama Setup" : "New Session";
        exampleAction.setMessage(Text.literal(hasDraft ? secondaryAction : "Try Lantern Gate"));
        exampleAction.active = hasDraft || !session.generating();
        if (!shortcuts.isEmpty() && displayedHistory != session.history.revision()) {
            refreshShortcuts();
            displayedHistory = session.history.revision();
        }
        previewAction.active = hasDraft && !session.generating();
        versionsAction.active = hasDraft;
        if (rotateView != null) rotateView.active = hasDraft;
        if (reviewViews != null) reviewViews.active = hasDraft;
        saveAction.setMessage(Text.literal(session.saveLabel()));
        saveAction.active = session.canSave();
    }

    private void sidebar() {
        int count = Math.min(5, session.history.projects().size());
        for (int row = 0; row < count; row++) {
            int index = session.history.projects().size() - 1 - row;
            shortcuts.add(button("", sidebarLeft, top + 34 + row * rowStep, sidebarWidth, () -> {
                session.selectProject(index);
                change(Panel.BUILD);
            }));
        }
        button("New Session", sidebarLeft, top + buildRow(3), sidebarWidth, () -> {
            session.newProject();
            change(Panel.BUILD);
        });
        button("All Sessions", sidebarLeft, top + buildRow(4), sidebarWidth, () -> change(Panel.SESSIONS));
    }

    private void refreshShortcuts() {
        var projects = session.history.projects();
        for (int row = 0; row < shortcuts.size(); row++) {
            int index = projects.size() - 1 - row;
            String name = projectLabel(index, projects.get(index));
            shortcuts.get(row).setMessage(Text.literal(textRenderer.trimToWidth(name, sidebarWidth - 10)));
        }
    }

    private String projectLabel(int index, StudioHistory.Project project) {
        String name = project.versions().isEmpty() && !project.prompt().isBlank() ? project.prompt() : project.name();
        return (index == session.history.active() ? "✓ " : "") + "#" + (index + 1) + "  " + name.replace('\n', ' ');
    }

    private void sessions() {
        displayedHistory = session.history.revision();
        var projects = session.history.projects();
        int last = (projects.size() - 1) / 5;
        int page = Math.min(requestedPage, last);
        for (int row = 0; row < 5 && page * 5 + row < projects.size(); row++) {
            int index = projects.size() - 1 - page * 5 - row;
            var project = projects.get(index);
            String label = projectLabel(index, project);
            fullButton(textRenderer.trimToWidth(label, panelWidth - 12), 40 + row * 21, () -> {
                session.selectProject(index);
                change(Panel.BUILD);
            });
        }
        pageButtons(page, last);
        splitButton("New Session", 173, false, () -> {
            session.newProject();
            change(Panel.BUILD);
        });
        splitButton("Back to Editor", 173, true, () -> change(Panel.BUILD));
    }

    private void versions() {
        displayedHistory = session.history.revision();
        var project = session.history.current();
        int count = project.versions().size();
        int last = Math.max(0, (count - 1) / 5);
        int page = Math.min(requestedPage, last);
        for (int row = 0; row < 5 && page * 5 + row < count; row++) {
            int number = count - page * 5 - row;
            var version = project.versions().get(number - 1);
            String label = (number == project.selected() ? "✓ " : "") + "v" + number
                    + (version.parent() > 0 ? " (from v" + version.parent() + ")" : "") + "  " + version.instruction().replace('\n', ' ');
            fullButton(textRenderer.trimToWidth(label, panelWidth - 12), 40 + row * 21, () -> {
                session.selectVersion(number);
                change(Panel.BUILD);
            });
        }
        pageButtons(page, last);
        splitButton("Four Views", 173, false, this::openViews).active = session.draft() != null;
        splitButton("Back to Editor", 173, true, () -> change(Panel.BUILD));
    }

    private void openViews() {
        var version = session.draft();
        if (version != null) {
            var project = session.history.current();
            var selected = project.versions().get(project.selected() - 1);
            String review = selected.review();
            if (!selected.retainedEdit().isBlank())
                review += "\n\nLatest edit kept this version\n" + selected.retainedEdit();
            client.setScreen(new ReviewViewsScreen(this, version, review));
        }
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
        if ((panel == Panel.SESSIONS || panel == Panel.VERSIONS) && displayedHistory != session.history.revision()) {
            showPage(requestedPage);
        }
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
            case "qwen2.5-coder:7b" -> "4.7 GB";
            case "qwen3.5:9b-q4_K_M" -> "6.6 GB";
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
                    () -> {
                        if (StudioClient.inStudio(client)) session.openLibraryCopy(blueprint);
                        BuildPreview.open(client, blueprint);
                    });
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
                .dimensions(x, y, width, panel == Panel.BUILD ? rowStep - 2 : 20).build());
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        context.fill(left - 8, top - 5, left + panelWidth + 8, top + panelBottom, 0xEB182327);
        context.fill(left - 8, top - 5, left + panelWidth + 8, top - 4, 0xFFA8FFE0);
        if (sidebarWidth > 0) {
            context.fill(sidebarLeft - 8, top - 5, sidebarLeft + sidebarWidth + 8, top + panelBottom, 0xEB182327);
        }
        if(thumbnailWidth>0){
            int x=left + panelWidth + 18;
            context.fill(x-6,top-5,x+thumbnailWidth+6,top+panelBottom,0xEB182327);
        }
        super.render(context, mouseX, mouseY, delta);
        if(thumbnailWidth>0){
            int x=left+panelWidth+18;
            context.drawCenteredTextWithShadow(textRenderer,"Build Preview",x+thumbnailWidth/2,top+6,0xA8FFE0);
            int available=panelBottom-2*rowStep-44;
            int side=Math.min(available,thumbnailWidth);
            thumbnail.draw(context,session.draft(),x+(thumbnailWidth-side)/2,top+24+(available-side)/2,side);
        }
        int center = left + panelWidth / 2;
        if (sidebarWidth > 0) {
            context.drawCenteredTextWithShadow(textRenderer, "Recent Sessions", sidebarLeft + sidebarWidth / 2, top + 6, 0xA8FFE0);
        }
        context.drawCenteredTextWithShadow(textRenderer, getTitle(), center, top + 6, 0xA8FFE0);
        String subtitle = switch (panel) {
            case LIBRARY -> "Select a saved structure to place it";
            case MATERIALS -> "In your inventory / required";
            case MODELS -> "Installed models and available downloads";
            case BUILD -> session.draft() == null ? "Session " + (session.history.active() + 1) + " · " + session.modelLabel()
                    : geometry + " · v" + session.history.current().selected() + " · " + session.history.current().name();
            case SESSIONS -> "Choose a session to continue building";
            case VERSIONS -> "Choose a version to preview or edit";
            default -> session.modelLabel();
        };
        context.drawCenteredTextWithShadow(textRenderer, textRenderer.trimToWidth(subtitle, panelWidth),
                center, top + (panel == Panel.BUILD ? 20 : 24), 0xE0E0E0);
        if (panel == Panel.MODEL) {
            String selected = session.selected == null ? ModelProvider.LOCAL_MODEL : session.selected;
            String size = session.installedModels.contains(selected) ? "Installed" : modelSize(selected);
            String packageSize = session.endpoint == null ? session.runtimeDownloadSize() : "";
            String summary = selected + (size.isEmpty() ? "" : " · " + size)
                    + (packageSize.isEmpty() ? "" : " + " + packageSize + " Ollama");
            context.drawCenteredTextWithShadow(textRenderer, textRenderer.trimToWidth(summary, panelWidth),
                    center, top + 137, 0xA8FFE0);
        }
        if (panel == Panel.BUILD) {
            String hint = textRenderer.trimToWidth("Enter to send · Shift+Enter for a new line", panelWidth - 60);
            context.drawTextWithShadow(textRenderer, hint, left, top + 38 + promptHeight, 0xB6CFCA);
            if (session.draft() != null) {
                context.drawCenteredTextWithShadow(textRenderer, textRenderer.trimToWidth(lastInstruction, panelWidth),
                        center, top + buildRow(5) + 2, 0xE0E0E0);
            }
            String status = session.buildStatus();
            context.drawCenteredTextWithShadow(textRenderer, textRenderer.trimToWidth(status, panelWidth),
                    center, top + buildRow(5) + 15, 0xA8FFE0);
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
