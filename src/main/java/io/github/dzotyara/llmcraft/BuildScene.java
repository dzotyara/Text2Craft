package io.github.dzotyara.llmcraft;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;

/**
 * An editable scene made from bounded geometric primitives. Coordinates are inclusive block units.
 */
final class BuildScene {
    private static final Gson GSON = new Gson();
    private static final int MAX_PARTS = 128;
    private static final int COORD_LIMIT = 48;
    private static final List<String> SHAPES =
            List.of(
                    "box",
                    "posts",
                    "walls",
                    "ellipsoid",
                    "cylinder_y",
                    "cylinder_x",
                    "cylinder_z",
                    "cone_y",
                    "pyramid_y",
                    "ridge_z",
                    "ring_x",
                    "ring_y",
                    "ring_z",
                    "frustum_y",
                    "shell",
                    "beam",
                    "cut");
    static final String DESIGN =
            """
            You are a Minecraft voxel artist. Design an original 3D object using a small number of GEOMETRIC FEATURES. A bounding frame is empty space, width x (left/right), height y (up), depth z (front/back). Choose frame dimensions in blocks, 1..24. Make it wide enough for all requested separate details. Face -z. Each feature independently snaps to that frame. Do not invent a filled base unless one really exists.
            Select the axes and topology of each part. Prefer the most specific primitive:
            four_posts = four separate vertical columns at the four corners of a footprint (one feature for all four); plate_y = thin horizontal sheet; panel_z = thin upright sheet facing front; panel_x = thin upright sheet facing sideways; bar_x = long left-right beam; bar_z = long front-back beam; bar_y = tall vertical shaft; taper_y = circular volume wider below than above; oval = ellipsoid; disc_y = round horizontal slice; ring_y = hollow round horizontal slice; hoop_z or hoop_x = vertical ring; ridge_z = triangular prism; walls = four side walls with empty inside; hollow_box = shell; box = solid; cut = empty box.
            Each feature has a width, height and depth FRACTION of the frame chosen from thin, quarter, half, most, full. thin means 1 block. An axis fixed by a primitive (e.g. plate_y has thickness 1 on y) stays thin unless you explicitly want thicker geometry, and the engine keeps rods thin on the other axes. For four_posts width and depth describe the rectangle spanned by the four feet, NOT the thickness of a foot. Place the feature by a center or edge on EACH axis: x = left, middle, right; y = bottom, middle, top; z = front, middle, back. bottom sits on the floor, top lines up with the ceiling. For upper-only or lower-only volumes use half + top/bottom. For repeated features list separate rows or use four_posts. For narrow bands on a tapered part use disc_y in its midsection with a smaller diameter than the base.
            Output compact JSON with name, frame [width,height,depth] and features. Each row is an array ["label","primitive","block","width","height","depth","x","y","z"]. Use 3–10 meaningful rows. Choose materials: oak_planks, oak_log, birch_planks, spruce_planks, stone, stone_bricks, cobblestone, bricks, glass, sea_lantern, gold_block, iron_block, quartz_block or one of the sixteen colors of concrete. Emit only the features needed for the request. Preserve air gaps and openings.
            """;
    static final String ATTACH =
            """
            Design a recognizable Minecraft voxel sculpture from generic solids attached to each other. First identify what features make this subject recognizable, and what must be empty. Choose block dimensions at a scale where thin features can be seen. Use x for LEFT/RIGHT, y for UP, z for FRONT/BACK. Orient the subject facing the FRONT (-z). Width is left-to-right, length is front-to-back. One block is enough for a thin sheet. Use symmetry.
            Output JSON {"name":"...", "parts":[{"label":"...", "shape":"box","material":"oak_planks","width":5,"height":1,"depth":3,"parent":0,"x":"center","y":"above","z":"center"}]}.
            First part is the main solid or group of supports; it is automatically placed at origin. For each later part, parent is the ZERO-based index of an earlier part. Give each part its own width,height,depth in native Minecraft blocks (1..24). You DO NOT need to calculate coordinates. Our engine attaches each part to its parent:
            x choices: center, left_edge, right_edge, left_of, right_of. y choices: center, bottom_edge, top_edge, above, below. z choices: center, front_edge, back_edge, in_front, behind. Edge aligns the named edge INSIDE the parent; above/below/left_of/etc attach OUTSIDE touching the parent. Use the same parent and opposite sides for symmetric parts. You can overlay a narrow stripe by placing a shallow layer inside its parent. Keep voids open.
            Shapes: box solid, posts four separate corner uprights of a rectangle, walls four perimeter walls, ellipsoid, cylinder_x, cylinder_y, cylinder_z, cone_y tapering upward, pyramid_y, ridge_z (triangular prism), ring_x, ring_y, ring_z, beam, cut. Parts later in the list paint over earlier ones. Only use the necessary pieces, typically 3–10. User details and materials take priority. Allowed materials: stone, stone_bricks, cobblestone, bricks, blackstone, quartz_block, oak_planks, oak_log, birch_planks, spruce_planks, white_concrete, red_concrete, blue_concrete, orange_concrete, yellow_concrete, green_concrete, black_concrete, gray_concrete, glass, sea_lantern, glowstone, gold_block.
            """;
    static final String ORIENT =
            """
            Orient parts in an original 3D model of the user's requested object. Imagine the real object facing front. For each named part below, decide its intended position relative to its own parent, using words only. Example horizontal directions: left/center/right. Vertical: bottom/middle/top. Depth: front/middle/back. Answer a single JSON object {"positions":[["part name","left|center|right","bottom|middle|top","front|middle|back"],...]}. Consider the actual purpose of each named part. Related details must stay with their parent. Do not output coordinates. Only include real parts in the list. Use exactly the names supplied.
            """;
    static final String EDIT =
            """
            Edit an existing voxel scene in response to the player's latest instruction. The input includes the
            current parts with zero-based indexes. Return ONLY the requested changes. Unmentioned parts are
            preserved. recolor changes just the material of an existing part. replace changes the selected part's
            geometry using all fields of a new part. remove deletes one existing part and add appends a new part.
            Indexes refer to the unchanged input scene, even after removals. For extra details use add.
            For a color change return {"changes":[{"op":"recolor","index":1,"material":"red_concrete"}]} with the actual matching index and target material.
            If the instruction changes a material throughout the build, emit a recolor for EACH matching visible part. Never return an empty list for a material change.
            For a new part return {"changes":[{"op":"add","part":{"label":"new detail","shape":"box","material":"glass","x":[2,2],"y":[4,4],"z":[2,2]}}]} using the coordinates requested for the actual scene. Replacements also supply index. For cuts use shape cut with a material.
            Keep the same coordinate system as the existing scene. x is width, y is height, z is depth.
            Each pair is an inclusive range in blocks. Keep ground contact, proportions and intended open space.
            """;

