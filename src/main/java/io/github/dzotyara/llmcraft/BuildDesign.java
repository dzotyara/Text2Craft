package io.github.dzotyara.llmcraft;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Vocabulary for whole structures. The model picks a design and palette; all geometry is lowered to
 * the same validated, editable v1 boxes as free-form generation.
 */
enum BuildDesign {
    DRAGON(
            "dragons?|дракон[а-яё]*",
            new BuildSize(21, 13, 23),
            new BuildSize(13, 8, 15),
            "spread,swept",
            "scales, wing membranes, horns and claws"),
    HOUSE(
            "houses?|cabins?|cottages?|дом(?:ик)?(?:а|ик|ом)?|изб[а-яё]*|коттедж[а-яё]*",
            new BuildSize(9, 7, 9),
            new BuildSize(5, 4, 4),
            "pitched,flat",
            "walls, roof, windows (normally glass)"),
    ARCH(
            "arch(?:es)?|gateways?|gates?|ар(?:ка|ку|ки|кой)|ворот[а-яё]*",
            new BuildSize(7, 6, 3),
            new BuildSize(3, 3, 1),
            "arched,square",
            "side pillars, overhead lintel, center keystone"),
    STAIRS(
            "stairs?|staircases?|steps|лестниц[а-яё]*|ступен[а-яё]*",
            new BuildSize(5, 5, 6),
            new BuildSize(1, 2, 2),
            "straight,landing",
            "steps, steps, steps"),
    BOAT(
            "sailboats?|sailing boat|парусник[а-яё]*",
            new BuildSize(9, 12, 17),
            new BuildSize(5, 7, 8),
            "square,lateen",
            "hull, sail (normally white), mast"),
    TREE(
            "trees?|oak tree|дерев[оау]|дуб(?:ок|а)?",
            new BuildSize(11, 13, 11),
            new BuildSize(5, 6, 5),
            "rounded,spreading",
            "trunk, leaves (normally green), branches");

    private static final Pattern OTHER_SUBJECT =
            Pattern.compile(
                    "(?iuU)^(?:custom|свободно)\\s*:|\\b(?:without|beside|next to|in front"
                        + " of|shaped like|next to a|depicting|без|рядом с|в виде|на"
                        + " фоне|внутри)\\b"
                        + "|\\b(?:egg|head|skull|logo|painting|emblem|spiral|balcony|castle|"
                        + "яйцо|голов[ау]|череп|замок|балкон[а-яё]*|винтов[а-яё]*|эмблем[ау]|герб)\\b");
    private static final Pattern DETAIL_PREFIX =
            Pattern.compile(
                    "(?iuU)\\b(with|beside|behind|around|containing|featuring|с|около|вокруг)\\b");
    private static final Pattern SIZE_WORDS =
            Pattern.compile(
                    "(?iuU)[0-9]|\\b(?:one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve)\\b"
                        + ".{0,14}\\b(?:blocks?|wide|high|tall|deep|by)\\b");
    private static final Gson GSON = new Gson();
    private final Pattern noun;
    private final BuildSize defaultSize;
    private final BuildSize minimum;
    private final List<String> styles;
    private final String materials;

    BuildDesign(
            String words,
            BuildSize defaultSize,
            BuildSize minimum,
            String styles,
            String materials) {
        this.noun = Pattern.compile("(?iuU)(?<![\\p{L}\\p{N}])(?:" + words + ")(?![\\p{L}\\p{N}])");
        this.defaultSize = defaultSize;
        this.minimum = minimum;
        this.styles = List.of(styles.split(","));
        this.materials = materials;
    }

    static BuildDesign mentioned(String prompt) {
        if (OTHER_SUBJECT.matcher(prompt.strip()).find()) return null;
        BuildDesign match = null;
        for (BuildDesign design : values()) {
            var found = design.noun.matcher(prompt);
            if (found.find()) {
                String prefix = prompt.substring(0, found.start());
                if (DETAIL_PREFIX.matcher(prefix).find()) return null;
                if (match != null)
                    return null; // Compound scenes use the unrestricted box designer.
                match = design;
            }
        }
        return match;
    }

    boolean fits(BuildSize size) {
        return size.width() >= minimum.width()
                && size.height() >= minimum.height()
                && size.depth() >= minimum.depth()
                && (this != STAIRS || size.depth() >= size.height());
    }

