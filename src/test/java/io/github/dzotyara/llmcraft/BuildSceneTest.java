package io.github.dzotyara.llmcraft;

import static org.junit.jupiter.api.Assertions.*;

import net.minecraft.util.math.BlockPos;

import org.junit.jupiter.api.Test;

class BuildSceneTest {
    private static com.google.gson.JsonObject json(String value) {
        return com.google.gson.JsonParser.parseString(value).getAsJsonObject();
    }

    private static final String SCENE =
            """
            {"name":"Fixture","frame":[9,7,5],"features":[
            ["support","four_posts","oak_log","full","full","full","middle","bottom","middle"],
            ["sheet","plate_y","red_concrete","full","thin","full","middle","top","middle"]]}
            """;

    @Test
    void scalesTheAuthoredPartsToTheModelSizeOrExplicitAxes() {
        var scene = BuildScene.generate(json(SCENE), BuildSize.hints("an original structure"));
        var result = scene.blueprint();
        assertEquals(new BuildSize(9, 7, 5), BuildSize.measured(result.blockIds().keySet()));
        assertEquals(result.blockIds(), StructureBlueprint.parse(result.json()).blockIds());
        var partial = BuildScene.generate(json(SCENE), BuildSize.hints("12 blocks wide sculpture"));
        assertEquals(
                new BuildSize(12, 7, 5),
                BuildSize.measured(partial.blueprint().blockIds().keySet()));
        assertEquals(new BuildSize(6, 7, 8), BuildSize.requested("маяк размером 6×7×8"));
        assertNull(BuildSize.requested("tower with a window size 2x2x1"));
    }

    @Test
    void editTouchesOnlyTheRequestedPartAndCanStartFromAVersionOneSave() {
        var scene = BuildScene.generate(json(SCENE), BuildSize.hints("anything"));
        var changed =
                scene.edit(
                                json(
                                        """
                                        {"changes":[{"op":"recolor","index":1,"material":"blue_concrete"}]}
                                        """),
                                null)
                        .blueprint();
        var original = scene.blueprint().blockIds();
        assertEquals(original.keySet(), changed.blockIds().keySet());
        original.forEach(
                (pos, mat) ->
                        assertEquals(
                                mat.equals("red_concrete") ? "blue_concrete" : mat,
                                changed.blockIds().get(pos)));
        var gate = StructureBlueprint.parse(StructureBlueprint.LANTERN_GATE);
        assertEquals(gate.blockIds(), BuildScene.from(gate).blueprint().blockIds());
    }

    @Test
    void rejectsAnInvalidPrimitiveAnUnboundedSaveAndAnEditToAMissingPart() {
        var scene = BuildScene.generate(json(SCENE), BuildSize.hints("anything"));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        BuildScene.generate(
                                json(SCENE.replace("posts", "other")), BuildSize.hints("any")));
        assertThrows(
                IllegalArgumentException.class,
                () -> BuildScene.restore(json(scene.json().replace("[0,8]", "[0,25]"))));
        assertThrows(
                IllegalArgumentException.class,
                () -> scene.edit(json("{\"changes\":[{\"op\":\"remove\",\"index\":5}]}"), null));
    }

    @Test
    void acceptsReversedDyeAndMaterialNamesOnlyWhenTheBlockIsSupported() {
        assertEquals("green_concrete", BuildScene.material("concrete_green"));
        assertEquals("iron_block", BuildScene.material("iron"));
        assertThrows(IllegalArgumentException.class, () -> BuildScene.material("concrete_banana"));
    }

    @Test
    void supportInstructionsExpandToLegacyBoxes() {
        for (String op : new String[] {"corner_posts", "walls"}) {
            var json =
                    """
                    {"version":1,"name":"Supports","parts":["separate uprights"],"operations":[
                     {"op":"%s","from":[0,0,0],"to":[4,3,4],"block":"stone"}]}
                    """
                            .formatted(op);
            var design = StructureBlueprint.parseGenerated(json);
            assertEquals(op.equals("walls") ? 64 : 16, design.blockIds().size());
            assertFalse(design.blockIds().containsKey(new BlockPos(2, 1, 2)));
            assertEquals(design.blockIds(), StructureBlueprint.parse(design.json()).blockIds());
            assertThrows(IllegalArgumentException.class, () -> StructureBlueprint.parse(json));
        }
    }
}