    private static Map<String, Object> fields(Object... pairs) {
        var m = new LinkedHashMap<String, Object>();
        for (int i = 0; i < pairs.length; i += 2) m.put((String) pairs[i], pairs[i + 1]);
        return m;
    }

    private static Map<String, Object> object(Map<String, Object> props) {
        return Map.of(
                "type",
                "object",
                "properties",
                props,
                "required",
                List.copyOf(props.keySet()),
                "additionalProperties",
                false);
    }

    private static Map<String, Object> array(Object item, int low, int high) {
        return Map.of("type", "array", "items", item, "minItems", low, "maxItems", high);
    }

    private static Map<String, Object> numbers(int min, int max) {
        return Map.of("type", "integer", "minimum", min, "maximum", max);
    }

    private static Map<String, Object> word(int max) {
        return Map.of("type", "string", "minLength", 1, "maxLength", max);
    }

    private static Map<String, Object> partSchema() {
        var range = array(numbers(-COORD_LIMIT, COORD_LIMIT), 2, 2);
        return object(
                fields(
                        "label",
                        word(48),
                        "shape",
                        Map.of("enum", SHAPES),
                        "material",
                        Map.of("enum", StructureBlueprint.MATERIALS),
                        "x",
                        range,
                        "y",
                        range,
                        "z",
                        range));
    }

    static JsonObject rebuildSchema() {
        return GSON.toJsonTree(
                        object(fields("name", word(48), "parts", array(partSchema(), 1, 14))))
                .getAsJsonObject();
    }

    static BuildScene rebuild(JsonObject value, BuildSize.Hints hints) {
        return sculpted(text(value, "name"), parts(value), hints);
    }

    static BuildScene sculpted(String name, List<Part> parts, BuildSize.Hints hints) {
        if (name.isBlank()
                || name.length() > 48
                || name.codePoints().anyMatch(Character::isISOControl))
            throw bad("Invalid scene name");
        var solids = parts.stream().filter(part -> !part.shape().equals("cut")).toList();
        if (solids.isEmpty()) throw bad("A repair needs solid geometry");
        int[] axes = {extent(solids, Part::x), extent(solids, Part::y), extent(solids, Part::z)};
        double scale = Math.min(1, 24.0 / java.util.Arrays.stream(axes).max().orElseThrow());
        var bounds =
                hints.resolve(
                        new BuildSize(
                                Math.max(1, (int) Math.round(axes[0] * scale)),
                                Math.max(1, (int) Math.round(axes[1] * scale)),
                                Math.max(1, (int) Math.round(axes[2] * scale))));
        return fit(name, parts, bounds);
    }

    static JsonObject attachmentSchema() {
        var length = numbers(1, 24);
        var part =
                object(
                        fields(
                                "label",
                                word(48),
                                "shape",
                                Map.of("enum", SHAPES),
                                "material",
                                Map.of("enum", StructureBlueprint.MATERIALS),
                                "width",
                                length,
                                "height",
                                length,
                                "depth",
                                length,
                                "parent",
                                numbers(0, 15),
                                "x",
                                Map.of(
                                        "enum",
                                        List.of(
                                                "center",
                                                "left_edge",
                                                "right_edge",
                                                "left_of",
                                                "right_of")),
                                "y",
                                Map.of(
                                        "enum",
                                        List.of(
                                                "center",
                                                "bottom_edge",
                                                "top_edge",
                                                "below",
                                                "above")),
                                "z",
                                Map.of(
                                        "enum",
                                        List.of(
                                                "center",
                                                "front_edge",
                                                "back_edge",
                                                "in_front",
                                                "behind"))));
        return GSON.toJsonTree(object(fields("name", word(64), "parts", array(part, 1, 16))))
                .getAsJsonObject();
    }

    static JsonObject editSchema(int parts) {
        return patchSchema(numbers(0, parts - 1), 48);
    }

    static JsonObject repairSchema(Set<Integer> editable) {
        return patchSchema(
                editable.isEmpty() ? null : Map.of("enum", editable.stream().sorted().toList()), 4);
    }

    private static JsonObject patchSchema(Map<String, ?> indices, int limit) {
        var ops = new ArrayList<Map<String, Object>>();
        ops.add(object(fields("op", Map.of("const", "add"), "part", partSchema())));
        if (indices != null) {
            ops.add(
                    object(
                            fields(
                                    "op",
                                    Map.of("const", "recolor"),
                                    "index",
                                    indices,
                                    "material",
                                    Map.of("enum", StructureBlueprint.MATERIALS))));
            ops.add(
                    object(
                            fields(
                                    "op",
                                    Map.of("const", "replace"),
                                    "index",
                                    indices,
                                    "part",
                                    partSchema())));
            ops.add(object(fields("op", Map.of("const", "remove"), "index", indices)));
        }
        return GSON.toJsonTree(object(fields("changes", array(Map.of("anyOf", ops), 0, limit))))
                .getAsJsonObject();
    }

