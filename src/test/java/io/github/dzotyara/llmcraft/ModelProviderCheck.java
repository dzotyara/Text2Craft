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
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var instructions = new CopyOnWriteArrayList<String>();
        String stone = """
                {"version":1,"name":"Stone","operations":[
                  {"op":"fill","from":[0,0,0],"to":[0,0,0],"block":"stone"}]}
                """;
        server.createContext("/api/tags", exchange -> reply(exchange, """
                {"models":[{"name":"local"},{"name":"skip:cloud"},{"name":"embed","capabilities":["embedding"]}]}
                """));
        server.createContext("/api/generate", exchange -> {
            var request = JsonParser.parseString(new String(exchange.getRequestBody().readAllBytes(),
                    StandardCharsets.UTF_8)).getAsJsonObject();
            instructions.add(request.get("system").getAsString());
            String blueprint = instructions.size() == 2 ? StructureBlueprint.LANTERN_GATE : stone;
            reply(exchange, new Gson().toJson(Map.of("response", blueprint, "done", true)));
        });
        server.start();
        try {
            URI endpoint = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
            var model = new ModelProvider(endpoint, "local");
            if (!ModelProvider.localModels(endpoint).equals(List.of("local"))) {
                throw new AssertionError("Only local completion models should be selectable.");
            }
            var gate = model.generate("5×5×1 an abstract quartz sculpture");
            if (gate.blockIds().size() != 19 || instructions.size() != 2
                    || !instructions.get(1).contains("Requested 5×5×1, got 1×1×1.")) {
                throw new AssertionError("Generation must retry with the measured size and accept the corrected gate.");
            }
            reject(model, "25x1x1 a wall", "from 1 to 24");
            if (instructions.size() != 2) throw new AssertionError("Impossible dimensions reached generation.");
            reject(model, "3х3х1 стена", "Requested 3×3×1, got 1×1×1.");
            if (instructions.size() != 4) throw new AssertionError("Generation must stop after one repair.");
            if (model.generate("a stone with a 2x2x1 marking").blockIds().size() != 1
                    || instructions.size() != 5) throw new AssertionError("Sizes inside prose are details.");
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

    private static void reject(ModelProvider model, String prompt, String reason) throws InterruptedException {
        try {
            model.generate(prompt);
        } catch (IOException expected) {
            if (expected.getMessage().contains(reason)) return;
            throw new AssertionError("Unexpected failure for " + prompt, expected);
        }
        throw new AssertionError("Accepted " + prompt);
    }
}
