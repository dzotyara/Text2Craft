package io.github.dzotyara.llmcraft;

import com.google.gson.Gson;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import javax.imageio.ImageIO;

/** Rechecks saved initial blueprints using the same vision pipeline as the F8 editor. */
public final class VisualSamples {
    public static void main(String[] args) throws Exception {
        var provider = new ModelProvider(URI.create(args[0]), args[1], Integer.parseInt(args[2]));
        Path cases = Path.of(args[3]), initial = Path.of(args[4]), out = Path.of(args[5]);
        Files.createDirectories(out);
        for (String line : Files.readAllLines(cases).stream().skip(1).toList()) {
            String[] fields = line.split("\t", 6);
            if (fields.length != 6 || fields[5].isBlank())
                throw new IllegalArgumentException("Expected six TSV fields, ending with a prompt");
            String id = fields[0];
            if (!id.matches("[a-z0-9-]+")) throw new IllegalArgumentException("Invalid case id");
            var directory = out.resolve(id);
            Files.createDirectories(directory);
            var baseline = initial.resolve(id + ".json");
            // The manifest is the completion marker. A retry must not expose an older result.
            Files.deleteIfExists(directory.resolve("review.json"));
            if (!args[4].equals("-") && !Files.exists(baseline)) {
                var error = initial.resolve(id + ".error");
                recordFailure(
                        directory,
                        Files.exists(error)
                                ? Files.readString(error)
                                : "Missing baseline: " + baseline);
                continue;
            }

            var replies = new java.util.ArrayList<String>();
            var sampler =
                    new ModelProvider(
                            provider.endpoint(), provider.model(), provider.seed(), replies::add);
            VisualReview.Result reviewed;
            try {
                reviewed =
                        args[4].equals("-")
                                ? sampler.reviewed(fields[5], null)
                                : new VisualReview(sampler)
                                        .inspect(
                                                fields[5],
                                                null,
                                                StructureBlueprint.parse(
                                                        Files.readString(baseline)));
            } catch (IOException | IllegalArgumentException initialFailure) {
                recordFailure(directory, initialFailure.toString());
                continue;
            }
            Files.deleteIfExists(directory.resolve("initial.error"));
            var before = reviewed.initial();
            Files.writeString(directory.resolve("model-replies.json"), new Gson().toJson(replies));
            for (String side : new String[] {"before", "after"}) {
                var build = side.equals("before") ? before : reviewed.result();
                Files.writeString(directory.resolve(side + ".json"), build.json());
                ImageIO.write(
                        VoxelViews.sheet(build), "png", directory.resolve(side + ".png").toFile());
            }
            Files.writeString(
                    directory.resolve("review.json"),
                    new Gson()
                            .toJson(
                                    Map.of(
                                            "prompt",
                                            fields[5],
                                            "status",
                                            reviewed.status(),
                                            "critique",
                                            reviewed.critique(),
                                            "comparison",
                                            reviewed.comparison())));
            System.out.printf(
                    "%s %s (%d -> %d)%n",
                    id,
                    reviewed.status(),
                    before.blockIds().size(),
                    reviewed.result().blockIds().size());
        }
    }

    private static void recordFailure(Path directory, String message) throws IOException {
        for (String file :
                List.of(
                        "before.json",
                        "after.json",
                        "before.png",
                        "after.png",
                        "model-replies.json")) {
            Files.deleteIfExists(directory.resolve(file));
        }
        Files.writeString(directory.resolve("initial.error"), message);
    }
}