    record Range(int a, int b) {
        int lo() {
            return Math.min(a, b);
        }

        int hi() {
            return Math.max(a, b);
        }

        double unit(int x) {
            int length = hi() - lo() + 1;
            double offset = 2.0 * x - a - b;
            // An even cross-section has two central cells; both must reach the end of a narrow
            // solid.
            return Math.copySign((Math.abs(offset) - (length % 2 == 0 ? 1 : 0)) / length, offset);
        }

        Range fit(int min, int max, int length) {
            if (max == min) return new Range(0, 0);
            // Map voxel cells, not just their centers: adjacent surfaces still touch after
            // enlargement.
            int span = max - min + 1;
            int first = (lo() - min) * length / span;
            int last = ((hi() - min + 1) * length + span - 1) / span - 1;
            return a <= b ? new Range(first, last) : new Range(last, first);
        }
    }

    record Part(String label, String shape, String material, Range x, Range y, Range z,
            VoxelStencil stencil) {
        Part(String label, String shape, String material, Range x, Range y, Range z) {
            this(label, shape, material, x, y, z, null);
        }

        JsonObject json() {
            var value =
                    GSON.toJsonTree(
                            fields(
                                    "label",
                                    label,
                                    "shape",
                                    shape,
                                    "material",
                                    material,
                                    "x",
                                    List.of(x.a, x.b),
                                    "y",
                                    List.of(y.a, y.b),
                                    "z",
                                    List.of(z.a, z.b)))
                    .getAsJsonObject();
            if (stencil != null) value.add("stencil", stencil.json());
            return value;
        }

        static Part read(JsonObject p) {
            boolean stamped = p.has("stencil");
            if (!p.keySet()
                    .equals(
                            stamped
                                    ? Set.of("label", "shape", "material", "x", "y", "z", "stencil")
                                    : Set.of("label", "shape", "material", "x", "y", "z")))
                throw bad("Unexpected part fields");
            String label = text(p, "label");
            String shape = text(p, "shape");
            String material = text(p, "material");
            if (!(stamped ? shape.equals("stencil") : SHAPES.contains(shape)) || !StructureBlueprint.MATERIALS.contains(material))
                throw bad("Unknown primitive or material");
            return new Part(label, shape, material, range(p, "x"), range(p, "y"), range(p, "z"),
                    stamped ? VoxelStencil.read(p.getAsJsonObject("stencil")) : null);
        }

        Part recolor(String value) {
            return new Part(label, shape, value, x, y, z, stencil);
        }

        void draw(Map<BlockPos, String> blocks) {
            if (stencil != null) {
                stencil.draw(blocks, this);
                return;
            }
            if (shape.equals("beam")) {
                // A six-connected line, including diagonal joints at every voxel transition.
                int steps =
                        Math.max(
                                1,
                                Math.max(
                                        x.hi() - x.lo(),
                                        Math.max(y.hi() - y.lo(), z.hi() - z.lo())));
                int py = y.a, pz = z.a;
                for (int s = 0; s <= steps; s++) {
                    int nx = lerp(x, s, steps), ny = lerp(y, s, steps), nz = lerp(z, s, steps);
                    blocks.put(new BlockPos(nx, py, pz), material);
                    blocks.put(new BlockPos(nx, ny, pz), material);
                    blocks.put(new BlockPos(nx, ny, nz), material);
                    py = ny;
                    pz = nz;
                }
                return;
            }
            for (int j = y.lo(); j <= y.hi(); j++)
                for (int k = z.lo(); k <= z.hi(); k++)
                    for (int i = x.lo(); i <= x.hi(); i++) {
                        double u = x.unit(i), v = y.unit(j), w = z.unit(k);
                        boolean edgeX = i == x.lo() || i == x.hi(),
                                edgeZ = k == z.lo() || k == z.hi();
                        double rise = (j - y.lo()) / (double) Math.max(1, y.hi() - y.lo());
                        double radius =
                                1
                                        - rise
                                                * (1
                                                        - 1.0
                                                                / Math.max(
                                                                        1,
                                                                        Math.min(
                                                                                x.hi() - x.lo() + 1,
                                                                                z.hi() - z.lo()
                                                                                        + 1)));
                        boolean include =
                                switch (shape) {
                                    case "posts" -> edgeX && edgeZ;
                                    case "walls" -> edgeX || edgeZ;
                                    case "ellipsoid" -> u * u + v * v + w * w <= 1.00001;
                                    case "cylinder_x" -> v * v + w * w <= 1.00001;
                                    case "cylinder_y" -> u * u + w * w <= 1.00001;
                                    case "cylinder_z" -> u * u + v * v <= 1.00001;
                                    case "cone_y" -> u * u + w * w <= radius * radius + 0.00001;
                                    case "frustum_y" ->
                                            u * u + w * w <= Math.pow(1 - .65 * rise, 2) + .00001;
                                    case "shell" -> edgeX || edgeZ || j == y.lo() || j == y.hi();
                                    case "pyramid_y" ->
                                            Math.max(Math.abs(u), Math.abs(w)) <= radius + 0.00001;
                                    case "ridge_z" ->
                                            Math.abs(u)
                                                    <= 1
                                                            - rise
                                                                    * (1
                                                                            - 1.0
                                                                                    / (x.hi()
                                                                                            - x.lo()
                                                                                            + 1))
                                                            + 0.00001;
                                    case "ring_x" -> ring(v, w, y, z);
                                    case "ring_y" -> ring(u, w, x, z);
                                    case "ring_z" -> ring(u, v, x, y);
                                    default -> true;
                                };
                        if (include) {
                            var pos = new BlockPos(i, j, k);
                            if (shape.equals("cut")) blocks.remove(pos);
                            else blocks.put(pos, material);
                        }
                    }
        }

        private static int lerp(Range r, int i, int n) {
            return r.a + (int) Math.round((r.b - r.a) * i / (double) n);
        }

        private static boolean ring(double a, double b, Range p, Range q) {
            double inside =
                    Math.max(0, 1 - 2.6 / Math.min(p.hi() - p.lo() + 1, q.hi() - q.lo() + 1));
            return a * a + b * b <= 1.00001 && a * a + b * b >= inside * inside;
        }
    }