    boolean asksForSize(String prompt) {
        return SIZE_WORDS.matcher(prompt).find();
    }

    String instructions(boolean inferSize) {
        return "Design a Minecraft "
                + name()
                + " for the player's request (English or Russian). "
                + "Choose colors and proportions for the requested whole subject. "
                + "Pick the style and three Minecraft materials in this order: "
                + materials
                + ". Honor explicit colors and materials. Reuse a material for undecorated parts. "
                + (inferSize
                        ? "Read the required total width (x), height (y), depth (z) from the"
                              + " prompt. For unspecified axes use "
                                + defaultSize
                                + " respectively. "
                        : "")
                + "Give the design a short name.";
    }

    JsonObject schema(boolean inferSize, String prompt) {
        var fields = new LinkedHashMap<String, Object>();
        fields.put("style", Map.of("enum", stylesFor(prompt)));
        var palette = DesignPalette.forPrompt(prompt, this);
        fields.put("body", Map.of("enum", palette.body()));
        fields.put("secondary", Map.of("enum", palette.secondary()));
        fields.put("accent", Map.of("enum", palette.accent()));
        if (inferSize) {
            for (String axis : List.of("width", "height", "depth"))
                fields.put(
                        axis,
                        Map.of(
                                "type",
                                "integer",
                                "minimum",
                                1,
                                "maximum",
                                StructureBlueprint.MAX_SIDE));
        }
        fields.put("name", Map.of("type", "string", "minLength", 1, "maxLength", 48));
        return GSON.toJsonTree(
                        Map.of(
                                "type",
                                "object",
                                "properties",
                                fields,
                                "required",
                                List.copyOf(fields.keySet()),
                                "additionalProperties",
                                false))
                .getAsJsonObject();
    }

    private List<String> stylesFor(String prompt) {
        String text = prompt.toLowerCase(java.util.Locale.ROOT);
        if (this == HOUSE) {
            if (text.contains("pitched") || text.contains("gabl") || text.contains("двускат"))
                return List.of("pitched");
            if ((text.contains("flat") && text.contains("roof")) || text.contains("плоск"))
                return List.of("flat");
        }
        if (this == DRAGON) {
            if (text.contains("расправ")
                    || text.contains("spread")
                    || text.contains("outstretched")) return List.of("spread");
            if (text.contains("swept") || text.contains("назад")) return List.of("swept");
        }
        return styles;
    }

    StructureBlueprint compile(String response, BuildSize requested, boolean inferSize) {
        try {
            var p = JsonParser.parseString(response).getAsJsonObject();
            String style = p.get("style").getAsString();
            if (!styles.contains(style))
                throw new IllegalArgumentException("Invalid design style.");
            BuildSize size =
                    requested != null
                            ? requested
                            : inferSize
                                    ? new BuildSize(
                                            axis(p, "width"), axis(p, "height"), axis(p, "depth"))
                                    : defaultSize;
            if (!fits(size)) return null;
            var boxes =
                    new Boxes(
                            size,
                            p.get("body").getAsString(),
                            p.get("secondary").getAsString(),
                            p.get("accent").getAsString());
            switch (this) {
                case DRAGON -> boxes.dragon(style.equals("swept"));
                case HOUSE -> boxes.house(style.equals("pitched"));
                case ARCH -> boxes.arch(style.equals("arched"));
                case STAIRS -> boxes.stairs(style.equals("landing"));
                case BOAT -> boxes.boat(style.equals("lateen"));
                case TREE -> boxes.tree(style.equals("spreading"));
            }
            var result =
                    StructureBlueprint.parse(
                            GSON.toJson(
                                    Map.of(
                                            "version",
                                            1,
                                            "name",
                                            p.get("name").getAsString(),
                                            "operations",
                                            boxes.operations)));
            size.check(result.blockIds().keySet());
            return result;
        } catch (RuntimeException e) {
            throw new IllegalArgumentException(
                    "Invalid " + name() + " design: " + e.getMessage(), e);
        }
    }

    private static int axis(JsonObject plan, String key) {
        int n = plan.get(key).getAsBigDecimal().intValueExact();
        if (n < 1 || n > StructureBlueprint.MAX_SIDE)
            throw new IllegalArgumentException("Invalid dimension");
        return n;
    }

