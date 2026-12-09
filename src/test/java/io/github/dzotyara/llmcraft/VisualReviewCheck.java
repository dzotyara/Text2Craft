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
        var lost = new AtomicBoolean();
        var same = new AtomicBoolean();
        var allClear = new AtomicBoolean();
        var newGeometryClear = new AtomicBoolean();
        var bad = new AtomicBoolean();
        var disabled = new AtomicBoolean();
        var first = new java.util.concurrent.atomic.AtomicReference<String>();
        server.createContext(
                "/api/show",
                h -> {
                    try (h) {
                        send(
                                h,
                                Map.of(
                                        "capabilities",
                                        disabled.get() ? List.of() : List.of("vision")));
                    }
                });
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
                        var messages = req.getAsJsonArray("messages");
                        var sys = messages.get(0).getAsJsonObject().get("content").getAsString();
                        var user = messages.get(1).getAsJsonObject();
                        String answer;
                        if (sys.equals(DetailReview.PLAN)) {
                            require(
                                    !user.has("images")
                                            && !user.get("content")
                                                    .getAsString()
                                                    .contains("Existing parts"),
                                    "independent checklist before seeing geometry");
                            answer = JSON.toJson(Map.of("criteria", List.of("base", "top")));
                        } else if (sys.equals(DetailReview.MAP)) {
                            answer =
                                    JSON.toJson(
                                            Map.of(
                                                    "links",
                                                    List.of(List.of(0), List.of()),
                                                    "preserve",
                                                    List.of(),
                                                    "editable",
                                                    List.of()));
                        } else if (sys.equals(DetailReview.ADDITION)) {
                            var sheets = user.getAsJsonArray("images");
                            require(
                                    sheets.size() == 2 && !sheets.get(0).equals(sheets.get(1)),
                                    "isolated edit and entire build both inspected");
                            answer =
                                    JSON.toJson(
                                            Map.of(
                                                    "evidence",
                                                    "isolated new part",
                                                    "grade",
                                                    newGeometryClear.get() ? "clear" : "missing"));
                        } else if (sys.equals(DetailReview.ASSESS)) {
                            String png = user.getAsJsonArray("images").get(0).getAsString();
                            first.compareAndSet(null, png);
                            boolean original = png.equals(first.get());
                            boolean base = user.get("content").getAsString().equals("base");
                            String grade =
                                    base
                                            ? (original || !lost.get() ? "clear" : "partial")
                                            : (original || same.get() ? "missing" : "clear");
                            answer =
                                    JSON.toJson(
                                            Map.of(
                                                    "evidence",
                                                    "front silhouette",
                                                    "grade",
                                                    allClear.get() ? "clear" : grade));
                        } else {
                            answer =
                                    bad.get()
                                            ? "{}"
                                            : "{\"changes\":[{\"op\":\"add\",\"part\":{\"label\":\"top\",\"shape\":\"box\",\"material\":\"red_concrete\",\"x\":[0,0],\"y\":[5,5],\"z\":[0,0]}}]}";
                        }
                        send(h, Map.of("done", true, "message", Map.of("content", answer)));
                    }
                });
        server.start();
        try {
            var vision =
                    new VisualReview(
                            new ModelProvider(
                                    URI.create("http://127.0.0.1:" + server.getAddress().getPort()),
                                    ModelProvider.LOCAL_MODEL,
                                    42));
            var base = StructureBlueprint.parse(StructureBlueprint.LANTERN_GATE);
            var good = vision.inspect("a frame with red top", null, base);
            require(good.status() == VisualReview.Status.IMPROVED, "new detail accepted");
            require(
                    good.result().blockIds().entrySet().containsAll(base.blockIds().entrySet()),
                    "exact locked material/coordinates retained");
            var assessments =
                    calls.stream()
                            .filter(
                                    r ->
                                            r.getAsJsonArray("messages")
                                                    .get(0)
                                                    .getAsJsonObject()
                                                    .get("content")
                                                    .getAsString()
                                                    .equals(DetailReview.ASSESS))
                            .toList();
            require(assessments.size() == 4, "each version assessed independently");
            var msg = assessments.get(0).getAsJsonArray("messages").get(1).getAsJsonObject();
            var msg2 = assessments.get(2).getAsJsonArray("messages").get(1).getAsJsonObject();
            require(
                    msg.get("content").equals(msg2.get("content"))
                            && !msg.get("images").equals(msg2.get("images")),
                    "same rubric and distinct rendered pixels");
            var sheet =
                    ImageIO.read(
                            new ByteArrayInputStream(
                                    Base64.getDecoder()
                                            .decode(
                                                    msg.getAsJsonArray("images")
                                                            .get(0)
                                                            .getAsString())));
            require(sheet.getWidth() == 2 * VoxelViews.TILE, "four-view sheet delivered");
            lost.set(true);
            require(
                    vision.inspect("add a top", base, good.result()).result() == base,
                    "one lost detail vetoes an edit even with gains");
            lost.set(false);
            same.set(true);
            require(
                    vision.inspect("add a top", base, good.result()).result() == base,
                    "tie retains parent");
            allClear.set(true);
            require(
                    vision.inspect("Add a top. Keep all existing blocks.", base, good.result())
                                    .result()
                            == base,
                    "existing details do not satisfy a request for an addition");
            newGeometryClear.set(true);
            var additive =
                    vision.inspect("Add a top. Keep all existing blocks.", base, good.result());
            require(
                    additive.status() == VisualReview.Status.IMPROVED
                            && additive.result().blockIds().equals(good.result().blockIds()),
                    "select a verified new part even when the original looked complete");
            newGeometryClear.set(false);
            allClear.set(false);
            same.set(false);
            bad.set(true);
            require(
                    vision.inspect("add a top", null, base).result() == base,
                    "failed patch keeps initial build");
            var forged =
                    new StructureBlueprint("fixture", "{}", Map.of(new BlockPos(0, 0, 0), "stone"));
            require(
                    vision.inspect("add a top", base, forged).result() == base,
                    "damage to locked voxels vetoes an edit");
            disabled.set(true);
            require(
                    vision.inspect("add a top", base, good.result()).result() == base,
                    "unavailable reviewer keeps saved version");
        } finally {
            server.stop(0);
        }
        var opening = BuildScene.from(StructureBlueprint.parse(StructureBlueprint.LANTERN_GATE));
        var empty = opening.protectedOpenings(java.util.Set.of(), opening.blueprint().blockIds());
        require(
                empty.contains(new BlockPos(2, 0, 0)) && !empty.contains(new BlockPos(2, 4, 0)),
                "protect an existing cut while allowing occupied decorative features");
        var rim = new java.util.HashSet<BlockPos>();
        for (int x = 0; x < 5; x++)
            for (int y = 0; y < 5; y++)
                if (x == 0 || x == 4 || y == 0 || y == 4) rim.add(new BlockPos(x, y, 0));
        var filled = new java.util.HashSet<>(rim);
        for (int x = 1; x < 4; x++) for (int y = 1; y < 4; y++) filled.add(new BlockPos(x, y, 1));
        require(
                !ProjectedOpenings.firstLoss(rim, rim, filled).isEmpty(),
                "overlaid voxels must not seal a protected through-hole");
        require(
                ProjectedOpenings.firstLoss(rim, rim, rim).isEmpty(),
                "unchanged apertures survive");
        var mesh =
                JsonParser.parseString(
                                """
                                {"name":"Fixture","forms":[{"label":"surface","kind":"triangle","material":"lime_concrete","mirror":true,"points":[0,0,0,1,6,9,7,1,2]},{"label":"line","kind":"tube","material":"red_concrete","mirror":false,"points":[0,0,0,-6,9,0,2,0]}]}
                                """)
                        .getAsJsonObject();
        var built = Sculpture.build(mesh, BuildSize.hints("13x11x17 a fixture"));
        require(
                StructureBlueprint.parse(built.json()).blockIds().equals(built.blockIds()),
                "surface/stroke survive save and reload");
        require(
                BuildSize.measured(built.blockIds().keySet()).equals(new BuildSize(13, 11, 17)),
                "explicit dimensions preserved");
    }

    private static void send(com.sun.net.httpserver.HttpExchange h, Object v)
            throws java.io.IOException {
        var bytes = JSON.toJson(v).getBytes(StandardCharsets.UTF_8);
        h.sendResponseHeaders(200, bytes.length);
        h.getResponseBody().write(bytes);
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