    final String name;
    final List<Part> parts;

    private BuildScene(String name, List<Part> parts) {
        this.name = name;
        this.parts = List.copyOf(parts);
    }

    private static IllegalArgumentException bad(String s) {
        return new IllegalArgumentException(s);
    }

    private static String text(JsonObject obj, String key) {
        var e = obj.get(key);
        if (e == null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isString())
            throw bad("Expected " + key);
        String s = e.getAsString().strip();
        if (s.isEmpty() || s.length() > 48 || s.codePoints().anyMatch(Character::isISOControl))
            throw bad("Invalid " + key);
        return s;
    }

    private static int integer(JsonElement e, int min, int max) {
        if (e == null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isNumber())
            throw bad("Expected integer");
        int n = e.getAsBigDecimal().intValueExact();
        if (n < min || n > max)
            throw bad("Expected an integer in [" + min + "," + max + "], received " + n);
        return n;
    }

    private static JsonArray vector(JsonObject p, String key, int len) {
        var arr = p.getAsJsonArray(key);
        if (arr == null || arr.size() != len) throw bad("Expected " + len + " values for " + key);
        return arr;
    }

    private static Range range(JsonObject p, String key) {
        var a = vector(p, key, 2);
        return new Range(
                integer(a.get(0), -COORD_LIMIT, COORD_LIMIT),
                integer(a.get(1), -COORD_LIMIT, COORD_LIMIT));
    }

    private static List<Part> parts(JsonObject p) {
        var a = p.getAsJsonArray("parts");
        if (a == null || a.isEmpty() || a.size() > MAX_PARTS) throw bad("Invalid part count");
        var result = new ArrayList<Part>();
        for (var e : a) result.add(Part.read(e.getAsJsonObject()));
        return result;
    }

    static String material(String raw) {
        String id =
                raw.replaceFirst("^minecraft:", "")
                        .toLowerCase(java.util.Locale.ROOT)
                        .replace(' ', '_');
        if (StructureBlueprint.MATERIALS.contains(id)) return id;
        // Some local models emit the material family before the dye name.
        for (String family : List.of("concrete", "wool", "stained_glass", "terracotta")) {
            if (id.startsWith(family + "_")) {
                String canonical = id.substring(family.length() + 1) + "_" + family;
                if (StructureBlueprint.MATERIALS.contains(canonical)) return canonical;
            }
        }
        if (StructureBlueprint.MATERIALS.contains(id + "_block")) return id + "_block";
        if (id.equals("glass_pane")) return "glass";
        if (id.endsWith("_stained_glass_pane")) id = id.substring(0, id.length() - 5);
        for (String suffix :
                List.of("_stairs", "_slab", "_fence", "_fence_gate", "_trapdoor", "_button")) {
            if (id.endsWith(suffix)) {
                String base = id.substring(0, id.length() - suffix.length());
                for (String option : List.of(base + "_planks", base, base + "s", base + "_block")) {
                    if (StructureBlueprint.MATERIALS.contains(option)) return option;
                }
            }
        }
        if (!StructureBlueprint.MATERIALS.contains(id))
            throw bad("Unknown material " + id + ". Use a supported full block.");
        return id;
    }

    static BuildScene generate(JsonObject p, BuildSize.Hints hints) {
        return generate(p, hints, "");
    }

    private static final java.util.regex.Pattern SINGLE_SIDE =
            java.util.regex.Pattern.compile(
                    "(?iuU)\\b(?:on (?:only )?one (?:side|edge)|on a single (?:side|edge)|с одной"
                            + " стороны|по одному краю|вдоль одной (?:стороны|кромки))\\b");