    private static final class Boxes {
        final int w, h, d;
        final String body, secondary, accent;
        final List<Map<String, Object>> operations = new ArrayList<>();

        Boxes(BuildSize size, String body, String secondary, String accent) {
            this.w = size.width();
            this.h = size.height();
            this.d = size.depth();
            for (String id : List.of(body, secondary, accent))
                if (!StructureBlueprint.MATERIALS.contains(id))
                    throw new IllegalArgumentException("Invalid material");
            this.body = body;
            this.secondary = secondary;
            this.accent = accent;
        }

        void box(String mat, int x, int y, int z, int x2, int y2, int z2) {
            if (x > x2 || y > y2 || z > z2) return;
            var from = List.of(x, y, z);
            var to = List.of(x2, y2, z2);
            operations.add(
                    mat == null
                            ? Map.of("op", "carve", "from", from, "to", to)
                            : Map.of("op", "fill", "block", mat, "from", from, "to", to));
        }

        // Map a reference skeleton onto both endpoints of the requested bounding box.
        int start(int v, int extent, int target) {
            return v * target / extent;
        }

        int end(int v, int extent, int target) {
            return Math.max(start(v, extent, target), start(v + 1, extent, target) - 1);
        }

        void dragonBox(String mat, int x, int y, int z, int x2, int y2, int z2) {
            box(
                    mat,
                    start(x, 21, w),
                    start(y, 13, h),
                    start(z, 23, d),
                    end(x2, 21, w),
                    end(y2, 13, h),
                    end(z2, 23, d));
        }

        void pair(String mat, int x, int y, int z, int x2, int y2, int z2) {
            dragonBox(mat, x, y, z, x2, y2, z2);
            dragonBox(mat, 20 - x2, y, z, 20 - x, y2, z2);
        }

        void dragon(boolean swept) {
            dragonBox(body, 8, 3, 8, 12, 6, 15); // ribcage and hips
            dragonBox(body, 7, 4, 8, 13, 7, 11);
            dragonBox(body, 9, 5, 6, 11, 8, 9); // rising neck
            dragonBox(body, 9, 7, 4, 11, 9, 7);
            dragonBox(body, 8, 8, 2, 12, 10, 5); // brow and projecting muzzle
            dragonBox(body, 9, 8, 0, 11, 9, 2);
            pair(accent, 8, 9, 2, 8, 9, 2); // eyes
            pair(accent, 8, 10, 4, 8, 11, 5);
            pair(accent, 8, 11, 5, 8, 12, 6); // swept horns
            for (int z : new int[] {8, 14}) {
                pair(body, 7, 1, z, 8, 4, z + 1);
                pair(body, 7, 0, z - 1, 8, 1, z);
                pair(accent, 7, 0, z - 2, 7, 0, z - 1);
            }
            dragonBox(body, 9, 4, 15, 11, 5, 17);
            dragonBox(body, 10, 4, 17, 12, 5, 19);
            dragonBox(body, 12, 5, 19, 14, 6, 20);
            dragonBox(body, 14, 6, 20, 15, 6, 21);
            dragonBox(accent, 15, 6, 21, 15, 7, 22);
            for (int z = 7; z <= 15; z += 2) {
                int ridge = z <= 11 ? 7 : 6;
                dragonBox(accent, 10, ridge, z, 10, ridge + 1, z);
            }
            int[] heights = {6, 7, 8, 9, 10, 10, 10, 9};
            int[] leading = {8, 7, 6, 5, 4, 5, 6, 8};
            int[] trailing = {13, 15, 14, 12, 15, 13, 11, 8};
            for (int i = 0; i < heights.length; i++) {
                int x = 7 - i, y = heights[i], shift = swept ? i / 2 : 0;
                int front = leading[i] + shift, rear = trailing[i] + shift;
                pair(secondary, x, y, front, x, y, rear);
                int previousY = i == 0 ? y : heights[i - 1];
                int previousZ = i == 0 ? front : leading[i - 1] + (swept ? (i - 1) / 2 : 0);
                pair(
                        body,
                        x,
                        Math.min(previousY, y),
                        Math.min(previousZ, front),
                        x,
                        Math.max(previousY, y),
                        Math.max(previousZ, front));
                if (i == 1 || i == 4) pair(body, x, y, rear - 1, x, y, rear);
            }
        }

