package io.github.dzotyara.llmcraft;

import net.minecraft.util.math.BlockPos;

import java.util.Collection;
import java.util.regex.Pattern;

record BuildSize(int width, int height, int depth) {
    // Only the leading W×H×D describes the whole build. A window size in prose is a detail.
    private static final Pattern PREFIX = Pattern.compile(
            "^([0-9]+)\\s*[xX×хХ]\\s*([0-9]+)\\s*[xX×хХ]\\s*([0-9]+)(?=\\s|$)");

    static BuildSize requested(String prompt) {
        var match = PREFIX.matcher(prompt.stripLeading());
        if (!match.find()) return null;
        return new BuildSize(axis(match.group(1)), axis(match.group(2)), axis(match.group(3)));
    }

    private static int axis(String digits) {
        if (digits.length() <= 2) {
            int value = Integer.parseInt(digits);
            if (value >= 1 && value <= StructureBlueprint.MAX_SIDE) return value;
        }
        throw new IllegalArgumentException("Use dimensions from 1 to 24 for width × height × depth.");
    }

    String instructions() {
        return "The required outer size is " + this + " (width x height x depth). "
                + "Use coordinates x=0.." + (width - 1) + ", y=0.." + (height - 1)
                + ", z=0.." + (depth - 1) + ". The finished build must reach both ends of each axis.";
    }

    void check(Collection<BlockPos> positions) {
        var x = positions.stream().mapToInt(BlockPos::getX).summaryStatistics();
        var y = positions.stream().mapToInt(BlockPos::getY).summaryStatistics();
        var z = positions.stream().mapToInt(BlockPos::getZ).summaryStatistics();
        var actual = new BuildSize(x.getMax() - x.getMin() + 1, y.getMax() - y.getMin() + 1,
                z.getMax() - z.getMin() + 1);
        if (!equals(actual)) throw new IllegalArgumentException("Requested " + this + ", got " + actual + ".");
    }

    @Override
    public String toString() {
        return width + "×" + height + "×" + depth;
    }
}
