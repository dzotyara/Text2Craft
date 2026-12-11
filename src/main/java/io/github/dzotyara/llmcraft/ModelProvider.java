package io.github.dzotyara.llmcraft;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

record ModelProvider(URI endpoint, String model, Integer seed, Consumer<String> recordReply) {
    ModelProvider(URI endpoint, String model, Integer seed) {
        this(endpoint, model, seed, null);
    }

    static final int DEFAULT_SEED = 42;
    static final String LOCAL_MODEL = "qwen3.5:9b-q4_K_M";
    static final URI DEFAULT_ENDPOINT = URI.create("http://127.0.0.1:11434");
    static final List<String> DOWNLOADABLE =
            List.of("qwen2.5-coder:1.5b", "qwen2.5-coder:3b", "qwen2.5-coder:7b", LOCAL_MODEL);
    static final int MAX_PROMPT_LENGTH = 2_000;
    private static final Gson GSON = new Gson();
    private static final HttpClient HTTP =
            HttpClient.newBuilder()
                    .proxy(HttpClient.Builder.NO_PROXY)
                    .followRedirects(HttpClient.Redirect.NEVER)
                    .connectTimeout(Duration.ofSeconds(4))
                    .build();

    ModelProvider(String model) {
        this(DEFAULT_ENDPOINT, model);
    }

    ModelProvider(URI endpoint, String model) {
        this(endpoint, model, DEFAULT_SEED);
    }

    static ModelProvider discover() throws IOException, InterruptedException {
        var models = localModels(DEFAULT_ENDPOINT);
        return new ModelProvider(preferred(models));
    }

    static String preferred(List<String> models) {
        return models.isEmpty() || models.contains(LOCAL_MODEL) ? LOCAL_MODEL : models.getFirst();
    }

    boolean installed() throws IOException, InterruptedException {
        return localModels(endpoint).contains(model);
    }

    static List<String> localModels(URI endpoint) throws IOException, InterruptedException {
        var request =
                HttpRequest.newBuilder(endpoint.resolve("/api/tags"))
                        .timeout(Duration.ofSeconds(5))
                        .GET()
                        .build();
        try {
            var models = new ArrayList<String>();
            var entries =
                    JsonParser.parseString(send(request))
                            .getAsJsonObject()
                            .getAsJsonArray("models");
            for (var entry : entries) {
                var details = entry.getAsJsonObject();
                String name = details.get("name").getAsString();
                String lower = name.toLowerCase(Locale.ROOT);
                if (!name.isBlank()
                        && !lower.endsWith(":cloud")
                        && !lower.endsWith("-cloud")
                        && !details.has("remote_host")
                        && !details.has("remote_model")) {
                    var capabilities = details.getAsJsonArray("capabilities");
                    if (capabilities == null
                            || capabilities.asList().stream()
                                    .anyMatch(
                                            capability ->
                                                    capability
                                                            .getAsString()
                                                            .equals("completion"))) {
                        models.add(name);
                    }
                }
            }
            return models.stream().distinct().sorted().toList();
        } catch (RuntimeException e) {
            throw new IOException("Ollama returned an invalid model list.", e);
        }
    }

    void pull(Consumer<String> progress) throws IOException, InterruptedException {
        if (!DOWNLOADABLE.contains(model))
            throw new IOException("Choose a model from the download catalog.");
        var request =
                post("/api/pull", Map.of("model", model, "stream", true))
                        .timeout(Duration.ofMinutes(45))
                        .build();
        var response = HTTP.send(request, HttpResponse.BodyHandlers.ofLines());
        try (var stream = response.body()) {
            requireSuccess(response.statusCode());
            var lines = stream.iterator();
            String previous = "";
            while (lines.hasNext()) {
                if (Thread.interrupted()) throw new InterruptedException();
                String line = lines.next();
                if (line.isBlank()) continue;
                var event = JsonParser.parseString(line).getAsJsonObject();
                if (event.has("error"))
                    throw new IOException("Ollama could not download this model.");
                String status = event.get("status").getAsString();
                if ("success".equals(status)) return;
                if (event.has("total")
                        && event.has("completed")
                        && event.get("total").getAsLong() > 0) {
                    int percent =
                            (int)
                                    (100.0
                                            * event.get("completed").getAsLong()
                                            / event.get("total").getAsLong());
                    status = "Downloading layer " + percent + "%";
                }
                if (!previous.equals(status)) {
                    progress.accept(status);
                    previous = status;
                }
            }
        } catch (UncheckedIOException e) {
            throw e.getCause();
        } catch (RuntimeException e) {
            throw new IOException("Ollama returned invalid download progress.", e);
        }
        throw new IOException("Model download ended early.");
    }

