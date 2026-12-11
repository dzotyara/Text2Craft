"""Score final, occupied Minecraft blocks. Usage: python3 tools/score_shapes.py sample-directory."""

import argparse
import csv
import json
from collections import Counter
from pathlib import Path


def decode(path):
    blocks = {}
    source = json.loads(path.read_text())
    if source["version"] == 2:
        for x, y, z, material in csv.reader(
            path.with_suffix(".vox.tsv").read_text().splitlines(), delimiter="\t"
        ):
            blocks[int(x), int(y), int(z)] = material
    for op in source.get("operations", []):
        x0, y0, z0 = op["from"]
        x1, y1, z1 = op["to"]
        for x in range(x0, x1 + 1):
            for y in range(y0, y1 + 1):
                for z in range(z0, z1 + 1):
                    if op["op"] == "fill":
                        blocks[x, y, z] = op["block"]
                    else:
                        blocks.pop((x, y, z), None)
    if not blocks:
        raise ValueError("empty geometry")
    a, b, c = map(min, zip(*blocks))
    return {(x - a, y - b, z - c): v for (x, y, z), v in blocks.items()}


def size(blocks):
    return tuple(max(axis) + 1 for axis in zip(*blocks))


def components(points):
    remaining = set(points)
    counts = []
    while remaining:
        group = [remaining.pop()]
        count = 0
        while group:
            x, y, z = group.pop()
            count += 1
            for pos in (
                (x + 1, y, z),
                (x - 1, y, z),
                (x, y + 1, z),
                (x, y - 1, z),
                (x, y, z + 1),
                (x, y, z - 1),
            ):
                if pos in remaining:
                    remaining.remove(pos)
                    group.append(pos)
        counts.append(count)
    return sorted(counts, reverse=True)


