package io.github.dzotyara.llmcraft;

import com.google.gson.Gson;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/** Optional local Apple Silicon generator. The player supplies data to a fixed, bundled program. */
final class ReferenceGenerator {
    private static final Semaphore GPU = new Semaphore(1, true);
    private static final String RESOURCE = "/assets/llmcraft/generator/visual_build.py";
    private final Path home;

    private ReferenceGenerator(Path home) {
        this.home = home.toAbsolutePath();
    }

    static ReferenceGenerator installed() {
        String override = System.getenv("TEXT2CRAFT_VISUAL_HOME");
        Path home;
        if (override != null) {
            home = Path.of(override);
        } else {
            var loader = net.fabricmc.loader.api.FabricLoader.getInstance();
            try {
                if (loader.getGameDir() == null) return null;
                home = loader.getConfigDir().resolve("llmcraft").resolve("visual-generator");
            } catch (IllegalStateException noGame) {
                // Command-line samplers can run without an initialized Fabric game instance.
                return null;
            }
        }
        if (!Files.isExecutable(home.resolve("bin/python"))
                || !Files.isRegularFile(home.resolve("weights/triposr_encoder_int8.onnx"))
                || !Files.isRegularFile(home.resolve("weights/triposr_decoder.onnx"))) return null;
        return new ReferenceGenerator(home);
    }

    StructureBlueprint generate(String prompt, String brief, int seed, BuildSize.Hints hints)
            throws IOException, InterruptedException {
        GPU.acquire();
        try {
            return run(prompt, brief, seed, hints);
        } finally {
            GPU.release();
        }
    }

    private StructureBlueprint run(String prompt, String brief, int seed, BuildSize.Hints hints)
            throws IOException, InterruptedException {
        Path dir = Files.createTempDirectory("text2craft-visual-");
        Path script = dir.resolve("visual_build.py"),
                input = dir.resolve("request.json"),
                output = dir.resolve("scene.json");
        Process process = null;
        try {
            try (var bundled = ReferenceGenerator.class.getResourceAsStream(RESOURCE)) {
                if (bundled == null) throw new IOException("Missing visual generator resource");
                Files.copy(bundled, script);
            }
            Files.writeString(input, new Gson().toJson(Map.of("prompt", prompt, "brief", brief, "seed", seed)));
            var launch =
                    new ProcessBuilder(
                            home.resolve("bin/python").toString(),
                            "-I",
                            script.toString(),
                            "--weights",
                            home.resolve("weights").toString(),
                            "--request",
                            input.toString(),
                            "--output",
                            output.toString());
            launch.environment().put("HF_HUB_OFFLINE", "1");
            launch.redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD);
            process = launch.start();
            if (!process.waitFor(5, TimeUnit.MINUTES))
                throw new IOException("Visual generation timed out");
            if (process.exitValue() != 0
                    || !Files.isRegularFile(output)
                    || Files.size(output) > StructureBlueprint.MAX_JSON_LENGTH)
                throw new IOException("Local visual generator could not reconstruct this request");
            var result = StructureBlueprint.parse(Files.readString(output));
            if (!hints.any()) return result;
            var scene = BuildScene.from(result);
            var fitted = BuildScene.sculpted(result.name(), scene.parts, hints).blueprint();
            hints.resolve(BuildSize.measured(result.blockIds().keySet()))
                    .check(fitted.blockIds().keySet());
            return fitted;
        } finally {
            if (process != null && process.isAlive()) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
            }
            Files.deleteIfExists(output);
            Files.deleteIfExists(input);
            Files.deleteIfExists(script);
            Files.deleteIfExists(dir);
        }
    }
}