    private static final String REFERENCE_BRIEF = """
            Write one concise English visual description for rendering the user's object. Translate
            the request faithfully. Start with the unambiguous English object name. Describe its
            distinguishing visible silhouette, attachment points, orientation, negative spaces and
            colors. For an emphasized long or large feature, specify a plausible length relative to an
            immediately adjacent part so it reads in profile. For repeated thin features specify their
            orientation, distinct endpoints and wide regular spaces between a few clearly visible
            members; honor exact counts. Pick the most informative single broadside view. Keep it one
            object. No commentary, coordinates, labels, surroundings or invented embellishments.
            Maximum 85 words.
            """.replace('\n', ' ').strip();

    private static final String ENGLISH_NAME = """
            You are a multilingual dictionary. Return only the standard English common name for the
            object in the input, using the most common concrete meaning. Translate the meaning, never
            transliterate the spelling. Retain all modifiers. If the input is English, copy it. Use a
            single short English noun phrase, without definitions or punctuation.
            """.replace('\n', ' ').strip();

    static boolean shortObjectName(String input) {
        String name = input.strip();
        return name.length() <= 60 && name.split("(?U)\\s+").length <= 3;
    }

    private String referenceBrief(String input) throws InterruptedException {
        String subject = input;
        boolean shortName = shortObjectName(input);
        try {
            if (shortName) {
                String translated = complete(input, ENGLISH_NAME, null, 32, List.of(), false).strip();
                if (!translated.isBlank() && translated.length() <= 160) subject = translated;
            }
            String description = complete(subject, REFERENCE_BRIEF, null, 170, List.of(), false).strip();
            if (!description.isEmpty() && description.length() <= 1200)
                return shortName ? subject + ". " + description : description;
        } catch (IOException ignored) {
            // Keep the most specific usable input if a language-model step is unavailable.
        }
        return subject;
    }

    StructureBlueprint generate(String input) throws IOException, InterruptedException {
        return reviewed(input, null).result();
    }

    StructureBlueprint revise(StructureBlueprint previous, String instruction)
            throws IOException, InterruptedException {
        return reviewed(instruction, java.util.Objects.requireNonNull(previous)).result();
    }

    VisualReview.Result reviewed(String input, StructureBlueprint previous)
            throws IOException, InterruptedException {
        return reviewed(input, previous, unused -> {});
    }

    VisualReview.Result reviewed(String input, StructureBlueprint previous, Consumer<String> stage)
            throws IOException, InterruptedException {
        if (input == null || input.isBlank() || input.length() > MAX_PROMPT_LENGTH)
            throw new IOException("Enter a prompt of 1 to " + MAX_PROMPT_LENGTH + " characters.");
        var caps = capabilities();
        BuildSize.Hints hints;
        try {
            hints = BuildSize.hints(input);
        } catch (IllegalArgumentException invalid) {
            throw new IOException(invalid.getMessage(), invalid);
        }
        StructureBlueprint draft = null;
        boolean reconstructed = false;
        if (previous == null) {
            var generator = ReferenceGenerator.installed();
            if (generator != null) {
                stage.accept("Reconstructing a local 3D reference…");
                try {
                    draft = generator.generate(
                            input, referenceBrief(input), seed == null ? DEFAULT_SEED : seed, hints);
                    reconstructed = true;
                } catch (IOException | RuntimeException unavailable) {
                    stage.accept("Reference unavailable · sculpting from text…");
                }
            }
            if (draft == null && caps.contains("vision")) {
                stage.accept("Sculpting the silhouette…");
                try {
                    draft = sculpt(input, hints);
                } catch (IOException | RuntimeException invalid) {
                    /* Try the editable scene grammar below. */
                }
            }
        }
        if (draft == null) {
            try {
                draft = design(input, previous);
            } catch (IOException | RuntimeException invalid) {
                if (previous == null) throw invalid;
                // The targeted visual repair can still propose a valid patch against the parent.
                draft = previous;
            }
        }
        var audit = new VisualReview(this).inspect(input, previous, draft, stage, caps);
        if (previous != null) return audit;
        String origin =
                reconstructed
                        ? "Generated with local FLUX.2 and TripoSR."
                        : "Generated with local text geometry.";
        return new VisualReview.Result(
                audit.initial(),
                audit.result(),
                audit.status(),
                origin + "\n" + audit.critique(),
                audit.comparison());
    }