    static BuildScene generate(JsonObject p, BuildSize.Hints hints, String request) {
        String name = text(p, "name");
        var frame = vector(p, "frame", 3);
        int[] dimensions = new int[3];
        for (int i = 0; i < 3; i++) dimensions[i] = integer(frame.get(i), 1, 256);
        var features = p.getAsJsonArray("features");
        if (features == null || features.isEmpty() || features.size() > 64)
            throw bad("Expected 1 to 64 features.");
        int longest = java.util.Arrays.stream(dimensions).max().orElseThrow();
        // Preserve the model's proportions while giving a multipart silhouette enough voxel
        // resolution.
        double scale =
                Math.min(24.0 / longest, features.size() >= 3 ? Math.max(1, 9.0 / longest) : 1);
        for (int i = 0; i < 3; i++)
            if (dimensions[i] > 1)
                dimensions[i] = Math.max(1, (int) Math.round(dimensions[i] * scale));
        var chosen = hints.resolve(new BuildSize(dimensions[0], dimensions[1], dimensions[2]));
        int[] axes = {chosen.width(), chosen.height(), chosen.depth()};
        var parts = new ArrayList<Part>();
        for (var feature : features) {
            var row = feature.getAsJsonArray();
            if (row.size() != 9)
                throw bad(
                        "A feature needs nine values: label, primitive, material, three extents and"
                                + " three positions.");
            String label = row.get(0).getAsString(),
                    kind = row.get(1).getAsString().toLowerCase(java.util.Locale.ROOT);
            if (label.isBlank()
                    || label.length() > 48
                    || label.codePoints().anyMatch(Character::isISOControl))
                throw bad("Invalid feature label");
            String mat = kind.equals("cut") ? "stone" : material(row.get(2).getAsString());
            int[] length = new int[3];
            for (int j = 0; j < 3; j++) length[j] = span(row.get(3 + j).getAsString(), axes[j]);
            String shape =
                    switch (kind) {
                        case "four_posts", "posts" -> {
                            if (List.of("left", "right").contains(row.get(6).getAsString())
                                    && List.of("front", "back")
                                            .contains(row.get(8).getAsString())) {
                                length[0] = 1;
                                length[2] = 1;
                                yield "box";
                            }
                            yield "posts";
                        }
                        case "plate_y", "panel_y" -> {
                            length[1] = 1;
                            yield "box";
                        }
                        case "panel_x", "plate_x" -> {
                            length[0] = 1;
                            yield "box";
                        }
                        case "panel_z", "plate_z" -> {
                            length[2] = 1;
                            yield "box";
                        }
                        case "bar_x" -> {
                            length[1] = thin(length[1], axes[1]);
                            length[2] = thin(length[2], axes[2]);
                            yield "box";
                        }
                        case "bar_y" -> {
                            length[0] = thin(length[0], axes[0]);
                            length[2] = thin(length[2], axes[2]);
                            yield "box";
                        }
                        case "bar_z" -> {
                            length[0] = thin(length[0], axes[0]);
                            length[1] = thin(length[1], axes[1]);
                            yield "box";
                        }
                        case "taper_y", "frustum" -> "frustum_y";
                        case "cylinder", "disc" -> "cylinder_y";
                        case "oval", "sphere" -> "ellipsoid";
                        case "disc_y" -> {
                            length[1] = 1;
                            yield "cylinder_y";
                        }
                        case "hoop_x" -> {
                            length[0] = 1;
                            yield "ring_x";
                        }
                        case "hoop_z" -> {
                            length[2] = 1;
                            yield "ring_z";
                        }
                        case "hollow_box" -> "shell";
                        default -> {
                            if (kind.equals(mat)) yield "box";
                            if (!SHAPES.contains(kind)) throw bad("Unknown primitive " + kind);
                            yield kind;
                        }
                    };
            var x = snap(row.get(6).getAsString(), axes[0], length[0], "left", "right");
            var y = snap(row.get(7).getAsString(), axes[1], length[1], "bottom", "top");
            var z = snap(row.get(8).getAsString(), axes[2], length[2], "front", "back");
            // A ring with a one-cell footprint cannot enclose anything. Fit it to the
            // existing cross-section under its center, keeping the band at the chosen height.
            if (shape.equals("ring_y") && length[0] < 3 && length[2] < 3 && !parts.isEmpty()) {
                var prior = new HashMap<BlockPos, String>();
                for (var part : parts) part.draw(prior);
                final int level = (y.lo() + y.hi()) / 2;
                var slice = prior.keySet().stream().filter(cell -> cell.getY() == level).toList();
                if (!slice.isEmpty()) {
                    var xs = slice.stream().mapToInt(BlockPos::getX).summaryStatistics();
                    var zs = slice.stream().mapToInt(BlockPos::getZ).summaryStatistics();
                    x =
                            new Range(
                                    Math.max(0, xs.getMin() - 1),
                                    Math.min(axes[0] - 1, xs.getMax() + 1));
                    z =
                            new Range(
                                    Math.max(0, zs.getMin() - 1),
                                    Math.min(axes[2] - 1, zs.getMax() + 1));
                    y = new Range(level, level);
                }
            }
            if ((kind.equals("panel_z") || kind.equals("panel_x"))
                    && SINGLE_SIDE.matcher(request).find()) {
                // Collapse only matching copies of the same labeled panel on opposing faces.
                var panelX = x;
                var panelY = y;
                var panelZ = z;
                parts.removeIf(
                        old ->
                                old.label.equals(label)
                                        && old.material.equals(mat)
                                        && old.shape.equals(shape)
                                        && old.y.equals(panelY)
                                        && (kind.equals("panel_z")
                                                ? old.x.equals(panelX)
                                                        && opposite(old.z, panelZ, axes[2])
                                                : old.z.equals(panelZ)
                                                        && opposite(old.x, panelX, axes[0])));
            }
            parts.add(new Part(label, shape, mat, x, y, z));
        }
        // Explicit sizes are measured on occupied blocks; empty margins do not count.
        if (hints.any()) {
            var solids = parts.stream().filter(f -> !f.shape.equals("cut")).toList();
            if (solids.isEmpty()) throw bad("A build needs a visible solid");
            return fit(
                    name,
                    parts,
                    hints.resolve(
                            new BuildSize(
                                    extent(solids, Part::x),
                                    extent(solids, Part::y),
                                    extent(solids, Part::z))));
        }
        return new BuildScene(name, parts);
    }

    private static boolean opposite(Range a, Range b, int size) {
        return size > 1 && a.a == a.b && b.a == b.b && a.a != b.a && a.a + b.a == size - 1;
    }

    static BuildScene attached(JsonObject value, BuildSize.Hints hints) {
        return attached(value, hints, Map.of());
    }

    static Map<String, List<String>> orientations(JsonObject value) {
        var rows = value.getAsJsonArray("positions");
        if (rows == null || rows.size() > 64) throw bad("Invalid orientation list");
        var result = new HashMap<String, List<String>>();
        for (var item : rows) {
            var row = item.getAsJsonArray();
            if (row.size() != 4) throw bad("Invalid orientation");
            result.put(
                    row.get(0).getAsString(),
                    List.of(
                            row.get(1).getAsString(),
                            row.get(2).getAsString(),
                            row.get(3).getAsString()));
        }
        return result;
    }

