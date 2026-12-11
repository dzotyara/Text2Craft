package io.github.dzotyara.llmcraft;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

public final class ShapeSamples {
    public static void main(String[] args) throws Exception {
        int port = Integer.parseInt(args[0]);
        var provider =
                new ModelProvider(
                        URI.create("http://127.0.0.1:" + port), args[1], Integer.parseInt(args[3]));
        var out = Path.of(args[2]);
        Files.createDirectories(out);
        if (!provider.installed()) throw new IOException("Model unavailable: " + args[1]);
        var fixture =
                args.length > 5
                        ? Files.newInputStream(Path.of(args[5]))
                        : ShapeSamples.class.getResourceAsStream("/quality/" + args[4] + ".tsv");
        if (fixture == null) throw new IOException("Unknown quality suite: " + args[4]);
        try (var cases =
                new BufferedReader(new InputStreamReader(fixture, StandardCharsets.UTF_8))) {
            for (String line : cases.lines().skip(1).toList()) {
                String[] row = line.split("\t", 6);
                if (!row[0].matches("[a-z0-9-]+")) throw new IOException("Invalid case id");
                Path json = out.resolve(row[0] + ".json");
                Path error = out.resolve(row[0] + ".error");
                Path voxels = out.resolve(row[0] + ".vox.tsv");
                Files.deleteIfExists(voxels);
                Files.deleteIfExists(json);
                Files.deleteIfExists(error);
                var replies = new java.util.ArrayList<String>();
                var sampler =
                        new ModelProvider(
                                provider.endpoint(),
                                provider.model(),
                                provider.seed(),
                                replies::add);
                try {
                    var design = sampler.generate(row[5]);
                    try (var writer = Files.newBufferedWriter(voxels)) {
                        for (var entry : new java.util.TreeMap<>(design.blockIds()).entrySet()) {
                            var pos = entry.getKey();
                            writer.write(
                                    pos.getX()
                                            + "\t"
                                            + pos.getY()
                                            + "\t"
                                            + pos.getZ()
                                            + "\t"
                                            + entry.getValue()
                                            + "\n");
                        }
                    }
                    Files.writeString(json, design.json());
                    System.out.println(row[0] + " " + design.blockIds().size() + " blocks");
                } catch (IOException e) {
                    Files.writeString(error, e.toString());
                    System.out.println(row[0] + " rejected: " + e.getMessage());
                } finally {
                    Files.writeString(
                            out.resolve(row[0] + ".replies.json"),
                            new com.google.gson.Gson().toJson(replies));
                }
            }
        }
    }
}
