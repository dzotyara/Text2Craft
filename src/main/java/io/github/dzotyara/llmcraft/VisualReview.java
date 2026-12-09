package io.github.dzotyara.llmcraft;

import com.google.gson.JsonParser;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

final class VisualReview {
    enum Status {
        MATCH("Visual check passed"),
        IMPROVED("Visual repair selected"),
        ORIGINAL("Original kept after visual check"),
        UNAVAILABLE("Draft ready · visual check unavailable"),
        FAILED("Draft kept · visual review incomplete");
        final String display;

        Status(String display) {
            this.display = display;
        }
    }

    record Result(
            StructureBlueprint initial,
            StructureBlueprint result,
            Status status,
            String critique,
            String comparison) {}

    private final ModelProvider selected;

    VisualReview(ModelProvider selected) {
        this.selected = selected;
    }

    Result inspect(String prompt, StructureBlueprint reference, StructureBlueprint draft)
            throws InterruptedException {
        return inspect(prompt, reference, draft, unused -> {}, selected.capabilities());
    }

    Result inspect(
            String prompt,
            StructureBlueprint reference,
            StructureBlueprint draft,
            Consumer<String> stage,
            java.util.Set<String> capabilities)
            throws InterruptedException {
        boolean edit = reference != null;
        var baseline = edit ? reference : draft;
        String before = "";
        try {
            if (edit) {
                var exact = BuildScene.from(reference).explicitRecolor(prompt);
                if (exact != null && exact.blueprint().blockIds().equals(draft.blockIds()))
                    return new Result(
                            baseline,
                            draft,
                            Status.IMPROVED,
                            "Explicit recolor verified voxel by voxel.",
                            "All other geometry and materials retained.");
            }
            var vision = selected;
            if (!capabilities.contains("vision")) {
                if (selected.model().equals(ModelProvider.LOCAL_MODEL)
                        || !ModelProvider.localModels(selected.endpoint())
                                .contains(ModelProvider.LOCAL_MODEL))
                    return new Result(
                            baseline,
                            baseline,
                            Status.UNAVAILABLE,
                            "Visual review unavailable.",
                            "");
                vision =
                        new ModelProvider(
                                selected.endpoint(),
                                ModelProvider.LOCAL_MODEL,
                                selected.seed(),
                                selected.recordReply());
                if (!vision.capabilities().contains("vision"))
                    return new Result(
                            baseline, baseline, Status.UNAVAILABLE, "No vision capability.", "");
            }
            stage.accept("Listing individual details…");
            String image = VoxelViews.encode(VoxelViews.sheet(baseline));
            var scene = BuildScene.from(baseline);
            var plan = DetailReview.plan(selected, vision, prompt, scene, edit, image);
            stage.accept("Checking " + plan.criteria().size() + " details…");
            var marks = DetailReview.score(vision, plan, image);
            before = DetailReview.describe(plan, marks);
            if ((edit && !plan.mapped()) || marks.stream().anyMatch(m -> m.grade() < 0))
                return new Result(
                        baseline,
                        baseline,
                        Status.FAILED,
                        before,
                        "Could not verify every detail or identify the editable parts.");
            String normalized = prompt.strip().toLowerCase(java.util.Locale.ROOT);
            boolean explicitAddition =
                    edit
                            && normalized.matches(
                                    "(?su)(?:please\\s+)?(?:add|добавь|добавить|добавьте)\\s+.+")
                            && (plan.editable().isEmpty()
                                    || normalized.contains("keep all existing blocks")
                                    || normalized.contains("сохрани все существующие блоки"));
            if (explicitAddition)
                before +=
                        "\n"
                                + "0/2 Requested addition — no new blocks have been placed in the"
                                + " parent yet.";
            if (!explicitAddition && marks.stream().allMatch(m -> m.grade() == 2))
                return new Result(
                        baseline, baseline, Status.MATCH, before, "All checklist items visible.");
            var editable =
                    explicitAddition
                            ? java.util.Set.<Integer>of()
                            : edit ? plan.editable() : DetailReview.repairable(plan, marks);
            var kept = scene.protectedBlocks(editable);
            var openings = scene.protectedOpenings(editable, baseline.blockIds());
            var hints = BuildSize.hints(prompt);
            String feedback = "";
            // Edits are checked against the parent before they can enter history. A rejected
            // proposal gets one targeted retry from the same parent with its protected voxels.
            for (int attempt = 0; attempt < 2; attempt++) {
                StructureBlueprint candidate;
                if (edit && attempt == 0) candidate = draft;
                else {
                    stage.accept("Repairing missing details…");
                    String task =
                            "Player request: "
                                    + prompt
                                    + "\nScores on the current render:\n"
                                    + before
                                    + "\n"
                                    + "Protect all clear details. Only these existing indices may"
                                    + " be modified: "
                                    + editable
                                    + ". New parts may be added. Patch the existing scene. Keep"
                                    + " original coordinates for all unrelated parts.\n"
                                    + scene.indexedDescription()
                                    + "\n"
                                    + feedback;
                    try {
                        var patch =
                                JsonParser.parseString(
                                                selected.visualChat(
                                                        task,
                                                        BuildScene.EDIT,
                                                        BuildScene.repairSchema(editable),
                                                        1800,
                                                        capabilities.contains("vision")
                                                                ? List.of(image)
                                                                : List.of()))
                                        .getAsJsonObject();
                        boolean allowed = patch.getAsJsonArray("changes").size() <= 4;
                        for (var change : patch.getAsJsonArray("changes")) {
                            var c = change.getAsJsonObject();
                            if (!"add".equals(c.get("op").getAsString())
                                    && !editable.contains(c.get("index").getAsInt()))
                                allowed = false;
                        }
                        if (!allowed) {
                            feedback =
                                    "Patch exceeded four operations or changed a protected"
                                            + " component.";
                            continue;
                        }
                        candidate =
                                scene.edit(
                                                patch,
                                                hints.any()
                                                        ? hints.resolve(
                                                                BuildSize.measured(
                                                                        baseline.blockIds()
                                                                                .keySet()))
                                                        : null)
                                        .blueprint();
                    } catch (RuntimeException invalidPatch) {
                        feedback =
                                "The repair was incomplete or invalid. Return at most four valid"
                                        + " changes.";
                        continue;
                    }
                }
                var blocks = candidate.blockIds();
                if (blocks.equals(baseline.blockIds())) {
                    feedback = "Proposal made no change.";
                    continue;
                }
                if (!blocks.entrySet().containsAll(kept.entrySet())) {
                    feedback = "Proposal removed, moved or repainted protected voxels.";
                    continue;
                }
                if (!java.util.Collections.disjoint(openings, blocks.keySet())) {
                    feedback = "Proposal obstructed a protected cut opening.";
                    continue;
                }
                String lostOpening =
                        ProjectedOpenings.firstLoss(
                                kept.keySet(), baseline.blockIds().keySet(), blocks.keySet());
                if (!lostOpening.isEmpty() && (!edit || !closingRequested(selected, prompt))) {
                    feedback = lostOpening;
                    continue;
                }
                hints.resolve(BuildSize.measured(blocks.keySet())).check(blocks.keySet());
                stage.accept("Rechecking every detail…");
                String candidateView = VoxelViews.encode(VoxelViews.sheet(candidate));
                var newMarks = DetailReview.score(vision, plan, candidateView);
                feedback = DetailReview.describe(plan, newMarks);
                var comparedBefore = new ArrayList<>(marks);
                var comparedAfter = new ArrayList<>(newMarks);
                if (explicitAddition) {
                    var added = new java.util.HashMap<>(blocks);
                    added.keySet().removeAll(baseline.blockIds().keySet());
                    if (added.isEmpty()) {
                        feedback = "No new blocks were placed.";
                        continue;
                    }
                    var materials = new java.util.TreeMap<String, Integer>();
                    added.values().forEach(m -> materials.merge(m, 1, Integer::sum));
                    var change =
                            DetailReview.observe(
                                    vision,
                                    prompt + "\nNew block counts: " + materials,
                                    DetailReview.ADDITION,
                                    List.of(
                                            candidateView,
                                            VoxelViews.encode(VoxelViews.sheet(added))));
                    feedback +=
                            "\n" + change.grade() + "/2 Requested addition — " + change.evidence();
                    if (change.grade() != 2) continue;
                    comparedBefore.add(new DetailReview.Mark(0, "No added geometry yet."));
                    comparedAfter.add(change);
                }
                if (newMarks.stream().anyMatch(m -> m.grade() < 0)) {
                    feedback = "Incomplete comparison; original retained.\n" + feedback;
                    continue;
                }
                if (DetailReview.improves(comparedBefore, comparedAfter))
                    return new Result(baseline, candidate, Status.IMPROVED, before, feedback);
                var losses = new ArrayList<String>();
                for (int i = 0; i < marks.size(); i++)
                    if (newMarks.get(i).grade() < marks.get(i).grade())
                        losses.add(
                                plan.criteria().get(i).detail()
                                        + " ("
                                        + marks.get(i).grade()
                                        + " → "
                                        + newMarks.get(i).grade()
                                        + ")");
                feedback =
                        (losses.isEmpty()
                                        ? "No feature improved."
                                        : "Regressed: " + String.join(", ", losses))
                                + "\n"
                                + feedback;
            }
            return new Result(baseline, baseline, Status.ORIGINAL, before, feedback);
        } catch (IOException | RuntimeException failure) {
            return new Result(baseline, baseline, Status.FAILED, before, failure.toString());
        }
    }

    private static boolean closingRequested(ModelProvider selected, String prompt)
            throws IOException, InterruptedException {
        var schema =
                JsonParser.parseString(
                                "{\"type\":\"object\",\"properties\":{\"fill\":{\"type\":\"boolean\"}},\"required\":[\"fill\"],\"additionalProperties\":false}")
                        .getAsJsonObject();
        var answer =
                selected.visualChat(
                        prompt,
                        "Does this edit explicitly ask to fill, cover, seal or remove a"
                            + " pre-existing hole or window? Answer false for unrelated additions,"
                            + " decorations or recolors. Use only the edit instruction.",
                        schema,
                        45,
                        List.of());
        return JsonParser.parseString(answer).getAsJsonObject().get("fill").getAsBoolean();
    }
}