    java.util.Set<String> capabilities() throws InterruptedException {
        try {
            var request =
                    post("/api/show", Map.of("model", model))
                            .timeout(Duration.ofSeconds(15))
                            .build();
            var caps =
                    JsonParser.parseString(send(request))
                            .getAsJsonObject()
                            .getAsJsonArray("capabilities");
            var result = new java.util.HashSet<String>();
            if (caps != null) for (var cap : caps) result.add(cap.getAsString());
            return result;
        } catch (IOException | RuntimeException unavailable) {
            return java.util.Set.of();
        }
    }

    StructureBlueprint sculpt(String request, BuildSize.Hints hints)
            throws IOException, InterruptedException {
        String brief = complete(request, Sculpture.BRIEF, null, 400, List.of(), false);
        String task = "Player request: " + request + "\nSpatial design brief:\n" + brief;
        for (int attempt = 0; ; attempt++) {
            String reply =
                    complete(task, Sculpture.DESIGN, Sculpture.SCHEMA, 3200, List.of(), true);
            try {
                return Sculpture.build(JsonParser.parseString(reply).getAsJsonObject(), hints);
            } catch (RuntimeException invalid) {
                if (attempt > 0) throw invalid;
                task +=
                        "\nPrevious geometry failed validation: "
                                + invalid.getMessage()
                                + ". Produce a complete valid scene.";
            }
        }
    }

    private StructureBlueprint design(String input, StructureBlueprint previous)
            throws IOException, InterruptedException {
        if (input == null || input.isBlank() || input.length() > MAX_PROMPT_LENGTH)
            throw new IOException("Enter a prompt of 1 to " + MAX_PROMPT_LENGTH + " characters.");
        BuildSize.Hints hints;
        try {
            hints = BuildSize.hints(input);
        } catch (IllegalArgumentException e) {
            throw new IOException(e.getMessage(), e);
        }
        if (!installed()) throw new IOException("Select an installed local model.");
        var scene = previous == null ? null : BuildScene.from(previous);
        if (scene != null && !hints.any()) {
            var recolored = scene.explicitRecolor(input);
            if (recolored != null) {
                var result = recolored.blueprint();
                if (!result.blockIds().equals(previous.blockIds())) return result;
            }
        }
        var schema = scene == null ? null : BuildScene.editSchema(scene.parts.size());
        String instructions = scene == null ? BuildScene.DESIGN : BuildScene.EDIT;
        BuildSize size =
                hints.complete()
                        ? hints.resolve(new BuildSize(1, 1, 1))
                        : previous != null && hints.any()
                                ? hints.resolve(BuildSize.measured(previous.blockIds().keySet()))
                                : null;
        if (size != null)
            instructions +=
                    "\nRequired total block dimensions in width, height, depth order: " + size;
        String original =
                scene == null ? input : scene.indexedDescription() + "\nEdit requested: " + input;
        String prompt = original;
        StructureBlueprint fallback = null;
        int priorProblems = Integer.MAX_VALUE;
        for (int attempt = 0; ; attempt++) {
            String response = chat(prompt, instructions, schema, 2600);
            try {
                var value = JsonParser.parseString(response).getAsJsonObject();
                var candidate =
                        scene != null
                                ? scene.edit(value, size)
                                : fallback == null
                                        ? BuildScene.generate(value, hints, input)
                                        : BuildScene.attached(value, hints);
                var result = candidate.blueprint();
                if (scene == null && fallback != null) {
                    // Cross-check named part placement separately from numerical dimensions.
                    String names =
                            String.join(
                                    "; ",
                                    candidate.parts.stream().map(BuildScene.Part::label).toList());
                    try {
                        var directions =
                                JsonParser.parseString(
                                                chat(
                                                        original + "\nNamed parts:\n" + names,
                                                        BuildScene.ORIENT,
                                                        null,
                                                        900))
                                        .getAsJsonObject();
                        var oriented =
                                BuildScene.attached(
                                        value, hints, BuildScene.orientations(directions));
                        var orientedResult = oriented.blueprint();
                        var bounds = BuildSize.measured(orientedResult.blockIds().keySet());
                        hints.resolve(bounds).check(orientedResult.blockIds().keySet());
                        if (oriented.review(orientedResult).penalty()
                                <= candidate.review(result).penalty()) {
                            candidate = oriented;
                            result = orientedResult;
                        }
                    } catch (RuntimeException | IOException ignored) {
                        // The completed geometry remains usable if the optional orientation review
                        // fails.
                    }
                }
                BuildSize measured = BuildSize.measured(result.blockIds().keySet());
                if (hints.any()) hints.resolve(measured).check(result.blockIds().keySet());
                if (previous != null && previous.blockIds().equals(result.blockIds()))
                    throw new IllegalArgumentException(
                            "The edit did not change any occupied block or material.");
                if (scene == null) {
                    var review = candidate.review(result);
                    if (fallback != null && priorProblems <= review.penalty()) return fallback;
                    if (attempt == 0 && !review.warnings().isEmpty()) {
                        fallback = result;
                        priorProblems = review.penalty();
                        // Rebuild using face-to-face attachments when absolute placement hides or
                        // disconnects parts.
                        instructions = BuildScene.ATTACH;
                        prompt = original;
                        continue;
                    }
                }
                return result;
            } catch (RuntimeException invalid) {
                if (fallback != null) return fallback;
                if (attempt == 1) {
                    if (scene == null
                            && !String.valueOf(invalid.getMessage()).startsWith("Requested ")) {
                        // After two malformed free-form replies, constrain the model to valid block
                        // IDs,
                        // primitives and attachment positions while it designs a fresh scene.
                        var answer =
                                chat(
                                        original,
                                        BuildScene.ATTACH,
                                        BuildScene.attachmentSchema(),
                                        2200);
                        try {
                            var recovered =
                                    BuildScene.attached(
                                                    JsonParser.parseString(answer)
                                                            .getAsJsonObject(),
                                                    hints)
                                            .blueprint();
                            var bounds = BuildSize.measured(recovered.blockIds().keySet());
                            hints.resolve(bounds).check(recovered.blockIds().keySet());
                            return recovered;
                        } catch (RuntimeException malformed) {
                            invalid.addSuppressed(malformed);
                        }
                    }
                    throw new IOException(
                            "Could not build the scene: " + invalid.getMessage(), invalid);
                }
                prompt =
                        original
                                + "\nPrevious response: "
                                + response.substring(0, Math.min(3500, response.length()))
                                + "\nCorrect this problem: "
                                + invalid.getMessage();
            }
        }
    }

