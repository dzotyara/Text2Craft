package io.github.dzotyara.llmcraft;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;

import net.minecraft.util.math.BlockPos;

import java.awt.Color;
import java.io.ByteArrayInputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.imageio.ImageIO;

final class VisualReviewCheck {
    private static final Gson JSON = new Gson();

    static void run() throws Exception {
        checkVisibleFaces();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var calls = new java.util.concurrent.CopyOnWriteArrayList<JsonObject>();
        var winner = new java.util.concurrent.atomic.AtomicReference<>("A");
        var bad = new AtomicBoolean();
        var match = new AtomicBoolean();
        var supportsImages = new AtomicBoolean(true);
        server.createContext(
                "/api/show",
                h -> {
                    try (h) {
                        byte[] body =
                                JSON.toJson(
                                                Map.of(
                                                        "capabilities",
                                                        supportsImages.get()
                                                                ? List.of("vision")
                                                                : List.of("completion")))
                                        .getBytes(StandardCharsets.UTF_8);
                        h.sendResponseHeaders(200, body.length);
                        h.getResponseBody().write(body);
                    }
                });
        String remodel =
                """
                {"name":"Fixture","parts":[{"label":"open supports","shape":"posts","material":"oak_log","x":[0,6],"y":[0,5],"z":[0,6]},{"label":"top","shape":"box","material":"red_concrete","x":[0,6],"y":[6,6],"z":[0,6]}]}
                """;
        server.createContext(
                "/api/chat",
                h -> {
                    try (h) {
                        var req =
                                JsonParser.parseString(
                                                new String(
                                                        h.getRequestBody().readAllBytes(),
                                                        StandardCharsets.UTF_8))
                                        .getAsJsonObject();
                        calls.add(req);
                        String sys =
                                req.getAsJsonArray("messages")
                                        .get(0)
                                        .getAsJsonObject()
                                        .get("content")
                                        .getAsString();
                        String reply =
                                sys.contains("You are inspecting")
                                        ? (match.get()
                                                ? "{\"defects\":[]}"
                                                : "{\"defects\":[\"Missing supports\"]}")
                                        : sys.contains("Compare two")
                                                ? JSON.toJson(
                                                        Map.of(
                                                                "observations",
                                                                "Supports and roof visible",
                                                                "winner",
                                                                winner.get()))
                                                : bad.get() ? "{}" : remodel;
                        byte[] data =
                                JSON.toJson(
                                                Map.of(
                                                        "done",
                                                        true,
                                                        "message",
                                                        Map.of("content", reply)))
                                        .getBytes(StandardCharsets.UTF_8);
                        h.sendResponseHeaders(200, data.length);
                        h.getResponseBody().write(data);
                    }
                });
        server.start();
        try {
            var vision =
                    new VisualReview(
                            new ModelProvider(
                                    URI.create("http://127.0.0.1:" + server.getAddress().getPort()),
                                    "local",
                                    42));
            var start = StructureBlueprint.parse(StructureBlueprint.LANTERN_GATE);
            String prompt = "7x7x7 open support frame";
            winner.set((prompt.hashCode() & 1) == 0 ? "A" : "B");
            var good = vision.inspect(prompt, null, start);
            require(
                    good.status() == VisualReview.Status.IMPROVED
                            && good.initial() == start
                            && !good.result().blockIds().equals(start.blockIds()),
                    "better visible repair");
            require(
                    BuildSize.measured(good.result().blockIds().keySet())
                            .equals(new BuildSize(7, 7, 7)),
                    "explicit dimensions");
            require(calls.size() == 3, "inspection, revision, comparison");
            var comparison =
                    calls.getLast()
                            .getAsJsonArray("messages")
                            .get(1)
                            .getAsJsonObject()
                            .getAsJsonArray("images");
            require(
                    comparison.size() == 2 && !comparison.get(0).equals(comparison.get(1)),
                    "two distinct renders compared");
            var png =
                    ImageIO.read(
                            new ByteArrayInputStream(
                                    Base64.getDecoder().decode(comparison.get(0).getAsString())));
            require(
                    png.getWidth() == VoxelViews.TILE * 2 && png.getHeight() > VoxelViews.TILE * 2,
                    "four-view PNG");
            winner.set("tie");
            require(vision.inspect(prompt, null, start).result() == start, "tie keeps original");
            bad.set(true);
            require(
                    vision.inspect(prompt, null, start).result() == start,
                    "invalid repair keeps original");
            match.set(true);
            calls.clear();
            require(
                    vision.inspect(prompt, null, start).status() == VisualReview.Status.MATCH
                            && calls.size() == 1,
                    "matching draft does not get rewritten");
            var first = calls.getFirst().getAsJsonArray("messages").get(1).getAsJsonObject();
            require(
                    first.get("content").getAsString().contains(prompt)
                            && first.getAsJsonArray("images").size() == 1,
                    "request and multi-view sheet reach model");
            calls.clear();
            vision.inspect("repaint the top", start, good.result());
            require(
                    calls.getFirst()
                                    .getAsJsonArray("messages")
                                    .get(1)
                                    .getAsJsonObject()
                                    .getAsJsonArray("images")
                                    .size()
                            == 2,
                    "edits compare reference and draft");
            calls.clear();
            supportsImages.set(false);
            var textOnly =
                    new VisualReview(
                            new ModelProvider(
                                    URI.create("http://127.0.0.1:" + server.getAddress().getPort()),
                                    ModelProvider.LOCAL_MODEL,
                                    42));
            var unavailable = textOnly.inspect(prompt, null, start);
            require(
                    unavailable.status() == VisualReview.Status.UNAVAILABLE
                            && unavailable.result() == start
                            && calls.isEmpty(),
                    "text-only fallback keeps draft");
        } finally {
            server.stop(0);
        }
    }

    private static void checkVisibleFaces() {
        var shape =
                new StructureBlueprint(
                        "View fixture",
                        "{}",
                        Map.of(
                                new BlockPos(0, 0, 0), "red_concrete",
                                new BlockPos(0, 0, 1), "blue_concrete",
                                new BlockPos(0, 1, 1), "lime_concrete"));
        var sheet = VoxelViews.sheet(shape);
        int tile = VoxelViews.TILE;
        int label = sheet.getHeight() / 2 - tile;
        var front = new Color(sheet.getRGB(tile / 2, label + 3 * tile / 4));
        var right = new Color(sheet.getRGB(tile + 3 * tile / 4, label + 3 * tile / 4));
        var top = new Color(sheet.getRGB(tile / 2, tile + 2 * label + tile / 4));
        require(front.getRed() > front.getBlue(), "front shows the near red voxel");
        require(right.getBlue() > right.getRed(), "right shows the rear blue voxel");
        require(
                top.getGreen() > top.getRed() && top.getGreen() > top.getBlue(),
                "top shows the highest green voxel");
    }

    private static void require(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
    }
}
