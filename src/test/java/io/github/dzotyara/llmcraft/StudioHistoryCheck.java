package io.github.dzotyara.llmcraft;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

final class StudioHistoryCheck {
    static void run() throws IOException {
        Path directory = Files.createTempDirectory("text2craft-sessions");
        Path file = directory.resolve("sessions.json");
        try {
            var history = new StudioHistory(file);
            var original = StructureBlueprint.parse(StructureBlueprint.LANTERN_GATE);
            var blue = StructureBlueprint.parse(original.json().replace("quartz_block", "blue_concrete"));
            history.append("A lantern gate", original);
            history.append("Make the frame blue", blue);
            history.noteRetainedEdit(0,1,"A requested addition obscured the opening.");
            history.selectVersion(1);
            history.append("Double the lantern", StructureBlueprint.parse(original.json().replace("sea_lantern", "glowstone")));
            history.setPrompt("Add stairs");
            history.newProject();
            history.setPrompt("A glass tower\nLeave the top open.");
            history.flush();

            var resumed = new StudioHistory(file);
            expect(resumed.active() == 1 && resumed.blueprint() == null, "Reopen the selected empty session");
            expect(resumed.current().prompt().equals("A glass tower\nLeave the top open."), "Resume the unfinished multiline prompt");
            resumed.selectProject(0);
            expect(resumed.current().versions().getFirst().retainedEdit().contains("opening"), "Retained edit audit survives reload");
            expect(resumed.current().versions().size() == 3 && resumed.current().selected() == 3, "All three versions survive");
            expect(resumed.current().versions().get(2).parent() == 1, "An edit from v1 branches without replacing v2");
            expect(resumed.current().prompt().equals("Add stairs"), "Switching sessions restores independent input");
            resumed.selectVersion(1);
            expect(resumed.blueprint().blockIds().equals(original.blockIds()), "Restore the original geometry");
            resumed.selectVersion(2);
            expect(resumed.blueprint().blockIds().equals(blue.blockIds()), "Restore the alternate geometry");
            resumed.flush();
            expect(new StudioHistory(file).current().selected() == 2, "Selected version survives a restart");

            var editableScene = StructureBlueprint.parse("""
                    {"version":2,"name":"Lantern","parts":[{"label":"lamp","shape":"box",
                    "material":"sea_lantern","x":[0,0],"y":[0,0],"z":[0,0]}]}
                    """);
            resumed.selectProject(1);
            resumed.appendTo(0, 1, "Edit sent from v1", editableScene);
            resumed.flush();
            var background = new StudioHistory(file);
            expect(background.active() == 1 && background.blueprint() == null, "A background result stays in its session");
            background.selectProject(0);
            expect(background.current().selected() == 2, "A late reply keeps a manually selected version");
            background.selectVersion(4);
            expect(background.blueprint().json().equals(editableScene.json()), "Editable scene parts survive a restart");
            expect(background.current().versions().get(3).parent() == 1, "Late replies keep their original parent");

            Files.writeString(file, "broken");
            var damaged = new StudioHistory(file);
            damaged.append("New design", original);
            expectWriteFailure(damaged);
            expect(Files.readString(file).equals("broken"), "Unreadable history is preserved");

            Files.delete(file);
            var retry = new StudioHistory(file);
            retry.append("A lantern gate", original);
            Files.createDirectory(file);
            expectWriteFailure(retry);
            Files.delete(file);
            retry.flush();
            expect(new StudioHistory(file).blueprint().blockIds().equals(original.blockIds()), "Retry a failed write");
        } finally {
            Files.deleteIfExists(file);
            Files.deleteIfExists(directory);
        }
    }

    private static void expectWriteFailure(StudioHistory history) {
        try {
            history.flush();
        } catch (IOException expected) {
            return;
        }
        throw new AssertionError("Expected the session write to fail");
    }

    private static void expect(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
