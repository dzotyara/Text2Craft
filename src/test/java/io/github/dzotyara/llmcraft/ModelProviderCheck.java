package io.github.dzotyara.llmcraft;

import com.google.gson.Gson;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

final class ModelProviderCheck {
    static void run() throws Exception {
        if (!ModelProvider.shortObjectName("  Кресло-коляска  ")
                || !ModelProvider.shortObjectName("small blue bicycle")
                || ModelProvider.shortObjectName("gold frame with open spaces")
                || ModelProvider.shortObjectName("a".repeat(61))) {
            throw new AssertionError("Only short names should receive a separate translation.");
        }
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var instructions = new CopyOnWriteArrayList<String>();
        String stone =
                """
                {"name":"Block","frame":[1,1,1],"features":[["stone","box","stone","thin","thin","thin","middle","middle","middle"]]}
                """;
        String gate =
                """
                {"name":"Gate","frame":[5,5,1],"features":[
                ["rim","box","quartz_block","full","full","full","middle","middle","middle"],
                ["opening","cut","stone","3","2","1","middle","bottom","middle"]]}
                """;
        server.createContext(
                "/api/tags",
                exchange ->
                        reply(
                                exchange,
                                """
                                {"models":[{"name":"local"},{"name":"skip:cloud"},{"name":"embed","capabilities":["embedding"]}]}
                                """));
        server.createContext(
                "/api/chat",
                exchange -> {
                    var request =
                            JsonParser.parseString(
                                            new String(
                                                    exchange.getRequestBody().readAllBytes(),
                                                    StandardCharsets.UTF_8))
                                    .getAsJsonObject();
                    instructions.add(
                            request.getAsJsonArray("messages")
                                    .get(1)
                                    .getAsJsonObject()
                                    .get("content")
                                    .getAsString());
                    String blueprint =
                            instructions.size() == 2
                                    ? gate
                                    : instructions.size() == 6
                                            ? "{\"changes\":[{\"op\":\"recolor\",\"index\":0,\"material\":\"gold_block\"}]}"
                                            : stone;
                    if (instructions.size() == 7 || instructions.size() == 8) blueprint = "{}";
                    if (instructions.size() == 9) {
                        var format = request.getAsJsonObject("format");
                        if (format.getAsJsonObject("properties").has("parts")) {
                            blueprint =
                                    """
                                    {"name":"Column","parts":[{"label":"body","shape":"box","material":"stone","width":1,"height":3,"depth":1,"parent":0,"x":"center","y":"center","z":"center"}]}
                                    """;
                        }
                    }
                    reply(
                            exchange,
                            new Gson()
                                    .toJson(
                                            Map.of(
                                                    "message",
                                                    Map.of("content", blueprint),
                                                    "done",
                                                    true)));
                });
        server.start();
        try {
            URI endpoint = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
            var model = new ModelProvider(endpoint, "local");
            if (!ModelProvider.localModels(endpoint).equals(List.of("local"))) {
                throw new AssertionError("Only local completion models should be selectable.");
            }
            var generated = model.generate("5×5×1 an abstract quartz sculpture");
            if (generated.blockIds().size() != 19
                    || instructions.size() != 2
                    || !instructions.get(1).contains("Requested 5×5×1, got 1×1×1.")) {
                throw new AssertionError(
                        "Generation must retry with the measured size and accept the corrected"
                                + " gate.");
            }
            reject(model, "25x1x1 a wall", "from 1 to 24");
            if (instructions.size() != 2)
                throw new AssertionError("Impossible dimensions reached generation.");
            reject(model, "3х3х1 стена", "Requested 3×3×1, got 1×1×1.");
            if (instructions.size() != 4)
                throw new AssertionError("Generation must stop after one repair.");
            if (model.generate("a stone with a 2x2x1 marking").blockIds().size() != 1
                    || instructions.size() != 5)
                throw new AssertionError("Sizes inside prose are details.");
            var edited = model.revise(generated, "make the rim gold");
            if (!edited.blockIds().equals(generated.blockIds()))
                throw new AssertionError("An unverified edit must retain the saved version.");
            if (model.generate("a short stone column").blockIds().size() != 3
                    || instructions.size() != 9)
                throw new AssertionError(
                        "A malformed reply must recover using a constrained attachment scene.");
        } finally {
            server.stop(0);
        }
    }

    private static void reply(HttpExchange exchange, String json) throws IOException {
        try (exchange) {
            byte[] body = json.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
        }
    }

    private static void reject(ModelProvider model, String prompt, String reason)
            throws InterruptedException {
        try {
            model.generate(prompt);
        } catch (IOException expected) {
            if (expected.getMessage().contains(reason)) return;
            throw new AssertionError("Unexpected failure for " + prompt, expected);
        }
        throw new AssertionError("Accepted " + prompt);
    }
}