        void house(boolean pitched) {
            int roofHeight =
                    pitched ? Math.min((w - 1) / 2, Math.min(h - 4, Math.max(1, h / 3))) : 0;
            int eave = h - 1 - roofHeight, mid = w / 2;
            box(body, 0, 0, 0, w - 1, 0, d - 1);
            box(body, 0, 1, 0, w - 1, eave - 1, 0);
            box(body, 0, 1, d - 1, w - 1, eave - 1, d - 1);
            for (int x : new int[] {0, w - 1}) {
                box(body, x, 1, 1, x, eave - 1, d - 2);
                box(
                        accent,
                        x,
                        Math.min(2, eave - 1),
                        d / 3,
                        x,
                        Math.min(3, eave - 1),
                        d - 1 - d / 3);
            }
            box(null, mid, 1, 0, mid, 2, 0);
            for (int level = 0; level <= roofHeight; level++) {
                int inset = roofHeight == 0 ? 0 : level * ((w - 1) / 2) / roofHeight;
                box(secondary, inset, eave + level, 0, w - 1 - inset, eave + level, d - 1);
            }
        }

        void arch(boolean curved) {
            int side = Math.max(1, w / 5);
            box(body, 0, 0, 0, side - 1, h - 1, d - 1);
            box(body, w - side, 0, 0, w - 1, h - 1, d - 1);
            box(secondary, 0, h - 1, 0, w - 1, h - 1, d - 1);
            if (curved && w >= 5 && h >= 4) {
                box(body, side, h - 2, 0, side, h - 2, d - 1);
                box(body, w - 1 - side, h - 2, 0, w - 1 - side, h - 2, d - 1);
            }
            box(accent, (w - 1) / 2, h - 1, 0, (w - 1) / 2, h - 1, 0);
        }

        void stairs(boolean landing) {
            int run = landing ? Math.max(h, d - 1) : d;
            for (int z = 0; z < d; z++)
                box(body, 0, 0, z, w - 1, Math.min(h - 1, z * (h - 1) / (run - 1)), z);
        }

        void boat(boolean lateen) {
            int mid = w / 2, mast = d / 2, deck = Math.max(2, h / 4);
            for (int z = 0; z < d; z++) {
                int toEnd = Math.min(z, d - 1 - z);
                int inset = Math.max(0, mid - toEnd);
                int low = Math.min(mid, inset + 1);
                box(body, low, 0, z, Math.max(low, w - 1 - low), deck - 1, z);
                box(body, inset, deck - 1, z, Math.max(inset, w - 1 - inset), deck - 1, z);
            }
            box(accent, mid, deck - 1, mast, mid, h - 1, mast);
            for (int y = deck + 1; y < h - 1; y++) {
                int t = y - deck - 1, span = h - deck - 2;
                int inset =
                        lateen
                                ? t * (w - 2) / Math.max(1, span - 1)
                                : t * (w / 4) / Math.max(1, span - 1);
                box(secondary, lateen ? 0 : inset, y, mast, w - 1 - inset, y, mast);
            }
        }

        void tree(boolean spreading) {
            int cx = (w - 1) / 2, cz = (d - 1) / 2, crown = h / 2;
            box(body, cx, 0, cz, Math.min(cx + 1, w - 1), h - 2, Math.min(cz + 1, d - 1));
            box(accent, 1, crown, cz, w - 2, crown, cz);
            box(accent, cx, crown, 1, cx, crown, d - 2);
            for (int y = crown; y < h; y++) {
                int layer = y - crown;
                int inset =
                        y == h - 1
                                ? Math.max(1, Math.min(w, d) / 4)
                                : layer == 0 && !spreading ? 1 : 0;
                int cut = Math.max(1, Math.min(w, d) / 4);
                box(
                        secondary,
                        inset,
                        y,
                        Math.max(cut, inset),
                        w - 1 - inset,
                        y,
                        d - 1 - Math.max(cut, inset));
                box(
                        secondary,
                        Math.max(cut, inset),
                        y,
                        inset,
                        w - 1 - Math.max(cut, inset),
                        y,
                        d - 1 - inset);
            }
        }
    }
}