    static BuildScene attached(
            JsonObject value, BuildSize.Hints hints, Map<String, List<String>> orientation) {
        var rows = value.getAsJsonArray("parts");
        if (rows == null || rows.isEmpty() || rows.size() > 64)
            throw bad("Expected 1 to 64 attached parts.");
        var parts = new ArrayList<Part>();
        for (var item : rows) {
            var row = item.getAsJsonObject();
            String shape = text(row, "shape");
            if (!SHAPES.contains(shape)) throw bad("Unknown primitive " + shape);
            int w = integer(row.get("width"), 1, 24),
                    h = integer(row.get("height"), 1, 24),
                    d = integer(row.get("depth"), 1, 24);
            Range x = new Range(0, w - 1), y = new Range(0, h - 1), z = new Range(0, d - 1);
            if (!parts.isEmpty()) {
                var parent = parts.get(integer(row.get("parent"), 0, parts.size() - 1));
                x =
                        attach(
                                parent.x,
                                w,
                                text(row, "x"),
                                "left_edge",
                                "right_edge",
                                "left_of",
                                "right_of");
                y =
                        attach(
                                parent.y,
                                h,
                                text(row, "y"),
                                "bottom_edge",
                                "top_edge",
                                "below",
                                "above");
                z =
                        attach(
                                parent.z,
                                d,
                                text(row, "z"),
                                "front_edge",
                                "back_edge",
                                "in_front",
                                "behind");
                var position = orientation.get(text(row, "label"));
                if (position != null) {
                    x = orient(parent.x, x, position.get(0), "left", "right");
                    y = orient(parent.y, y, position.get(1), "bottom", "top");
                    z = orient(parent.z, z, position.get(2), "front", "back");
                }
            }
            parts.add(
                    new Part(
                            text(row, "label"),
                            shape,
                            shape.equals("cut") ? "stone" : material(text(row, "material")),
                            x,
                            y,
                            z));
        }
        var solids = parts.stream().filter(part -> !part.shape.equals("cut")).toList();
        if (solids.isEmpty()) throw bad("A build needs a visible solid");
        int w = extent(solids, Part::x), h = extent(solids, Part::y), d = extent(solids, Part::z);
        double scale = Math.min(1, 24.0 / Math.max(w, Math.max(h, d)));
        return fit(
                text(value, "name"),
                parts,
                hints.resolve(
                        new BuildSize(
                                Math.max(1, (int) Math.round(w * scale)),
                                Math.max(1, (int) Math.round(h * scale)),
                                Math.max(1, (int) Math.round(d * scale)))));
    }

    private static Range orient(
            Range parent, Range placed, String direction, String near, String far) {
        int n = placed.hi() - placed.lo() + 1;
        if (!direction.equals(near) && !direction.equals(far)) return placed;
        boolean low = direction.equals(near);
        // Keep intentional exterior attachments. Larger pieces should extend toward their named
        // side.
        if (low && placed.hi() < parent.lo() || !low && placed.lo() > parent.hi()) return placed;
        boolean overhang = n > parent.hi() - parent.lo() + 1;
        int start =
                low
                        ? (overhang ? parent.lo() - n + 1 : parent.lo())
                        : (overhang ? parent.hi() : parent.hi() - n + 1);
        return new Range(start, start + n - 1);
    }

    private static Range attach(
            Range parent,
            int length,
            String pos,
            String low,
            String high,
            String before,
            String after) {
        int start;
        if (pos.equals("center")) start = Math.floorDiv(parent.lo() + parent.hi() - length + 1, 2);
        else if (pos.equals(low)) start = parent.lo();
        else if (pos.equals(high)) start = parent.hi() - length + 1;
        else if (pos.equals(before)) start = parent.lo() - length;
        else if (pos.equals(after)) start = parent.hi() + 1;
        else throw bad("Unknown attachment " + pos);
        return new Range(start, start + length - 1);
    }

    private static int thin(int size, int bound) {
        return Math.min(size, Math.max(1, Math.round(bound * .20f)));
    }

    private static int span(String value, int total) {
        double fraction =
                switch (value.toLowerCase(java.util.Locale.ROOT)) {
                    case "thin", "one", "single" -> 0;
                    case "quarter", "small", "narrow" -> .25;
                    case "third" -> 1.0 / 3;
                    case "half", "medium" -> .5;
                    case "most", "large", "three_quarters" -> .75;
                    case "full", "all", "whole" -> 1;
                    default -> {
                        try {
                            int n = Integer.parseInt(value);
                            yield Math.clamp(n, 1, total) / (double) total;
                        } catch (NumberFormatException e) {
                            throw bad("Unknown fraction " + value);
                        }
                    }
                };
        return Math.max(1, (int) Math.round(total * fraction));
    }

    private static Range snap(String placement, int total, int length, String near, String far) {
        String where = placement.toLowerCase(java.util.Locale.ROOT).replace("_edge", "");
        int start;
        if (where.equals(near)) start = 0;
        else if (where.equals(far)) start = total - length;
        else if (List.of("middle", "center", "centre").contains(where))
            start = (total - length) / 2;
        else throw bad("Expected " + near + ", middle, or " + far + "; got " + placement);
        return new Range(start, start + length - 1);
    }

    private static int extent(List<Part> parts, java.util.function.Function<Part, Range> axis) {
        int lo = Integer.MAX_VALUE, hi = Integer.MIN_VALUE;
        for (var part : parts) {
            var range = axis.apply(part);
            lo = Math.min(lo, range.lo());
            hi = Math.max(hi, range.hi());
        }
        return hi - lo + 1;
    }