def anatomy(kind, points):
    w, h, d = size(points)
    xmid, zmid = (w - 1) // 2, (d - 1) // 2
    clear = lambda x, y, z: (x, y, z) not in points and (x, y + 1, z) not in points
    widths = [len({x for x, y, z in points if z == depth}) for depth in range(d)]
    base = {(x, y, z) for x, y, z in points if y == 0}
    top = {(x, z) for x, y, z in points if y == h - 1}

    if kind == "dragon":
        head = [(x, y, z) for x, y, z in points if z < max(1, d // 4)]
        tail = [a for a in widths[-max(2, d // 4) :] if a]
        mid = widths[d // 4 : 3 * d // 4 + 1]
        return {
            "long body and wingspan": d >= 10
            and w >= 9
            and h >= 5
            and d >= h
            and w >= h * 0.8,
            "raised distinct head": bool(head)
            and min(y for x, y, z in head) >= h * 0.30
            and max(widths[: max(1, d // 4)]) >= 3
            and max(widths[: max(1, d // 4)]) <= w * 0.65,
            "tapering tail": bool(tail)
            and len(tail) >= 2
            and max(tail) <= max(3, w * 0.38)
            and tail[-1] < max(mid),
            "wings beside midbody": max(mid)
            >= max(w * 0.82, 1.5 * max(widths[: max(1, d // 4)]))
            and all(
                any(
                    y >= h * 0.38 and d * 0.2 <= z <= d * 0.78 and test(x)
                    for x, y, z in points
                )
                for test in (lambda x: x < w * 0.18, lambda x: x >= w * 0.8)
            ),
            "separate feet": len(components(base)) >= 3,
        }
    if kind == "arch":
        top_span = any(
            all((x, y, z) in points for x in range(w))
            for y in range(h // 2, h)
            for z in range(d)
        )
        clearance = 3 if h >= 7 else 2
        return {
            "passage throughout depth": h > clearance
            and all(
                (xmid, y, z) not in points for y in range(clearance) for z in range(d)
            ),
            "two ground supports": any(x < xmid for x, y, z in base)
            and any(x > xmid for x, y, z in base),
            "overhead span": top_span,
        }
    if kind == "stairs":
        heights = []
        for z in range(d):
            lanes = [
                max((y + 1 for y in range(h) if (x, y, z) in points), default=0)
                for x in range(w)
            ]
            heights.append(sorted(lanes)[w // 2])
        return {
            "continuous climb": h >= 3
            and heights[0] == 1
            and heights[-1] == h
            and all(
                heights[i] - heights[i - 1] in (0, 1) for i in range(1, len(heights))
            ),
            "usable width": w >= 2
            and all(
                sum((x, t - 1, z) in points for x in range(w)) >= w * 0.7
                for z, t in enumerate(heights)
            ),
        }
    if kind == "house":
        door = any(
            all(clear(x, y, z) for z in range(zmid + 1))
            for x in range(1, w - 1)
            for y in (0, 1)
            if y + 2 < h
        )
        level = min(2, h - 1)
        side_walls = [sum((x, level, z) in points for z in range(d)) for x in range(w)]
        return {
            "reachable interior": door and w >= 4 and d >= 4 and h >= 4,
            "enclosing walls": max(side_walls[: max(1, w // 2)], default=0) >= d * 0.45
            and max(side_walls[w // 2 + 1 :], default=0) >= d * 0.45,
            "windows": any("glass" in mat for mat in points.values())
            or any(
                clear(x, level, z)
                and (x, level - 1, z) in points
                and (x, level + 2, z) in points
                for x in [0, w - 1]
                for z in range(d)
            ),
            "pitched roof": 0 < len({x for x, z in top}) < w * 0.72
            and len({z for x, z in top}) >= d * 0.65,
        }
    if kind == "boat":
        bottom = {x for x, y, z in base}
        middle = {(x, z) for x, y, z in points if 0.45 * h <= y < 0.85 * h}
        return {
            "long tapered hull": d >= w
            and d >= 7
            and len(bottom) < w
            and widths[0] < w
            and widths[-1] < w,
            "mast above deck": h >= 6
            and len(top) <= max(4, w)
            and any(
                sum((x, y, z) in points for y in range(h // 3, h)) >= (h - h // 3) * 0.8
                for x, z in top
            ),
            "broad raised sail": max(
                len({x for x, z in middle}), len({z for x, z in middle})
            )
            >= 4
            and len(middle) >= 5,
        }
    if kind == "airplane":
        mid = max(widths[d // 4 : 3 * d // 4 + 1], default=0)
        tail = widths[3 * d // 4 :]
        return {
            "distinct fuselage": d >= 7 and w >= 7 and h < d and widths[0] < w * 0.5,
            "wing pair": mid == w and sum(v >= w * 0.75 for v in widths) < d * 0.55,
            "smaller tailplane": len(tail) >= 2
            and max(tail) >= max(3, min(widths) + 2)
            and max(tail) < mid * 0.85
            and min(widths) < mid * 0.5,
        }
    if kind == "chair":
        seated = any(
            sum((x, y, z) in points for x in range(w) for z in range(d)) >= w * d * 0.75
            for y in range(1, h - 1)
        )
        return {
            "four feet": len(components(base)) == 4,
            "raised seat": seated and clear(xmid, 0, zmid),
            "backrest at one edge": h >= 4
            and len({x for x, z in top}) >= w * 0.7
            and all(z >= d * 0.7 for x, z in top),
        }
    if kind == "lighthouse":
        middle = {mat for (x, y, z), mat in points.items() if h * 0.25 <= y <= h * 0.80}
        upper = max(
            (y for p, mat in points.items() for x, y, z in [p] if mat == "sea_lantern"),
            default=-1,
        )
        return {
            "tapering tower": h > w and len(base) > len(top) * 1.5,
            "high lantern": upper >= h - 2,
            "red and white tower": any("red_" in mat for mat in middle)
            and any("white_" in mat or "quartz" in mat for mat in points.values()),
        }
    if kind == "canopy":
        return {
            "four corner posts": len(components(base)) == 4,
            "usable open sides": h >= 4
            and all(clear(xmid, 0, z) for z in range(d))
            and all(clear(x, 0, zmid) for x in range(w)),
            "flat red roof": len(top) >= w * d * 0.8
            and sum("red_" in points[x, h - 1, z] for x, z in top) >= w * d * 0.7,
        }
    if kind == "table":
        return {
            "four feet": len(components(base)) == 4,
            "clear center beneath": clear(xmid, 0, zmid),
            "broad top": len(top) >= 0.7 * w * d,
        }
    if kind == "tree":
        crown = {(x, z) for x, y, z in points if y >= h * 0.5}
        greens = {
            "oak_leaves",
            "green_concrete",
            "lime_concrete",
            "green_terracotta",
            "moss_block",
        }
        return {
            "broad crown over trunk": h >= 5
            and len(crown) >= 3 * len(base)
            and len(base) >= 1,
            "green foliage": any(v in greens for v in points.values()),
        }
    if kind == "column":
        return {"straight solid column": w == 1 and d == 1 and len(points) == h}
    raise ValueError(f"No geometric checks for subject {kind!r}")


def score(case, blocks):
    w, h, d = size(blocks)
    views = []
    view = blocks
    for _ in range(4):
        views.append(anatomy(case["subject"], view))
        vw, _, _ = size(view)
        view = {(z, y, vw - 1 - x): v for (x, y, z), v in view.items()}
    checks = max(views, key=lambda a: sum(a.values()))
    checks["connected main structure"] = components(blocks)[0] >= len(blocks) * 0.90
    if case["size"] != "-":
        checks["requested dimensions"] = (w, h, d) == tuple(
            map(int, case["size"].split("x"))
        )
    if case["material"] != "-":
        checks["requested body material"] = (
            sum(v == case["material"] for v in blocks.values()) >= len(blocks) * 0.12
        )
    return checks


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path)
    parser.add_argument("--suite", choices=["shapes", "general"], default="shapes")
    parser.add_argument(
        "--min-pass",
        type=int,
        default=0,
        help="exit with status 1 if fewer than this many prompts pass every check",
    )
    args = parser.parse_args()
    fixture = (
        Path(__file__).resolve().parents[1]
        / "src/test/resources/quality"
        / (args.suite + ".tsv")
    )
    totals = Counter()
    with fixture.open() as f, (args.directory / "quality.tsv").open("w") as out:
        writer = csv.writer(out, delimiter="\t")
        writer.writerow(
            ["id", "split", "status", "blocks", "dimensions", "failed checks"]
        )
        for case in csv.DictReader(f, delimiter="\t"):
            key = case["id"]
            path = args.directory / (key + ".json")
            if not path.exists():
                error = args.directory / (key + ".error")
                if not error.exists():
                    raise RuntimeError(f"No recorded outcome for {key}")
                row = ["rejected", 0, "", error.read_text().strip()]
            else:
                blocks = decode(path)
                failures = [k for k, v in score(case, blocks).items() if not v]
                row = [
                    "fail" if failures else "pass",
                    len(blocks),
                    "×".join(map(str, size(blocks))),
                    ", ".join(failures),
                ]
            totals[(case["split"], row[0])] += 1
            writer.writerow([key, case["split"], *row])
    passed = sum(n for (_, status), n in totals.items() if status == "pass")
    print(
        f"{passed}/{sum(totals.values())} passed. Report: {args.directory / 'quality.tsv'}"
    )
    if passed < args.min_pass:
        raise SystemExit(1)


if __name__ == "__main__":
    main()
