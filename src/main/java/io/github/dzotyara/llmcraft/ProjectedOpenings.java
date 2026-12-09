package io.github.dzotyara.llmcraft;

import net.minecraft.util.math.BlockPos;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;

/**
 * Finds skylight through closed contours of locked voxels, including angled or stencil-built rings.
 */
final class ProjectedOpenings {
    private record Pixel(int u, int v) {}

    private record View(String name, int ux, int uy, int uz, int vx, int vy, int vz) {
        Set<Pixel> silhouette(Set<BlockPos> blocks) {
            var cells = new HashSet<Pixel>();
            for (var p : blocks)
                cells.add(
                        new Pixel(
                                ux * p.getX() + uy * p.getY() + uz * p.getZ(),
                                vx * p.getX() + vy * p.getY() + vz * p.getZ()));
            return cells;
        }
    }

    private static final View[] VIEWS = {
        new View("front", 1, 0, 0, 0, 1, 0),
        new View("right", 0, 0, 1, 0, 1, 0),
        new View("top", 1, 0, 0, 0, 0, 1),
        new View("front diagonal", 1, 0, 1, 0, 1, 0),
        new View("rear diagonal", 1, 0, -1, 0, 1, 0)
    };
    private static final int[][] STEPS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

    static String firstLoss(Set<BlockPos> locked, Set<BlockPos> before, Set<BlockPos> after) {
        if (locked.isEmpty() || before.containsAll(after)) return "";
        for (var view : VIEWS) {
            var wall = view.silhouette(locked);
            var original = view.silhouette(before);
            var candidate = view.silhouette(after);
            if (original.containsAll(candidate)) continue;
            var u = wall.stream().mapToInt(Pixel::u).summaryStatistics();
            var v = wall.stream().mapToInt(Pixel::v).summaryStatistics();
            var visited = new HashSet<Pixel>();
            for (int i = u.getMin(); i <= u.getMax(); i++)
                for (int j = v.getMin(); j <= v.getMax(); j++) {
                    var start = new Pixel(i, j);
                    if (wall.contains(start) || !visited.add(start)) continue;
                    var queue = new ArrayDeque<Pixel>();
                    queue.add(start);
                    boolean exterior = false;
                    int open = 0, covered = 0;
                    while (!queue.isEmpty()) {
                        var cell = queue.remove();
                        if (!original.contains(cell)) {
                            open++;
                            if (candidate.contains(cell)) covered++;
                        }
                        for (var step : STEPS) {
                            var next = new Pixel(cell.u + step[0], cell.v + step[1]);
                            if (next.u < u.getMin()
                                    || next.u > u.getMax()
                                    || next.v < v.getMin()
                                    || next.v > v.getMax()) {
                                exterior = true;
                                continue;
                            }
                            if (!wall.contains(next) && visited.add(next)) queue.add(next);
                        }
                    }
                    if (!exterior && open >= 2 && covered * 2 >= open)
                        return "Proposal obscured "
                                + covered
                                + " of "
                                + open
                                + " open cells in a protected "
                                + view.name
                                + " contour.";
                }
        }
        return "";
    }
}
