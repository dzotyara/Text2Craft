package io.github.dzotyara.llmcraft;

import net.minecraft.Bootstrap;
import net.minecraft.SharedConstants;
import net.minecraft.block.Blocks;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StructurePlacementTest {
    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.createGameVersion();
        Bootstrap.initialize();
    }

    @Test
    void countsFinalBlocks() {
        var counts = StructurePlacement.requirements(Map.of(
                BlockPos.ORIGIN, Blocks.BLACKSTONE.getDefaultState(),
                BlockPos.ORIGIN.up(), Blocks.BLACKSTONE.getDefaultState(),
                BlockPos.ORIGIN.east(), Blocks.SEA_LANTERN.getDefaultState()));
        assertEquals(Map.of(Items.BLACKSTONE, 2, Items.SEA_LANTERN, 1), counts);
    }

    @Test
    void refundsMatchingStacksWithTheirComponents() {
        var spent = new ItemStack(Items.BLACKSTONE, 4);
        spent.set(DataComponentTypes.CUSTOM_NAME, Text.literal("Building stock"));
        var generic = new ItemStack(Items.BLACKSTONE, 60);
        var inventory = new ArrayList<>(List.of(generic, spent.copyWithCount(62), ItemStack.EMPTY));
        assertTrue(StructurePlacement.addRefund(inventory, spent));
        assertEquals(60, inventory.get(0).getCount());
        assertEquals(64, inventory.get(1).getCount());
        assertEquals(2, inventory.get(2).getCount());
        assertTrue(ItemStack.areItemsAndComponentsEqual(inventory.get(2), spent));
        assertEquals(4, spent.getCount());
        assertFalse(StructurePlacement.addRefund(inventory, new ItemStack(Items.STONE_BRICKS)));
    }

    @Test
    void plotIncludesBoundaryBlocks() {
        assertTrue(StructurePlacement.inPlot(StructurePlacement.PLOT_MIN));
        assertTrue(StructurePlacement.inPlot(StructurePlacement.PLOT_MAX));
        assertFalse(StructurePlacement.inPlot(StructurePlacement.PLOT_MAX.up()));
    }
}