    private static BuildScene fit(String name, List<Part> parts, BuildSize size) {
        var solids = parts.stream().filter(p -> !p.shape.equals("cut")).toList();
        if (solids.isEmpty()) throw bad("No solid parts");
        int[] lo = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE},
                hi = {Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
        for (Part p : solids) {
            var ranges = List.of(p.x, p.y, p.z);
            for (int i = 0; i < 3; i++) {
                lo[i] = Math.min(lo[i], ranges.get(i).lo());
                hi[i] = Math.max(hi[i], ranges.get(i).hi());
            }
        }
        int[] lengths =
                size == null
                        ? IntStream.range(0, 3).map(i -> Math.min(24, hi[i] - lo[i] + 1)).toArray()
                        : new int[] {size.width(), size.height(), size.depth()};
        var scaled = new ArrayList<Part>();
        for (Part p : parts) {
            var ranges = List.of(p.x, p.y, p.z);
            var s = new Range[3];
            boolean outside = false;
            for (int i = 0; i < 3; i++) {
                var r = ranges.get(i);
                if (r.hi() < lo[i] || r.lo() > hi[i]) {
                    outside = true;
                    break;
                }
                s[i] =
                        new Range(Math.clamp(r.a, lo[i], hi[i]), Math.clamp(r.b, lo[i], hi[i]))
                                .fit(lo[i], hi[i], lengths[i]);
            }
            if (!outside) scaled.add(new Part(p.label, p.shape, p.material, s[0], s[1], s[2], p.stencil));
        }
        return new BuildScene(name, scaled);
    }

    static BuildScene restore(JsonObject p) {
        if (!p.keySet().equals(Set.of("version", "name", "parts"))
                || integer(p.get("version"), 2, 2) != 2) throw bad("Invalid scene");
        var scene = new BuildScene(text(p, "name"), parts(p));
        for (var part : scene.parts)
            for (var r : List.of(part.x, part.y, part.z))
                if (r.lo() < 0 || r.hi() >= 24) throw bad("Stored geometry outside build area");
        return scene;
    }

    static BuildScene from(StructureBlueprint previous) {
        var p = JsonParser.parseString(previous.json()).getAsJsonObject();
        if (p.get("version").getAsInt() == 2) return restore(p);
        var out = new ArrayList<Part>();
        for (var el : p.getAsJsonArray("operations")) {
            var op = el.getAsJsonObject();
            var a = op.getAsJsonArray("from");
            var b = op.getAsJsonArray("to");
            Range[] r = new Range[3];
            for (int i = 0; i < 3; i++) r[i] = new Range(a.get(i).getAsInt(), b.get(i).getAsInt());
            boolean cut = op.get("op").getAsString().equals("carve");
            String mat = cut ? "stone" : op.get("block").getAsString();
            out.add(new Part(mat + " " + out.size(), cut ? "cut" : "box", mat, r[0], r[1], r[2]));
        }
        return new BuildScene(previous.name(), out);
    }

    /** Exact palette swaps never require redrawing the unchanged geometry. */
    BuildScene explicitRecolor(String instruction) {
        String[] sentences =
                instruction
                        .strip()
                        .toLowerCase(java.util.Locale.ROOT)
                        .replace('_', ' ')
                        .split("[.!?]+\\s*");
        if (sentences.length == 0
                || sentences.length > 2
                || (sentences.length == 2
                        && !sentences[1].matches(
                                "(keep|preserve|leave|сохрани|оставь|остальное)\\b.*")))
            return null;
        var command =
                java.util.regex.Pattern.compile(
                                "^(?:please"
                                    + " )?(?:replace|recolor|change|swap|замени|перекрась|измени)\\s+(.+?)\\s+(?:with|to|into|на|в)\\s+(.+)$")
                        .matcher(sentences[0]);
        if (!command.matches()) return null;
        String lhs =
                command.group(1).replaceFirst("^(?:only |all |each |every )?(?:the )?", "").strip();
        String rhs = command.group(2).strip();
        String target = rhs.replace(' ', '_');
        if (!StructureBlueprint.MATERIALS.contains(target)) return null;
        for (String old : StructureBlueprint.MATERIALS) {
            String words = old.replace('_', ' ');
            if (!(lhs.equals(words) || lhs.startsWith(words + " "))) continue;
            String label = lhs.substring(words.length()).strip();
            if (label.isEmpty() || label.matches("[a-z]+(?: [a-z]+)?")) {
                var result = new ArrayList<Part>();
                boolean changed = false;
                for (var p : parts) {
                    if (!p.shape.equals("cut")
                            && p.material.equals(old)
                            && (label.isEmpty()
                                    || p.label
                                            .toLowerCase(java.util.Locale.ROOT)
                                            .contains(label))) {
                        result.add(p.recolor(target));
                        changed = true;
                    } else result.add(p);
                }
                if (changed && !old.equals(target)) return new BuildScene(name, result);
            }
        }
        return null;
    }

    Map<BlockPos, String> protectedBlocks(Set<Integer> editable) {
        var kept = new HashMap<BlockPos, String>();
        for (int i = 0; i < parts.size(); i++) {
            var part = parts.get(i);
            if (part.shape.equals("cut") || !editable.contains(i)) part.draw(kept);
            else {
                var painted = new HashMap<BlockPos, String>();
                part.draw(painted);
                kept.keySet().removeAll(painted.keySet());
            }
        }
        return kept;
    }

    Set<BlockPos> protectedOpenings(Set<Integer> editable, Map<BlockPos, String> occupied) {
        var air = new java.util.HashSet<BlockPos>();
        for (int i = 0; i < parts.size(); i++) {
            var p = parts.get(i);
            if (editable.contains(i) || !p.shape.equals("cut")) continue;
            for (var pos :
                    BlockPos.iterate(p.x.lo(), p.y.lo(), p.z.lo(), p.x.hi(), p.y.hi(), p.z.hi()))
                if (!occupied.containsKey(pos)) air.add(pos.toImmutable());
        }
        return air;
    }

