package io.github.dzotyara.llmcraft;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Smaller role-specific material lists keep a local model from ignoring explicit colors. */
record DesignPalette(List<String> body, List<String> secondary, List<String> accent) {
    private record Mention(int start, int end, String block) {}

    private record Alias(String block, Pattern words) {
        Alias(String block, String words) {
            this(
                    block,
                    Pattern.compile(
                            "(?iuU)(?<![\\p{L}\\p{N}])(?:" + words + ")(?![\\p{L}\\p{N}])"));
        }
    }

    private static final List<Alias> ALIASES = aliases();
    private static final Pattern DETAIL = Pattern.compile("(?iuU)\\b(with|с|со|under|под)\\b");
    private static final Pattern BODY =
            Pattern.compile("(?iuU)\\b(body|scales|walls|тел[а-яё]*|чешу[а-яё]*|стен[а-яё]*)\\b");

    private static List<Alias> aliases() {
        var aliases = new ArrayList<Alias>();
        for (String id : StructureBlueprint.MATERIALS) {
            aliases.add(new Alias(id, id.replace("_", "[ _]") + "s?"));
        }
        String[][] common = {
            {"stone_bricks", "каменн[а-яё]* кирпич[а-яё]*"},
            {"stone", "каменн[а-яё]*|камн[а-яё]*|камень"},
            {"sandstone", "песчаник[а-яё]*"},
            {"quartz_block", "quartz|кварц[а-яё]*"},
            {"oak_planks", "oak planks?|wooden|дубов[а-яё]* доск[а-яё]*|деревянн[а-яё]*"},
            {"birch_planks", "birch planks?|бер[её]зов[а-яё]* доск[а-яё]*"},
            {"spruce_planks", "spruce planks?|елов[а-яё]* доск[а-яё]*"},
            {"red_concrete", "red|красн[а-яё]*"},
            {"blue_concrete", "blue|син(?:ий|яя|ее|ие|их|им|его|ей|юю)"},
            {"green_concrete", "green|зел[её]н[а-яё]*"},
            {"black_concrete", "black|ч[её]рн[а-яё]*"},
            {"white_concrete", "white|бел[а-яё]*"},
            {"gold_block", "gold|золот[а-яё]*"},
            {"glass", "стекл[а-яё]*"},
            {"sea_lantern", "sea lanterns?|морск[а-яё]* фонар[а-яё]*"}
        };
        for (String[] row : common) aliases.add(new Alias(row[0], row[1]));
        return List.copyOf(aliases);
    }

    static DesignPalette forPrompt(String prompt, BuildDesign design) {
        var hits = new ArrayList<Mention>();
        for (var alias : ALIASES) {
            var match = alias.words.matcher(prompt);
            while (match.find()) hits.add(new Mention(match.start(), match.end(), alias.block));
        }
        hits.sort(
                Comparator.comparingInt(Mention::start)
                        .thenComparing(Comparator.comparingInt(Mention::end).reversed()));
        var named = new LinkedHashSet<String>();
        int lastEnd = -1;
        for (var hit : hits) {
            if (hit.start >= lastEnd) {
                named.add(hit.block);
                lastEnd = hit.end;
            }
        }
        List<String> requested = List.copyOf(named);
        var defaults =
                switch (design) {
                    case DRAGON ->
                            new DesignPalette(
                                    List.of("green_concrete", "blackstone", "red_concrete"),
                                    List.of(
                                            "deepslate_bricks",
                                            "gray_concrete",
                                            "purple_stained_glass"),
                                    List.of("gold_block", "smooth_quartz", "glowstone"));
                    case HOUSE ->
                            new DesignPalette(
                                    List.of("oak_planks", "birch_planks", "stone_bricks"),
                                    List.of("spruce_planks", "bricks", "dark_oak_planks"),
                                    List.of("glass", "white_stained_glass"));
                    case ARCH ->
                            new DesignPalette(
                                    List.of("stone_bricks", "sandstone", "quartz_block"),
                                    List.of("stone_bricks", "sandstone", "quartz_block"),
                                    List.of("sea_lantern", "glowstone", "stone_bricks"));
                    case STAIRS ->
                            new DesignPalette(
                                    List.of("stone", "oak_planks", "quartz_block"),
                                    List.of("stone"),
                                    List.of("stone"));
                    case BOAT ->
                            new DesignPalette(
                                    List.of("oak_planks", "spruce_planks", "dark_oak_planks"),
                                    List.of("white_wool", "white_concrete", "red_concrete"),
                                    List.of("oak_log", "spruce_log"));
                    case TREE ->
                            new DesignPalette(
                                    List.of("oak_log", "spruce_log"),
                                    List.of("green_concrete", "green_terracotta", "lime_concrete"),
                                    List.of("oak_log", "spruce_log"));
                };
        if (requested.isEmpty()) return defaults;
        // A green crown or white sail describes a detail. Keep a woody trunk/hull available.
        if (design == BuildDesign.TREE || design == BuildDesign.BOAT)
            return new DesignPalette(
                    defaults.body, merge(requested, defaults.secondary), defaults.accent);
        String lower = prompt.toLowerCase(Locale.ROOT);
        boolean detailFirst =
                DETAIL.matcher(prompt.substring(0, hits.getFirst().start())).find()
                        && !BODY.matcher(prompt).find();
        List<String> body = detailFirst ? defaults.body : List.of(requested.getFirst());
        if (design == BuildDesign.ARCH
                || design == BuildDesign.STAIRS
                || lower.contains("only")
                || lower.contains("только")) return new DesignPalette(body, requested, requested);
        var details = detailFirst ? requested : requested.subList(1, requested.size());
        var accent =
                design == BuildDesign.HOUSE && (lower.contains("window") || lower.contains("окн"))
                        ? defaults.accent
                        : merge(details, defaults.accent);
        return new DesignPalette(body, merge(details, defaults.secondary), accent);
    }

    private static List<String> merge(List<String> first, List<String> second) {
        var result = new LinkedHashSet<>(first);
        result.addAll(second);
        return List.copyOf(result);
    }
}
