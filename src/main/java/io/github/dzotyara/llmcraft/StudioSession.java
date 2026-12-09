package io.github.dzotyara.llmcraft;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.text.Text;

import java.io.IOException;
import java.net.URI;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicReference;

/** Client-thread state shared by the Studio screens and HUD. */
final class StudioSession {
    private enum SaveState { UNSAVED, SAVING, SAVED }

    final StudioHistory history = new StudioHistory(LlmCraft.DIRECTORY.resolve("studio-sessions.json"));
    private String storageError = "";
    private ModelProvider model;
    private final OllamaRuntime runtime = new OllamaRuntime(LlmCraft.DIRECTORY.resolve("ollama"));
    URI endpoint;
    List<String> installedModels = List.of();
    String selected;
    boolean ready;
    private boolean checking;
    private boolean downloading;
    private String modelStatus = "Checking for Ollama…";
    String status = "";
    String prompt = "";
    private StructureBlueprint draft;
    private SaveState saveState = SaveState.UNSAVED;
    private final Set<String> pendingLibrarySaves = new HashSet<>();

    private record Generation(Thread worker, long started, AtomicReference<String> phase) {}

    private final Map<Integer, Generation> generations = new HashMap<>();
    private ClientWorld world;

    StudioSession() {
        restoreDraft();
        persist();
    }

    String buildStatus() {
        if (!storageError.isEmpty()) return storageError;
        var request = generations.get(history.active());
        return request == null ? status : request.phase().get() + " " + elapsedSeconds() + "s";
    }

    void rememberPrompt() {
        history.setPrompt(prompt);
        persist();
    }

    private void persist() {
        try {
            history.flush();
            storageError = "";
        } catch (IOException e) {
            storageError = "Session history unavailable on disk. Save to Library for a copy.";
        }
    }

    private void restoreDraft() {
        draft = history.blueprint();
        prompt = history.current().prompt();
        refreshSaveState();
        status = "";
    }

    private void refreshSaveState() {
        saveState = SaveState.UNSAVED;
        if (draft == null) return;
        String json = draft.json();
        if (pendingLibrarySaves.contains(json)) saveState = SaveState.SAVING;
        else if (LlmCraft.STRUCTURES.entries().values().stream().anyMatch(entry -> entry.json().equals(json))) {
            saveState = SaveState.SAVED;
        }
    }

    void newProject() {
        history.setPrompt(prompt);
        history.newProject();
        restoreDraft();
        persist();
    }

    void openLibraryCopy(StructureBlueprint blueprint) {
        if (draft != null && draft.json().equals(blueprint.json())) {
            draft = blueprint;
            return;
        }
        if (draft != null || !prompt.isBlank()) newProject();
        useDraft(blueprint, "From Structure Library");
        saveState = SaveState.SAVED;
    }

    void selectProject(int index) {
        history.setPrompt(prompt);
        history.selectProject(index);
        restoreDraft();
        persist();
    }

    void selectVersion(int number) {
        history.setPrompt(prompt);
        history.selectVersion(number);
        restoreDraft();
        persist();
    }

    String modelLabel() {
        if (checking || downloading) return modelStatus;
        return ready ? "Ollama · " + model.model() : modelStatus;
    }

    void discover(MinecraftClient client) {
        connect(client, false);
    }

    private void connect(MinecraftClient client, boolean install) {
        if (checking || downloading) return;
        checking = true;
        modelStatus = "Checking for Ollama…";
        if (install && selected == null) selected = ModelProvider.LOCAL_MODEL;
        run(() -> runtime.connect(install, message -> client.execute(() -> modelStatus = message)))
                .whenComplete((connection, error) -> client.execute(() -> {
            checking = false;
            if (error != null) {
                endpoint = null;
                installedModels = List.of();
                model = null;
                ready = false;
                modelStatus = errorMessage(error, "Ollama setup failed.");
                return;
            }
            endpoint = connection.endpoint();
            installedModels = connection.models();
            if (selected == null || (!installedModels.contains(selected) && !ModelProvider.DOWNLOADABLE.contains(selected))) {
                selected = ModelProvider.preferred(installedModels);
            }
            choose(selected);
            if (install && !ready) download(client);
        }));
    }

    void choose(String name) {
        selected = name;
        ready = endpoint != null && installedModels.contains(name);
        model = ready ? new ModelProvider(endpoint, name) : null;
        if (endpoint != null) modelStatus = ready ? "Model ready" : "Download the selected model";
    }

    void download(MinecraftClient client) {
        if (checking || downloading) return;
        if (endpoint == null) {
            connect(client, true);
            return;
        }
        if (ready || !ModelProvider.DOWNLOADABLE.contains(selected)) return;
        downloading = true;
        var requested = new ModelProvider(endpoint, selected);
        modelStatus = "Starting download…";
        run(() -> {
            requested.pull(message -> client.execute(() -> modelStatus = message));
            return requested;
        }).whenComplete((downloaded, error) -> client.execute(() -> {
            downloading = false;
            if (error == null) {
                var models = new LinkedHashSet<>(installedModels);
                models.add(downloaded.model());
                installedModels = List.copyOf(models);
                choose(downloaded.model());
                modelStatus = "Model installed";
            } else {
                modelStatus = errorMessage(error, "Could not download model.");
            }
        }));
    }

    boolean busy() {
        return checking || downloading;
    }

    boolean canInstall() {
        return runtime.canInstall();
    }

    String runtimeDownloadSize() {
        return runtime.downloadSize();
    }

    boolean generating() {
        return generations.containsKey(history.active());
    }