    String indexedDescription() {
        var text =
                new StringBuilder("Name: ")
                        .append(name)
                        .append("\nExisting parts, with exact zero-based index:\n");
        for (int i = 0; i < parts.size(); i++) {
            var summary = parts.get(i).json();
            summary.remove("stencil");
            text.append(i).append(": ").append(summary).append('\n');
        }
        return text.toString();
    }

    String json() {
        return GSON.toJson(
                fields(
                        "version",
                        2,
                        "name",
                        name,
                        "parts",
                        parts.stream().map(Part::json).toList()));
    }

    BuildScene edit(JsonObject patch, BuildSize size) {
        var changes = patch.getAsJsonArray("changes");
        if (changes == null || changes.size() > 48) throw bad("Invalid change list");
        var result = new ArrayList<>(parts);
        for (var e : changes) {
            var c = e.getAsJsonObject();
            String op = text(c, "op");
            if (op.equals("add")) {
                result.add(Part.read(c.getAsJsonObject("part")));
                continue;
            }
            int i = integer(c.get("index"), 0, parts.size() - 1);
            Part old = result.get(i);
            if (old == null) throw bad("Already removed this part");
            result.set(
                    i,
                    switch (op) {
                        case "recolor" -> {
                            String m = text(c, "material");
                            if (!StructureBlueprint.MATERIALS.contains(m))
                                throw bad("Unknown material");
                            yield old.recolor(m);
                        }
                        case "replace" -> Part.read(c.getAsJsonObject("part"));
                        case "remove" -> null;
                        default -> throw bad("Unknown edit operation");
                    });
        }
        result.removeIf(java.util.Objects::isNull);
        if (result.isEmpty() || result.size() > MAX_PARTS)
            throw bad("Invalid part count after edit");
        if (size == null
                && result.stream()
                        .flatMap(p -> java.util.stream.Stream.of(p.x, p.y, p.z))
                        .allMatch(r -> r.lo() >= 0 && r.hi() < 24))
            return new BuildScene(name, result);
        return fit(name, result, size);
    }

    /**
     * Geometry-only feedback for a redesign. It never uses the player's subject as a lookup key.
     */
    record GeometryReview(int penalty, List<String> warnings) {}

    GeometryReview review(StructureBlueprint blueprint) {
        int penalty = 0;
        var warnings = new ArrayList<String>();
        var blocks = blueprint.blockIds();
        BuildSize bounds = BuildSize.measured(blocks.keySet());
        if (parts.size() > 2
                && blocks.size() >= 0.94 * bounds.width() * bounds.height() * bounds.depth())
            warnings.add(
                    "The whole object is nearly a solid box. Make the visible parts project outside"
                            + " each other; preserve the intended empty space.");
        if (parts.size() > 2
                && (bounds.width() == 1 || bounds.height() == 1 || bounds.depth() == 1))
            warnings.add(
                    "All parts collapsed into a single layer. Check that height, width and depth"
                            + " express the requested silhouette.");
        penalty += 4 * warnings.size();
        var exposed = new java.util.HashSet<BlockPos>();
        for (var pos : blocks.keySet()) {
            for (var direction : net.minecraft.util.math.Direction.values()) {
                if (!blocks.containsKey(pos.offset(direction))) {
                    exposed.add(pos);
                    break;
                }
            }
        }
        var remaining = new java.util.HashSet<>(blocks.keySet());
        var queue = new java.util.ArrayDeque<BlockPos>();
        int largest = 0, groups = 0;
        while (!remaining.isEmpty()) {
            var start = remaining.iterator().next();
            remaining.remove(start);
            queue.add(start);
            groups++;
            int count = 0;
            while (!queue.isEmpty()) {
                var cell = queue.removeFirst();
                count++;
                for (var direction : net.minecraft.util.math.Direction.values()) {
                    var next = cell.offset(direction);
                    if (remaining.remove(next)) queue.addLast(next);
                }
            }
            largest = Math.max(largest, count);
        }
        if (largest < blocks.size() * .96)
            warnings.add(
                    "The geometry splits into "
                            + groups
                            + " disconnected groups. Join intended attachments edge to edge, unless"
                            + " separation is explicitly requested.");
        if (largest < blocks.size() * .96) penalty += 3;
        var owned = new java.util.HashSet<BlockPos>();
        var hidden = new ArrayList<String>();
        for (int i = parts.size() - 1; i >= 0; i--) {
            Part p = parts.get(i);
            if (p.shape.equals("cut")) continue;
            var volume = new HashMap<BlockPos, String>();
            p.draw(volume);
            boolean visible =
                    volume.keySet().stream()
                            .anyMatch(pos -> exposed.contains(pos) && !owned.contains(pos));
            if (!visible) hidden.add(p.label);
            owned.addAll(volume.keySet());
        }
        if (!hidden.isEmpty())
            warnings.add(
                    "These named parts are completely hidden behind or overwritten by other parts: "
                            + String.join(", ", hidden)
                            + ". Separate their volumes.");
        return new GeometryReview(penalty + (hidden.isEmpty() ? 0 : 1), List.copyOf(warnings));
    }

    StructureBlueprint blueprint() {
        var blocks = new HashMap<BlockPos, String>();
        int visits = 0;
        for (var part : parts) {
            visits +=
                    (part.x.hi() - part.x.lo() + 1)
                            * (part.y.hi() - part.y.lo() + 1)
                            * (part.z.hi() - part.z.lo() + 1);
            if (visits > 262144) throw bad("Scene has too many overlapping volumes");
            part.draw(blocks);
        }
        if (blocks.isEmpty() || blocks.size() > StructureBlueprint.MAX_BLOCKS)
            throw bad("Expected 1 to 4096 occupied blocks");
        String serialized = json();
        if (serialized.length() > StructureBlueprint.MAX_JSON_LENGTH)
            throw bad("Scene description exceeds the save limit");
        return new StructureBlueprint(name, serialized, blocks);
    }
}
