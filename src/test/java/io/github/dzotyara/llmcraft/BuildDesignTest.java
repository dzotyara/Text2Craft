package io.github.dzotyara.llmcraft;

import static org.junit.jupiter.api.Assertions.*;

import net.minecraft.util.math.BlockPos;

import org.junit.jupiter.api.Test;

class BuildDesignTest {
    private static String plan(String style) {
        return """
        {"name":"Fixture","style":"%s","body":"stone","secondary":"blue_concrete","accent":"glass"}
        """
                .formatted(style);
    }

    @Test
    void dragonKeepsItsSilhouetteAndLibraryFormatAtDifferentSizes() {
        for (BuildSize size :
                new BuildSize[] {
                    new BuildSize(13, 8, 15), new BuildSize(19, 11, 21), new BuildSize(24, 18, 24)
                }) {
            for (String style : new String[] {"spread", "swept"}) {
                var dragon = BuildDesign.DRAGON.compile(plan(style), size, false);
                var blocks = dragon.blockIds();
                size.check(blocks.keySet());
                assertEquals(blocks, StructureBlueprint.parse(dragon.json()).blockIds());
                assertTrue(
                        blocks.keySet().stream()
                                .anyMatch(p -> p.getX() == 0 && p.getY() >= size.height() / 3));
                assertTrue(
                        blocks.keySet().stream()
                                .anyMatch(
                                        p ->
                                                p.getX() == size.width() - 1
                                                        && p.getY() >= size.height() / 3));
                assertTrue(
                        blocks.keySet().stream()
                                .anyMatch(p -> p.getZ() == 0 && p.getY() >= size.height() / 2));
                assertTrue(blocks.keySet().stream().anyMatch(p -> p.getZ() == size.depth() - 1));
                assertTrue(
                        blocks.keySet().stream()
                                .noneMatch(p -> p.getZ() == size.depth() - 1 && p.getY() == 0));
            }
        }
    }

    @Test
    void keepsFreeFormForCompoundAndPartRequests() {
        assertNull(BuildDesign.mentioned("A house beside a dragon"));
        assertNull(BuildDesign.mentioned("A shield with a dragon emblem"));
        assertNull(BuildDesign.mentioned("Dragon head"));
        assertNull(BuildDesign.mentioned("custom: dragon"));
        assertEquals(BuildDesign.DRAGON, BuildDesign.mentioned("Ледяной дракон"));
        assertEquals(BuildDesign.HOUSE, BuildDesign.mentioned("A birch cabin with two windows"));
        assertFalse(BuildDesign.DRAGON.fits(new BuildSize(3, 3, 3)));
    }

    @Test
    void doorAndWindowStayOpenOrGlazedInAnInhabitableHouse() {
        var house = BuildDesign.HOUSE.compile(plan("pitched"), new BuildSize(9, 7, 9), false);
        var b = house.blockIds();
        assertNull(b.get(new BlockPos(4, 1, 0)));
        assertNull(b.get(new BlockPos(4, 2, 0)));
        assertNull(b.get(new BlockPos(4, 1, 4)));
        assertEquals("glass", b.get(new BlockPos(0, 2, 4)));
        assertEquals("blue_concrete", b.get(new BlockPos(4, 6, 4)));
        assertNull(b.get(new BlockPos(0, 6, 4)));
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
