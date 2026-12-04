package io.github.dzotyara.llmcraft;

import net.minecraft.util.math.BlockPos;

import java.util.Collection;
import java.util.regex.Pattern;

record BuildSize(int width, int height, int depth) {
    // An unlabeled size inside a detail, such as a window, does not constrain the whole scene.
    private static final Pattern PREFIX =
            Pattern.compile("^([0-9]+)\\s*[xX×хХ]\\s*([0-9]+)\\s*[xX×хХ]\\s*([0-9]+)(?=\\s|$)");

    private static final Pattern NAMED_SIZE =
            Pattern.compile(
                    "(?iuU)\\b(?:overall(?: size| dimensions)?|dimensions?|size(?:"
                            + " of)?|размер(?:ом|ы)?|габарит[а-яё]*)\\s*[:=]?\\s*"
                            + "([0-9]+)\\s*[x×х]\\s*([0-9]+)\\s*[x×х]\\s*([0-9]+)\\b");
    private static final Pattern TRIPLET =
            Pattern.compile(
                    "(?iuU)(?<![\\p{L}\\d])([0-9]+)\\s*[x×х]\\s*([0-9]+)\\s*[x×х]\\s*([0-9]+)\\b");
    private static final Pattern DETAIL = Pattern.compile("(?iuU)\\b(?:with|featuring|с|со)\\s+");
    private static final String[] AXES = {
        "(?:width|wide|ширин[а-яё]*)",
        "(?:height|high|tall|высот[а-яё]*)",
        "(?:depth|deep|глубин[а-яё]*)"
    };

    record Hints(Integer width, Integer height, Integer depth) {
        BuildSize resolve(BuildSize proposed) {
            return new BuildSize(
                    width == null ? proposed.width : width,
                    height == null ? proposed.height : height,
                    depth == null ? proposed.depth : depth);
        }

        boolean any() {
            return width != null || height != null || depth != null;
        }

        boolean complete() {
            return width != null && height != null && depth != null;
        }
    }

    static Hints hints(String prompt) {
        var prefix = PREFIX.matcher(prompt.stripLeading());
        String main = DETAIL.split(prompt, 2)[0];
        var named = NAMED_SIZE.matcher(main);
        var dimensions = TRIPLET.matcher(main);
        var full =
                prefix.find()
                        ? prefix
                        : named.find() ? named : dimensions.find() ? dimensions : null;
        if (full != null)
            return new Hints(axis(full.group(1)), axis(full.group(2)), axis(full.group(3)));
        Integer[] values = new Integer[3];
        for (int i = 0; i < 3; i++) {
            var match =
                    Pattern.compile(
                                    "(?iuU)\\b"
                                            + AXES[i]
                                            + "\\s*[:=]?\\s*(\\d+)\\b|\\b(\\d+)\\s*(?:blocks?\\s+)?"
                                            + AXES[i]
                                            + "\\b")
                            .matcher(main);
            if (match.find())
                values[i] = axis(match.group(1) == null ? match.group(2) : match.group(1));
        }
        return new Hints(values[0], values[1], values[2]);
    }

    static BuildSize requested(String prompt) {
        Hints h = hints(prompt);
        return h.complete() ? new BuildSize(h.width, h.height, h.depth) : null;
    }

    private static int axis(String digits) {
        if (digits.length() <= 2) {
            int value = Integer.parseInt(digits);
            if (value >= 1 && value <= StructureBlueprint.MAX_SIDE) return value;
        }
        throw new IllegalArgumentException(
                "Use dimensions from 1 to 24 for width × height × depth.");
    }

    String instructions() {
        return "The required outer size is "
                + this
                + " (width x height x depth). "
                + "Use coordinates x=0.."
                + (width - 1)
                + ", y=0.."
                + (height - 1)
                + ", z=0.."
                + (depth - 1)
                + ". The finished build must reach both ends of each axis.";
    }

    static BuildSize measured(Collection<BlockPos> positions) {
        var x = positions.stream().mapToInt(BlockPos::getX).summaryStatistics();
        var y = positions.stream().mapToInt(BlockPos::getY).summaryStatistics();
        var z = positions.stream().mapToInt(BlockPos::getZ).summaryStatistics();
        return new BuildSize(
                x.getMax() - x.getMin() + 1,
                y.getMax() - y.getMin() + 1,
                z.getMax() - z.getMin() + 1);
    }

    void check(Collection<BlockPos> positions) {
        var actual = measured(positions);
        if (!equals(actual))
            throw new IllegalArgumentException("Requested " + this + ", got " + actual + ".");
    }

    @Override
    public String toString() {
        return width + "×" + height + "×" + depth;
    }
}
