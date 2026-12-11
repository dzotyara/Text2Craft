package io.github.dzotyara.llmcraft;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Defines the rubric once, then inspects each version independently with identical questions. */
final class DetailReview {
    record Criterion(String detail, Set<Integer> parts) {}

    record Plan(List<Criterion> criteria, Set<Integer> editable, boolean mapped) {}

    record Mark(int grade, String evidence) {}

    static final String PLAN =
            """
            Convert the player request into independent visual acceptance criteria. Separate EACH explicit count, color/material, opening, placement, relative size, and shape. For a bare subject supply the few defining features by which a stranger could identify its silhouette. Do not invent extra requirements about colors or building style. Each item must specify one expected, visible state that could be false. Do not ask open-ended questions such as what color something is, do not repeat the name of the subject as a test, and do not demand an unstated material. For an unspecified style or color, omit it. Write short concrete checks, normally 3 to 7, in the player's language. This checklist describes the request before any drawing is inspected.
            """;
    static final String MAP =
            """
            Link the supplied checklist to zero-based indices of relevant parts in the described voxel scene. An existing part label is only a hint for choosing indices, never evidence that a detail is visible. Use [] for a new missing detail. Preserve the order of the numbered checklist. For an edit, editable lists ONLY components that must be modified to satisfy the player's change; pure additions normally require no prior indices. For an edit also list specific, unrelated visible features or relationships from the supplied reference that should survive. If this is a new build, preservation is already handled by scoring the original checklist and the preserve array must be empty.
            """;
    static final String ASSESS =
            """
            Judge this SINGLE visual requirement on the one attached sheet. All four views show the SAME voxel sculpture. Inspect the pixels independently of what the question hopes to find. Start with a short concrete observation about a particular view; then classify as missing, partial or clear. Distinguish the requested number of separate parts from one part visible in several views. A matching color alone does not establish a requested object. If a distinct attachment, opening or count cannot be identified, use missing or partial. Treat gaps as air only if the background is visible through them. Use clear only with positive pixel evidence for the entire criterion.
            """;
    private static final Gson JSON = new Gson();

    private static Map<String, Object> obj(Map<String, ?> p) {
        return Map.of(
                "type",
                "object",
                "properties",
                p,
                "required",
                List.copyOf(p.keySet()),
                "additionalProperties",
                false);
    }

    private static Map<String, Object> arr(Object item, int min, int max) {
        return Map.of("type", "array", "items", item, "minItems", min, "maxItems", max);
    }

    private static Map<String, Object> number(int lo, int hi) {
        return Map.of("type", "integer", "minimum", lo, "maximum", hi);
    }

    private static Map<String, Object> words(int max) {
        return Map.of("type", "string", "minLength", 1, "maxLength", max);
    }

    static Plan plan(
            ModelProvider planner,
            ModelProvider vision,
            String prompt,
            BuildScene scene,
            boolean editing,
            String source)
            throws IOException, InterruptedException {
        var listSchema =
                JSON.toJsonTree(obj(Map.of("criteria", arr(words(150), 1, 24)))).getAsJsonObject();
        var questions =
                JsonParser.parseString(
                                planner.visualChat(prompt, PLAN, listSchema, 1050, List.of()))
                        .getAsJsonObject()
                        .getAsJsonArray("criteria");
        if (questions.isEmpty() || questions.size() > 24)
            throw new IOException("Invalid feature count");
        var details = new ArrayList<String>();
        var distinct = new HashSet<String>();
        for (var q : questions) {
            String detail = q.getAsString().strip();
            if (detail.isBlank() || !distinct.add(detail.toLowerCase(java.util.Locale.ROOT)))
                throw new IOException("Invalid feature list");
            details.add(detail);
        }
        int n = scene.parts.size();
        var ids = arr(number(0, n - 1), 0, Math.min(n, 12));
        var schema =
                JSON.toJsonTree(
                                obj(
                                        Map.of(
                                                "links",
                                                arr(ids, details.size(), details.size()),
                                                "editable",
                                                ids,
                                                "preserve",
                                                arr(
                                                        obj(
                                                                Map.of(
                                                                        "detail",
                                                                        words(150),
                                                                        "parts",
                                                                        ids)),
                                                        0,
                                                        editing ? 8 : 0))))
                        .getAsJsonObject();
        String request =
                (editing ? "Edit: " : "Build: ")
                        + prompt
                        + "\nNumbered checklist: "
                        + details
                        + "\n"
                        + scene.indexedDescription();
        try {
            JsonObject data =
                    JsonParser.parseString(
                                    (editing ? vision : planner)
                                            .visualChat(
                                                    request,
                                                    MAP,
                                                    schema,
                                                    1500,
                                                    editing ? List.of(source) : List.of()))
                            .getAsJsonObject();
            var links = data.getAsJsonArray("links");
            if (links.size() != details.size()) throw new IOException("Incomplete part mapping");
            var criteria = new ArrayList<Criterion>();
            for (int i = 0; i < details.size(); i++)
                criteria.add(
                        new Criterion(details.get(i), indices(links.get(i).getAsJsonArray(), n)));
            if (editing)
                for (var element : data.getAsJsonArray("preserve")) {
                    var c = element.getAsJsonObject();
                    String detail = c.get("detail").getAsString().strip();
                    if (!detail.isBlank()
                            && distinct.add(detail.toLowerCase(java.util.Locale.ROOT)))
                        criteria.add(new Criterion(detail, indices(c.getAsJsonArray("parts"), n)));
                }
            return new Plan(
                    List.copyOf(criteria), indices(data.getAsJsonArray("editable"), n), true);
        } catch (IOException | RuntimeException missingMapping) {
            // Assessment is independent of part assignment. No existing component is unlocked.
            return new Plan(
                    details.stream().map(question -> new Criterion(question, Set.of())).toList(),
                    Set.of(),
                    false);
        }
    }

