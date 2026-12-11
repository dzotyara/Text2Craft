package io.github.dzotyara.llmcraft;

import com.google.gson.Gson;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** Studio sessions use one-based version numbers. Zero selects an empty session. */
final class StudioHistory {
    record Version(int parent, String instruction, String blueprint, String review, String retainedEdit) {
        Version(int parent, String instruction, String blueprint) {
            this(parent, instruction, blueprint, "", "");
        }

        Version {
            Objects.requireNonNull(instruction);
            Objects.requireNonNull(blueprint);
            if (review == null) review = "";
            if (retainedEdit == null) retainedEdit = "";
        }
    }

    record Project(String name, String prompt, int selected, List<Version> versions) {
        Project {
            Objects.requireNonNull(name);
            Objects.requireNonNull(prompt);
            versions = List.copyOf(versions);
            if (selected < 0 || selected > versions.size() || (selected == 0) != versions.isEmpty()) {
                throw new IllegalArgumentException("Invalid selected Studio version");
            }
        }

        static Project empty() {
            return new Project("Untitled", "", 0, List.of());
        }
    }

    private record Index(int format, int active, List<Project> projects) {}
    private static final Gson JSON = new Gson();
    private final Path file;
    private final List<Project> projects = new ArrayList<>();
    private final List<Project> view = Collections.unmodifiableList(projects);
    private long revision;
    private int active;
    private boolean dirty;
    private boolean unreadable;

    StudioHistory(Path file) {
        this.file = file;
        if (!Files.notExists(file)) {
            try {
                var index = JSON.fromJson(Files.readString(file), Index.class);
                if (index.format() != 1 || index.active() < 0 || index.active() >= index.projects().size()) {
                    throw new IllegalArgumentException("Invalid Studio session index");
                }
                for (Project project : index.projects()) {
                    for (int i = 0; i < project.versions().size(); i++) {
                        Version version = project.versions().get(i);
                        if (version.parent() < 0 || version.parent() > i) {
                            throw new IllegalArgumentException("Invalid Studio version parent");
                        }
                        StructureBlueprint.parse(version.blueprint());
                    }
                }
                projects.addAll(index.projects());
                active = index.active();
                return;
            } catch (IOException | RuntimeException e) {
                unreadable = true;
                LoggerFactory.getLogger("Text2Craft").warn("Could not load Studio sessions from {}", file, e);
            }
        }
        projects.add(Project.empty());
    }

    List<Project> projects() {
        return view;
    }

    long revision() {
        return revision;
    }

    int active() {
        return active;
    }

    Project current() {
        return projects.get(active);
    }

    StructureBlueprint blueprint() {
        Project project = current();
        return project.selected() == 0 ? null
                : StructureBlueprint.parse(project.versions().get(project.selected() - 1).blueprint());
    }

    void newProject() {
        projects.add(Project.empty());
        active = projects.size() - 1;
        changed();
    }

    void selectProject(int index) {
        Objects.checkIndex(index, projects.size());
        if (index != active) {
            active = index;
            changed();
        }
    }

    void selectVersion(int number) {
        Project project = current();
        Objects.checkIndex(number - 1, project.versions().size());
        if (number != project.selected()) {
            replace(new Project(project.name(), project.prompt(), number, project.versions()));
        }
    }

    void setPrompt(String prompt) {
        Project project = current();
        if (!prompt.equals(project.prompt())) {
            replace(new Project(project.name(), prompt, project.selected(), project.versions()));
        }
    }

    void append(String instruction, StructureBlueprint blueprint) {
        appendTo(active, current().selected(), instruction, blueprint);
        setPrompt("");
    }

    /** A background reply belongs to the project and parent version that were sent to the model. */
    Project appendTo(int projectIndex, int parent, String instruction, StructureBlueprint blueprint) {
        return appendTo(projectIndex, parent, instruction, blueprint, "");
    }

    Project appendTo(
            int projectIndex,
            int parent,
            String instruction,
            StructureBlueprint blueprint,
            String review) {
        Project project = projects.get(projectIndex);
        if (parent < 0 || parent > project.versions().size()) throw new IllegalArgumentException("Invalid base version");
        var versions = new ArrayList<>(project.versions());
        versions.add(new Version(parent, instruction, blueprint.json(), review, ""));
        int selected = project.selected() == parent ? versions.size() : project.selected();
        String name = project.versions().isEmpty() ? blueprint.name() : project.name();
        String prompt = project.selected() == parent && project.prompt().strip().equals(instruction) ? "" : project.prompt();
        var updated = new Project(name, prompt, selected, versions);
        projects.set(projectIndex, updated);
        changed();
        return updated;
    }

    void noteRetainedEdit(int projectIndex, int number, String evidence) {
        var project = projects.get(projectIndex);
        var versions = new ArrayList<>(project.versions());
        var v = versions.get(number - 1);
        versions.set(
                number - 1,
                new Version(v.parent(), v.instruction(), v.blueprint(), v.review(), evidence));
        projects.set(
                projectIndex,
                new Project(project.name(), project.prompt(), project.selected(), versions));
        changed();
    }

    private void replace(Project project) {
        projects.set(active, project);
        changed();
    }

    private void changed() {
        dirty = true;
        revision++;
    }

    void flush() throws IOException {
        if (unreadable) throw new IOException("Existing Studio history could not be read");
        if (!dirty) return;
        Files.createDirectories(file.getParent());
        Path temporary = Files.createTempFile(file.getParent(), "studio-sessions-", ".tmp");
        try {
            Files.writeString(temporary, JSON.toJson(new Index(1, active, projects)));
            Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            dirty = false;
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
