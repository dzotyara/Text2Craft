"""Render snapshots from the benchmark's occupied blocks. Requires Pillow."""

import argparse
import csv
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont
from score_shapes import decode, size

COLORS = {
    "stone": "828488",
    "cobblestone": "747473",
    "stone_bricks": "91908c",
    "mossy_stone_bricks": "6a7659",
    "smooth_stone": "a29f9c",
    "blackstone": "39323c",
    "polished_blackstone_bricks": "38303d",
    "deepslate_bricks": "4d4b52",
    "obsidian": "31293c",
    "quartz_block": "ebe5df",
    "smooth_quartz": "eee8df",
    "prismarine": "68a79c",
    "prismarine_bricks": "69a696",
    "dark_prismarine": "42675b",
    "sandstone": "ded0a0",
    "red_sandstone": "b76b3d",
    "bricks": "a16558",
    "mud_bricks": "846d59",
    "terracotta": "a76b53",
    "oak_planks": "bc985d",
    "spruce_planks": "876341",
    "dark_oak_planks": "59412e",
    "birch_planks": "d8c88a",
    "cherry_planks": "e1ab9f",
    "oak_log": "725638",
    "spruce_log": "573f2d",
    "glass": "adced2",
    "white_stained_glass": "d7e4e6",
    "blue_stained_glass": "587cb4",
    "purple_stained_glass": "9269ab",
    "white_concrete": "dedfe1",
    "blue_concrete": "334d93",
    "cyan_concrete": "418185",
    "black_concrete": "292c31",
    "red_concrete": "b43b32",
    "gold_block": "e9bd42",
    "copper_block": "c17c58",
    "amethyst_block": "9266ad",
    "glowstone": "e6b151",
    "sea_lantern": "ace1d7",
    "ochre_froglight": "e0c591",
    "orange_concrete": "e47a28",
    "yellow_concrete": "e7bd37",
    "green_concrete": "50633a",
    "lime_concrete": "83ac41",
    "green_terracotta": "687044",
    "gray_concrete": "4c5054",
    "white_wool": "eeedec",
    "iron_block": "d2d3d0",
    "brown_concrete": "653f27",
    "light_gray_concrete": "92918a",
    "light_blue_concrete": "65a8cd",
    "pink_concrete": "ca7598",
    "magenta_concrete": "a74ba0",
    "purple_concrete": "733d9b",
    "acacia_planks": "a45d35",
    "jungle_planks": "b78259",
    "mangrove_planks": "773b34",
    "birch_log": "cabfa8",
}
for color in (
    "white",
    "black",
    "brown",
    "red",
    "orange",
    "yellow",
    "lime",
    "green",
    "cyan",
    "blue",
    "light_blue",
    "purple",
    "magenta",
    "pink",
    "gray",
    "light_gray",
):
    for finish in ("wool", "stained_glass"):
        COLORS.setdefault(f"{color}_{finish}", COLORS[f"{color}_concrete"])
FACES = [
    ((1, 0, 0), [(1, 0, 0), (1, 0, 1), (1, 1, 1), (1, 1, 0)], 0.76),
    ((0, 0, -1), [(0, 0, 0), (1, 0, 0), (1, 1, 0), (0, 1, 0)], 0.9),
    ((0, 1, 0), [(0, 1, 0), (1, 1, 0), (1, 1, 1), (0, 1, 1)], 1.08),
]


def project(x, y, z):
    return (0.84 * x + 0.71 * z, 0.38 * x - 0.46 * z - 0.94 * y)


def tint(material, factor):
    return tuple(
        min(255, round(int(COLORS.get(material, "999999")[n : n + 2], 16) * factor))
        for n in (0, 2, 4)
    )


def geometry(blocks):
    faces = []
    for (x, y, z), mat in sorted(
        blocks.items(),
        key=lambda e: (e[0][0] * 0.71 - e[0][2] * 0.84 + e[0][1] * 0.70, e[0]),
    ):
        for (dx, dy, dz), corners, light in FACES:
            if (x + dx, y + dy, z + dz) not in blocks:
                faces.append(
                    ([project(x + i, y + j, z + k) for i, j, k in corners], mat, light)
                )
    return faces


def paint(draw, blocks, left, top, width, height):
    f = geometry(blocks)
    xs, ys = zip(*(p for pts, _, _ in f for p in pts))
    scale = min((width - 12) / (max(xs) - min(xs)), (height - 10) / (max(ys) - min(ys)))
    ox = left + (width - scale * (min(xs) + max(xs))) / 2
    oy = top + (height - scale * (min(ys) + max(ys))) / 2
    for pts, mat, t in f:
        draw.polygon(
            [(round(ox + x * scale), round(oy + y * scale)) for x, y in pts],
            fill=tint(mat, t),
            outline=tint(mat, t * 0.9),
        )


def font(pt):
    for name in ["DejaVuSans.ttf", "/System/Library/Fonts/Supplemental/Arial.ttf"]:
        try:
            return ImageFont.truetype(name, pt)
        except OSError:
            pass
    return ImageFont.load_default(size=pt)


def sheet(directory, items, title, file, columns=3):
    cw, ch = 344, 238
    canvas = Image.new(
        "RGB",
        (columns * cw, 48 + ch * ((len(items) + columns - 1) // columns)),
        "#efede8",
    )
    draw = ImageDraw.Draw(canvas)
    draw.text((14, 9), title, font=font(23), fill="#242825")
    for n, (idx, label) in enumerate(items):
        l, t = n % columns * cw, 48 + n // columns * ch
        draw.rounded_rectangle(
            (l + 4, t + 3, l + cw - 4, t + ch - 3), radius=10, fill="#ffffff"
        )
        draw.text((l + 15, t + 12), label, font=font(18), fill="#252a28")
        path = directory / (idx + ".json")
        if not path.exists():
            draw.text(
                (l + 15, t + 55), "Чертёж отклонён", font=font(15), fill="#924038"
            )
            continue
        b = decode(path)
        w, h, d = size(b)
        draw.text(
            (l + 15, t + 37),
            f"{w} × {h} × {d}  ·  {len(b)}",
            font=font(13),
            fill="#52605a",
        )
        paint(draw, b, l + 4, t + 57, cw - 8, ch - 64)
    canvas.save(file)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path)
    parser.add_argument("suite", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--title", default="Text2Craft")
    parser.add_argument("--columns", type=int, default=3)
    args = parser.parse_args()
    with args.suite.open() as f:
        items = [(r["id"], r["id"]) for r in csv.DictReader(f, delimiter="\t")]
    sheet(args.directory, items, args.title, args.output, args.columns)
