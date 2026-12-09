package io.github.dzotyara.llmcraft;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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

    private static final JsonObject INSPECTION_SCHEMA =
            new Gson()
                    .toJsonTree(
                            Map.of(
                                    "type",
                                    "object",
                                    "properties",
                                    Map.of(
                                            "defects",
                                            Map.of(
                                                    "type",
                                                    "array",
                                                    "maxItems",
                                                    3,
                                                    "items",
                                                    Map.of("type", "string", "maxLength", 190))),
                                    "required",
                                    List.of("defects"),
                                    "additionalProperties",
                                    false))
                    .getAsJsonObject();

    private static final String INSPECT =
            """
            You are inspecting pictures of a single Minecraft voxel sculpture. Each sheet shows front, right, top and rear isometric views of the SAME object. Look at the actual pixels. Identify the visible silhouette, open spaces, distinct parts, count, color and how parts connect. Compare with the player's exact request. Describe concrete visible discrepancies and how a voxel artist should fix their shape and location. A rectangle with the right color does not establish a missing part. Report at most three major missing, misplaced or merged features. Each item must be one short sentence, under 150 characters. Stop once the most important defects are named. Return exactly JSON {"defects":["visible defect and targeted fix", ...]}. An empty array {"defects":[]} means every important requested detail is visible and correct. Do not list features that already match. If the images show an unrecognizable blob, list what needs to change. Ignore the rendering background and gridlines.
            If a reference sheet is included first, the player requested an edit: judge only the requested change and preservation of other reference features.
            """;
    private static final String REDRAW =
            """
            Rebuild the requested object as a coherent Minecraft voxel sculpture in response to a visual critique. Choose positions deliberately. x is left/right, y is height with ground at 0, z is front/back with the front at low z. Each named part has a canonical Minecraft material and inclusive x, y, z ranges. Use actual integers. Give visible shapes room outside the body. Align joints and leave requested voids clear. Use box or ellipsoid for masses; ring_x/y/z are hoops with the named normal; beam connects the two signed endpoints so it can slope. cylinder_x/y/z runs along the named axis; cone_y and pyramid_y narrow upward, ridge_z has a triangular cross-section, walls leaves the inside open, posts makes four corner uprights. A later cut removes all blocks inside its bounds. A later solid paints over an earlier one. Place each feature once and double-check axes against the desired silhouette. Aim for 4–14 parts, within 24 blocks per axis and 4096 occupied cells. Return JSON {"name":"...", "parts":[{"label":"...","shape":"box","material":"oak_planks","x":[2,8],"y":[4,5],"z":[1,6]}]}. Output a complete correction, inventing part geometry specific to this request. The input image is a negative example; use the requested subject as your target.
            """;
    private static final String COMPARE =
            """
            Compare two candidate voxel sculptures against the player's request using their rendered pixels. Sheet A is the first candidate and sheet B is the second. Each sheet shows four camera views. Judge recognizable shape, count, color, open space, attachments and retained requested details. Describe what you can actually see in BOTH, then choose A or B only if it is visibly more faithful overall. Choose tie if unclear. If a third reference sheet is supplied, assess the requested edit relative to it, penalizing collateral changes. Output JSON {"observations":"brief visual comparison","winner":"A" or "B" or "tie"}.
            """;

    Result inspect(String prompt, StructureBlueprint reference, StructureBlueprint draft)
            throws InterruptedException {
        return inspect(prompt, reference, draft, unused -> {});
    }

    Result inspect(
            String prompt,
            StructureBlueprint reference,
            StructureBlueprint draft,
            Consumer<String> stage)
            throws InterruptedException {
        stage.accept("Checking four views…");
        String critique = "";
        try {
            var vision = selected;
            if (!vision.hasVision()) {
                if (vision.model().equals(ModelProvider.LOCAL_MODEL)
                        || !ModelProvider.localModels(vision.endpoint())
                                .contains(ModelProvider.LOCAL_MODEL))
                    return new Result(
                            draft, draft, Status.UNAVAILABLE, "No installed vision model.", "");
                vision =
                        new ModelProvider(
                                vision.endpoint(),
                                ModelProvider.LOCAL_MODEL,
                                vision.seed(),
                                vision.recordReply());
                if (!vision.hasVision())
                    return new Result(
                            draft, draft, Status.UNAVAILABLE, "No vision capability.", "");
            }
            String image = VoxelViews.encode(VoxelViews.sheet(draft));
            String source =
                    reference == null ? null : VoxelViews.encode(VoxelViews.sheet(reference));
            String task = "Player request: " + prompt;
            String assessment =
                    vision.visualChat(
                            task
                                    + (source == null
                                            ? ""
                                            : "\n"
                                                  + "First sheet: previous version. Second: edited"
                                                  + " draft."),
                            INSPECT,
                            INSPECTION_SCHEMA,
                            500,
                            source == null ? List.of(image) : List.of(source, image));
            var issues =
                    JsonParser.parseString(assessment).getAsJsonObject().getAsJsonArray("defects");
            if (issues == null || issues.size() > 3)
                throw new IOException("Malformed visual inspection");
            var problems = new ArrayList<String>();
            for (var issue : issues) {
                String detail = issue.getAsString().strip();
                if (detail.isEmpty()) throw new IOException("Empty defect");
                problems.add(detail);
            }
            critique = String.join(" ", problems);
            if (problems.isEmpty())
                return new Result(
                        draft, draft, Status.MATCH, "No visible discrepancies reported.", "");
            if (reference != null && paletteEditComplete(prompt, reference, draft))
                return new Result(
                        draft,
                        draft,
                        Status.ORIGINAL,
                        critique,
                        "Exact palette edit verified voxel by voxel.");
            stage.accept("Fixing visible details…");
            var hints = BuildSize.hints(prompt);
            var original = BuildScene.from(draft);
            String specification = task + "\nObserved defects and suggested repairs: " + critique;
            if (reference != null)
                specification +=
                        "\n"
                            + "First image: reference before the requested edit. Second image:"
                            + " draft to patch. Preserve unrelated reference details.\n"
                                + original.indexedDescription();
            else
                specification +=
                        "\n"
                            + "Design an improved scene from scratch. Choose the most useful scale,"
                            + " up to 24 per axis. The first image shows the faulty draft.";
            boolean editing = reference != null;
            var repairImages = editing ? List.of(source, image) : List.of(image);
            StructureBlueprint candidate;
            try {
                candidate =
                        repair(
                                vision,
                                specification,
                                editing,
                                original,
                                hints,
                                draft,
                                repairImages);
            } catch (RuntimeException invalid) {
                candidate =
                        repair(
                                vision,
                                specification
                                        + "\nThe previous geometry was invalid: "
                                        + invalid.getMessage()
                                        + ". Use fewer parts, smaller solid volumes and valid"
                                        + " coordinate pairs.",
                                editing,
                                original,
                                hints,
                                draft,
                                repairImages);
            }
            if (candidate.blockIds().equals(draft.blockIds())
                    || editing && candidate.blockIds().equals(reference.blockIds()))
                return new Result(
                        draft,
                        draft,
                        Status.ORIGINAL,
                        critique,
                        "The proposed repair makes no distinct revision.");
            stage.accept("Comparing both builds…");
            String alternate = VoxelViews.encode(VoxelViews.sheet(candidate));
            boolean candidateFirst = (prompt.hashCode() & 1) == 0;
            var images =
                    new ArrayList<>(
                            candidateFirst ? List.of(alternate, image) : List.of(image, alternate));
            if (source != null) images.add(source);
            var comparison = compare(vision, task, images);
            boolean wins =
                    (candidateFirst ? "A" : "B").equals(comparison.get("winner").getAsString());
            return new Result(
                    draft,
                    wins ? candidate : draft,
                    wins ? Status.IMPROVED : Status.ORIGINAL,
                    critique,
                    comparison.get("observations").getAsString());
        } catch (IOException | RuntimeException e) {
            return new Result(draft, draft, Status.FAILED, critique, e.toString());
        }
    }

    private static StructureBlueprint repair(
            ModelProvider vision,
            String specification,
            boolean editing,
            BuildScene original,
            BuildSize.Hints hints,
            StructureBlueprint draft,
            List<String> images)
            throws IOException, InterruptedException {
        var answer =
                vision.visualChat(
                        specification,
                        editing ? BuildScene.EDIT : REDRAW,
                        editing
                                ? BuildScene.editSchema(original.parts.size())
                                : BuildScene.rebuildSchema(),
                        1900,
                        images);
        var json = JsonParser.parseString(answer).getAsJsonObject();
        var candidate =
                (editing
                                ? original.edit(
                                        json,
                                        hints.any()
                                                ? hints.resolve(
                                                        BuildSize.measured(
                                                                draft.blockIds().keySet()))
                                                : null)
                                : BuildScene.rebuild(json, hints))
                        .blueprint();
        var bounds = BuildSize.measured(candidate.blockIds().keySet());
        hints.resolve(bounds).check(candidate.blockIds().keySet());
        return candidate;
    }

    private static boolean paletteEditComplete(
            String prompt, StructureBlueprint ref, StructureBlueprint draft) {
        var deterministic = BuildScene.from(ref).explicitRecolor(prompt);
        return deterministic != null
                && deterministic.blueprint().blockIds().equals(draft.blockIds());
    }

    private static JsonObject compare(ModelProvider vision, String task, List<String> images)
            throws IOException, InterruptedException {
        var value =
                JsonParser.parseString(vision.visualChat(task, COMPARE, null, 430, images))
                        .getAsJsonObject();
        if (value.get("observations").getAsString().isBlank()
                || !List.of("A", "B", "tie").contains(value.get("winner").getAsString()))
            throw new IOException("Invalid visual verdict");
        return value;
    }
}