    private static Set<Integer> indices(com.google.gson.JsonArray values, int n)
            throws IOException {
        var ids = new HashSet<Integer>();
        for (var e : values) {
            int i = e.getAsBigDecimal().intValueExact();
            if (i < 0 || i >= n) throw new IOException("Invalid component index");
            ids.add(i);
        }
        return Set.copyOf(ids);
    }

    static List<Mark> score(ModelProvider model, Plan plan, String image)
            throws IOException, InterruptedException {
        var grades = new ArrayList<Mark>();
        for (var criterion : plan.criteria)
            grades.add(observe(model, criterion.detail, ASSESS, List.of(image)));
        return List.copyOf(grades);
    }

    static final String ADDITION =
            "The first four-view sheet shows the whole edited structure. The second shows ONLY"
                + " newly placed blocks. Use their actual material counts and both images to check"
                + " that the new geometry itself realizes the requested addition at the requested"
                + " location. Existing features alone cannot satisfy an addition. Mark clear only"
                + " if the new material, recognizable shape, count and attachment match the"
                + " request.";

    static Mark observe(
            ModelProvider model, String criterion, String instructions, List<String> images)
            throws IOException, InterruptedException {
        var properties = new java.util.LinkedHashMap<String, Object>();
        properties.put("evidence", words(180));
        properties.put("grade", Map.of("enum", List.of("missing", "partial", "clear")));
        var schema = JSON.toJsonTree(obj(properties)).getAsJsonObject();
        try {
            var data =
                    JsonParser.parseString(
                                    model.visualChat(criterion, instructions, schema, 175, images))
                            .getAsJsonObject();
            String evidence = data.get("evidence").getAsString().strip();
            int grade =
                    List.of("missing", "partial", "clear").indexOf(data.get("grade").getAsString());
            if (grade >= 0 && !evidence.isBlank()) return new Mark(grade, evidence);
        } catch (RuntimeException invalid) {
            /* Handle malformed evidence without skipping the rest of the checklist. */
        }
        return new Mark(-1, "Reviewer returned an incomplete observation.");
    }

    static boolean improves(List<Mark> before, List<Mark> after) {
        if (before.size() != after.size()) return false;
        boolean gain = false;
        for (int i = 0; i < before.size(); i++) {
            if (before.get(i).grade < 0 || after.get(i).grade < 0) return false;
            int diff = after.get(i).grade - before.get(i).grade;
            if (diff < 0) return false;
            if (diff > 0) gain = true;
        }
        return gain;
    }

    static String describe(Plan plan, List<Mark> marks) {
        var s = new StringBuilder();
        for (int i = 0; i < marks.size(); i++) {
            var m = marks.get(i);
            s.append(m.grade < 0 ? "Unverified " : m.grade + "/2 ")
                    .append(plan.criteria.get(i).detail)
                    .append(" — ")
                    .append(m.evidence)
                    .append('\n');
        }
        return s.toString().strip();
    }

    static Set<Integer> repairable(Plan plan, List<Mark> marks) {
        var weak = new HashSet<Integer>();
        var strong = new HashSet<Integer>();
        for (int i = 0; i < marks.size(); i++)
            (marks.get(i).grade == 2 ? strong : weak).addAll(plan.criteria.get(i).parts);
        weak.removeAll(strong);
        return weak;
    }
}
