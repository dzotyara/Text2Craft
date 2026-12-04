package io.github.dzotyara.llmcraft;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.text.Text;

import java.io.IOException;
import java.net.URI;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;

/** Client-thread state shared by the Studio screens and HUD. */
final class StudioSession {
    private enum SaveState { UNSAVED, SAVING, SAVED }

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
    private long draftVersion;
    private long started;
    private Thread generationThread;
    private ClientWorld world;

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
                selected = installedModels.isEmpty() || installedModels.contains(ModelProvider.LOCAL_MODEL)
                        ? ModelProvider.LOCAL_MODEL : installedModels.getFirst();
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
        return generationThread != null;
    }

    long elapsedSeconds() {
        return (System.nanoTime() - started) / 1_000_000_000;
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
        started = System.nanoTime();
        status = "Generating…";
        BuildPreview.revoke();
        Executor worker = task -> generationThread = Thread.startVirtualThread(task);
        var request = run(() -> provider.generate(input), worker);
        Thread owner = generationThread;
        request.whenComplete((blueprint, error) -> client.execute(() -> {
            if (owner != generationThread) return;
            if (requestedWorld != client.world) {
                changeWorld(client.world);
                return;
            }
            long seconds = elapsedSeconds();
            generationThread = null;
            if (error != null) {
                status = errorMessage(error, "Generation failed.");
                message(client, status + " Open Build to retry.");
                return;
            }
            useDraft(blueprint, "Ready · " + seconds + "s");
            if (client.currentScreen == null) BuildPreview.open(client, blueprint);
            else message(client, "Structure ready. Open Build to preview it.");
        }));
        return true;
    }

    boolean cancel() {
        if (!generating()) return false;
        generationThread.interrupt();
        generationThread = null;
        status = "Generation cancelled.";
        return true;
    }

    void changeWorld(ClientWorld next) {
        if (world == next) return;
        world = next;
        useDraft(null, "");
    }

    void useDraft(StructureBlueprint blueprint, String description) {
        cancel();
        draftVersion++;
        draft = blueprint;
        saveState = SaveState.UNSAVED;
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
        long version = draftVersion;
        StructureBlueprint blueprint = draft;
        saveState = SaveState.SAVING;
        status = "Saving…";
        run(() -> LlmCraft.STRUCTURES.save(blueprint)).whenComplete((id, error) -> client.execute(() -> {
            if (version != draftVersion) return;
            saveState = error == null ? SaveState.SAVED : SaveState.UNSAVED;
            status = error == null ? "Saved to the Structure Library" : "Could not save the structure.";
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