    private String chat(String input, String instructions, JsonObject schema, int tokens)
            throws IOException, InterruptedException {
        return visualChat(input, instructions, schema, tokens, List.of());
    }

    String visualChat(
            String input, String instructions, JsonObject schema, int tokens, List<String> images)
            throws IOException, InterruptedException {
        return complete(input, instructions, schema, tokens, images, true);
    }

    private String complete(
            String input,
            String instructions,
            JsonObject schema,
            int tokens,
            List<String> images,
            boolean structured)
            throws IOException, InterruptedException {
        var options =
                new java.util.HashMap<String, Object>(
                        Map.of(
                                "temperature",
                                0.2,
                                "repeat_penalty",
                                1.02,
                                "presence_penalty",
                                0,
                                "num_ctx",
                                8192,
                                "num_predict",
                                tokens));
        if (seed != null) options.put("seed", seed);
        var user = new java.util.HashMap<String, Object>(Map.of("role", "user", "content", input));
        if (!images.isEmpty()) user.put("images", images);
        var messages = List.of(Map.of("role", "system", "content", instructions), user);
        var payload =
                new java.util.HashMap<String, Object>(
                        Map.of(
                                "model",
                                model,
                                "messages",
                                messages,
                                "stream",
                                false,
                                "think",
                                false,
                                "options",
                                options));
        if (structured) payload.put("format", schema == null ? "json" : schema);
        var request = post("/api/chat", payload).timeout(Duration.ofMinutes(5)).build();
        String response = send(request);
        try {
            var json = JsonParser.parseString(response).getAsJsonObject();
            if (!json.get("done").getAsBoolean())
                throw new IOException("Ollama did not finish generating.");
            String content = json.getAsJsonObject("message").get("content").getAsString();
            if (recordReply != null) recordReply.accept(content);
            return content;
        } catch (RuntimeException e) {
            throw new IOException("Ollama returned an invalid generation response.", e);
        }
    }

    private HttpRequest.Builder post(String path, Map<String, ?> data) {
        return HttpRequest.newBuilder(endpoint.resolve(path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(GSON.toJson(data)));
    }

    private static String send(HttpRequest request) throws IOException, InterruptedException {
        var response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
        requireSuccess(response.statusCode());
        return response.body();
    }

    private static void requireSuccess(int status) throws IOException {
        if (status != 200) throw new IOException("Ollama returned HTTP " + status + ".");
    }
}