    long elapsedSeconds() {
        var request = generations.get(history.active());
        return request == null ? 0 : (System.nanoTime() - request.started()) / 1_000_000_000;
    }

    boolean generate(MinecraftClient client) {
        if (!StudioClient.inStudio(client) || !StudioClient.canBuild(client)) return false;
        changeWorld(client.world);
        if (!ready || generating()) return false;
        if (prompt.isBlank()) {
            status = "Describe the structure you want to build.";
            return false;
        }

        ClientWorld requestedWorld = world;
        ModelProvider provider = model;
        String input = prompt.strip();
        int project = history.active();
        int parent = history.current().selected();
        rememberPrompt();
        status = "Generating…";
        BuildPreview.revoke();
        var phase = new AtomicReference<>("Generating…");
        Executor worker = task -> generations.put(project,
                new Generation(Thread.startVirtualThread(task), System.nanoTime(), phase));
        StructureBlueprint previous = draft;
        var request = run(() -> provider.reviewed(input, previous, phase::set), worker);
        Generation owner = generations.get(project);
        request.whenComplete((result, error) -> client.execute(() -> {
            if (!generations.remove(project, owner)) return;
            if (requestedWorld != client.world) {
                changeWorld(client.world);
                return;
            }
            boolean visible = history.active() == project;
            if (error != null) {
                String details = errorMessage(error, "Generation failed.");
                if (visible) status = details;
                message(client, "Session " + (project + 1) + " · " + details);
                return;
            }
            var blueprint = result.result();
            if (previous != null
                                            && previous.blockIds().equals(blueprint.blockIds())) {
                                        history.noteRetainedEdit(
                                                project,
                                                parent,
                                                input
                                                        + "\n"
                                                        + result.critique()
                                                        + "\n"
                                                        + result.comparison());
                                        persist();
                                        if (visible)
                                            status =
                                                    result.status().display
                                                            + " · previous version retained";
                                        message(
                                                client,
                                                "Session "
                                                        + (project + 1)
                                                        + " · previous version retained.");
                                        return;
                                    }
                                    if (visible) history.setPrompt(prompt);
                                    String audit = result.critique();
                                    if (!result.comparison().isBlank())
                                        audit +=
                                                "\n\n"
                                                        + result.status().display
                                                        + "\n"
                                                        + result.comparison();
            var updated = history.appendTo(project, parent, input, blueprint, audit);
            persist();
            long seconds = (System.nanoTime() - owner.started()) / 1_000_000_000;
            if (visible && updated.selected() == updated.versions().size()) {
                draft = blueprint;
                prompt = updated.prompt();
                refreshSaveState();
                status = result.status().display + " · " + seconds + "s";
            }
            if (!visible || !(client.currentScreen instanceof StudioScreen)) {
                message(client, "Session " + (project + 1) + " · v" + updated.versions().size() + " ready.");
            }
        }));
        return true;
    }

    boolean cancel() {
        var request = generations.remove(history.active());
        if (request == null) return false;
        request.worker().interrupt();
        status = "Generation cancelled.";
        return true;
    }

    void changeWorld(ClientWorld next) {
        if (world == next) return;
        world = next;
        generations.values().forEach(request -> request.worker().interrupt());
        generations.clear();
        status = "";
    }

    void useDraft(StructureBlueprint blueprint, String description) {
        cancel();
        history.append(description, blueprint);
        prompt = "";
        persist();
        draft = blueprint;
        refreshSaveState();
        status = description;
    }

    StructureBlueprint draft() {
        return draft;
    }

    boolean canSave() {
        return draft != null && saveState == SaveState.UNSAVED;
    }

    String saveLabel() {
        return switch (saveState) {
            case UNSAVED -> "Save to Library";
            case SAVING -> "Saving…";
            case SAVED -> "Saved";
        };
    }

    void save(MinecraftClient client) {
        if (!canSave()) return;
        StructureBlueprint blueprint = draft;
        String json = blueprint.json();
        if (!pendingLibrarySaves.add(json)) return;
        saveState = SaveState.SAVING;
        status = "Saving…";
        run(() -> LlmCraft.STRUCTURES.save(blueprint)).whenComplete((id, error) -> client.execute(() -> {
            pendingLibrarySaves.remove(json);
            if (draft == null || !json.equals(draft.json())) return;
            saveState = error == null ? SaveState.SAVED : SaveState.UNSAVED;
            if ("Saving…".equals(status)) {
                status = error == null ? "Saved to the Structure Library" : "Could not save the structure.";
            }
        }));
    }

    private static <T> CompletableFuture<T> run(Job<T> job) {
        return run(job, Thread::startVirtualThread);
    }

    private static <T> CompletableFuture<T> run(Job<T> job, Executor executor) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return job.run();
            } catch (IOException | InterruptedException e) {
                if (e instanceof InterruptedException) Thread.currentThread().interrupt();
                throw new CompletionException(e);
            }
        }, executor);
    }

    private static String errorMessage(Throwable error, String fallback) {
        Throwable cause = error instanceof CompletionException ? error.getCause() : error;
        if (cause instanceof java.net.ConnectException) return "Could not connect to Ollama.";
        if (cause instanceof java.net.http.HttpTimeoutException) return "Ollama timed out.";
        return cause instanceof IOException && cause.getMessage() != null ? cause.getMessage() : fallback;
    }

    private static void message(MinecraftClient minecraft, String content) {
        if (minecraft.player != null) minecraft.player.sendMessage(Text.literal(content), true);
    }

    private interface Job<T> {
        T run() throws IOException, InterruptedException;
    }
}
