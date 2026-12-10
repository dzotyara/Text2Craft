"""Generate a reference locally, reconstruct its density field, and serialize editable voxel parts."""

import argparse
import base64
import json
from pathlib import Path

import numpy as np
from PIL import Image
from scipy import ndimage

PALETTE = {
    "white_concrete": (214, 216, 218),
    "quartz_block": (234, 229, 222),
    "light_gray_concrete": (125, 125, 115),
    "gray_concrete": (58, 62, 65),
    "black_concrete": (17, 19, 23),
    "stone": (126, 125, 125),
    "iron_block": (205, 205, 202),
    "red_concrete": (144, 36, 35),
    "orange_concrete": (226, 97, 9),
    "yellow_concrete": (243, 193, 30),
    "gold_block": (247, 214, 65),
    "green_concrete": (74, 92, 37),
    "lime_concrete": (96, 170, 23),
    "moss_block": (87, 109, 48),
    "emerald_block": (33, 183, 99),
    "cyan_concrete": (21, 119, 136),
    "blue_concrete": (45, 50, 148),
    "light_blue_concrete": (44, 144, 191),
    "purple_concrete": (104, 33, 153),
    "magenta_concrete": (169, 48, 159),
    "pink_concrete": (214, 101, 142),
    "brown_concrete": (98, 66, 38),
    "oak_planks": (163, 132, 81),
    "spruce_planks": (109, 80, 48),
    "birch_planks": (196, 180, 132),
    "copper_block": (183, 109, 78),
    "glass": (180, 217, 220),
    "sandstone": (215, 204, 154),
}


def reference_weights(offline):
    from huggingface_hub import snapshot_download

    return snapshot_download(
        "black-forest-labs/FLUX.2-klein-4B",
        revision="e7b7dc27f91deacad38e78976d1f2b499d76a294",
        allow_patterns=["text_encoder/*", "tokenizer/*", "transformer/*", "vae/*"],
        local_files_only=offline,
    )


def load_model():
    from mflux.models.common.config.model_config import AVAILABLE_MODELS
    from mflux.models.flux2.variants import Flux2Klein

    weights = reference_weights(True)
    return Flux2Klein(
        model_config=AVAILABLE_MODELS["flux2-klein-4b"], model_path=weights, quantize=4
    )


def render(model, subject, seed=42):
    prompt = (
        f"{subject} "
        "A studio product photograph of one recognizable, physical, solid-colored miniature. "
        "Straight-on orthographic broadside view showing its defining outline at full length, "
        "without foreshortening. Preserve relative lengths and the shape of the empty spaces. "
        "Simplify fine repeated elements into a few separated, visibly thick members with "
        "clean white gaps. Show the real object from edge to edge, centered on seamless pure "
        "white, evenly lit, no shadows, extra objects, text or stand."
    )
    image = model.generate_image(
        seed=seed,
        prompt=prompt,
        width=512,
        height=512,
        guidance=1.0,
        num_inference_steps=4,
        scheduler="flow_match_euler_discrete",
    )
    return image.image.convert("RGB")


def foreground(image):
    rgb = np.asarray(image.convert("RGB"), dtype=np.float32)
    corners = [rgb[:12, :12], rgb[:12, -12:], rgb[-12:, :12], rgb[-12:, -12:]]
    bg = np.median(np.concatenate([c.reshape(-1, 3) for c in corners]), axis=0)
    foreground = np.linalg.norm(rgb - bg, axis=2) > 28
    labels, count = ndimage.label(foreground)
    if count == 0:
        raise ValueError("Empty reference image")
    sizes = np.bincount(labels.ravel())[1:]
    keep = np.r_[False, sizes > max(12, sizes.max() * 0.003)]
    mask = keep[labels]
    if mask.sum() < 100:
        raise ValueError("No substantial foreground")
    pos = np.argwhere(mask)
    (y, x), (yy, xx) = pos.min(axis=0), pos.max(axis=0) + 1
    return rgb[y:yy, x:xx], mask[y:yy, x:xx]


def isolate(image):
    rgb, mask = foreground(image)
    crop = Image.fromarray(np.where(mask[:, :, None], rgb, 128).astype(np.uint8))
    crop.thumbnail((435, 435), Image.Resampling.LANCZOS)
    canvas = Image.new("RGB", (512, 512), (128, 128, 128))
    canvas.paste(crop, ((512 - crop.width) // 2, (512 - crop.height) // 2))
    return np.asarray(canvas, dtype=np.float32).transpose(2, 0, 1)[None, ...] / 255.0


class Reconstructor:
    def __init__(self, weights):
        import onnxruntime as rt

        rt.disable_telemetry_events()
        opts = rt.SessionOptions()
        opts.intra_op_num_threads = 4
        providers = ["CPUExecutionProvider"]
        self.encoder = rt.InferenceSession(
            str(weights / "triposr_encoder_int8.onnx"), opts, providers=providers
        )
        self.decoder = rt.InferenceSession(
            str(weights / "triposr_decoder.onnx"), opts, providers=providers
        )

    def field(self, image, resolution=72):
        inputs = {self.encoder.get_inputs()[0].name: isolate(image)}
        codes = self.encoder.run(None, inputs)[0]
        axis = np.linspace(-0.87, 0.87, resolution, dtype=np.float32)
        points = np.stack(
            np.meshgrid(axis, axis, axis, indexing="ij"), axis=-1
        ).reshape(-1, 3)
        density = []
        colors = []
        scene_name, points_name = [i.name for i in self.decoder.get_inputs()]
        for start in range(0, len(points), 8192):
            d, c = self.decoder.run(
                None,
                {scene_name: codes, points_name: points[None, start : start + 8192]},
            )
            density.append(d.ravel())
            colors.append(c.reshape(-1, 3))
        shape = (resolution,) * 3
        # The radiance field is Z-up. Rotate it into Minecraft's Y-up frame.
        density = (
            np.concatenate(density).reshape(shape).transpose(1, 2, 0)[::-1, :, ::-1]
        )
        colors = (
            np.concatenate(colors)
            .reshape(shape + (3,))
            .transpose(1, 2, 0, 3)[::-1, :, ::-1]
        )
        return density, colors


def material_indices(colors):
    palette = np.array(list(PALETTE.values()), dtype=np.float32)
    colors = np.clip(colors * 255, 0, 255)
    delta = colors[:, None, :] - palette[None, :, :]
    lightness = delta.mean(axis=-1)
    # Match hue under soft light, retaining brightness for the neutral materials.
    return (
        ((delta - lightness[:, :, None]) ** 2).sum(axis=-1) + 1.8 * lightness**2
    ).argmin(axis=1)


def component(material, points, size):
    low = points.min(axis=0)
    high = points.max(axis=0)
    w, h, d = high - low + 1
    x, y, z = (points - low).T
    bits = np.zeros(w * h * d, dtype=np.uint8)
    bits[x + w * (y + h * z)] = 1
    center = points.mean(axis=0) / np.maximum(1, size - 1)
    location = " ".join(
        (
            ["left", "middle", "right"][min(2, int(center[0] * 3))],
            ["low", "middle", "upper"][min(2, int(center[1] * 3))],
            ["front", "center", "rear"][min(2, int(center[2] * 3))],
        )
    )
    label = location + " " + material.replace("_", " ")
    return dict(
        label=label,
        shape="stencil",
        material=material,
        **{k: [int(a), int(b)] for k, a, b in zip("xyz", low, high)},
        stencil={
            "w": int(w),
            "h": int(h),
            "d": int(d),
            "bits": base64.b64encode(
                np.packbits(bits, bitorder="little").tobytes().rstrip(b"\0")
            ).decode(),
        },
    )


def pack(dims, kept, materials, name):
    palette = list(PALETTE)
    parts = []
    for index in np.unique(materials):
        group = np.zeros(dims, dtype=bool)
        group.flat[kept[materials == index]] = True
        labels, count = ndimage.label(group, structure=np.ones((3, 3, 3)))
        sizes = np.bincount(labels.ravel())
        small = []
        for n in range(1, count + 1):
            pts = np.argwhere(labels == n)
            if sizes[n] < 6:
                small.append(pts)
            else:
                parts.append(component(palette[index], pts, dims))
        if small:
            parts.append(component(palette[index], np.concatenate(small), dims))
    result = {"version": 2, "name": name, "parts": parts}
    encoded = json.dumps(result, separators=(",", ":"), ensure_ascii=False)
    if len(encoded.encode()) < 15800 and len(parts) <= 128:
        return encoded
    return None


def resize_plane(plane, width, height):
    return np.asarray(
        Image.fromarray(plane.astype(np.float32)).resize(
            (int(width), int(height)), Image.Resampling.BOX
        )
    )


def orient_field(solid, colors, mask):
    """Align the best horizontal field projection to the reference, allowing either facing."""
    bounds = ndimage.find_objects(solid.astype(np.uint8))[0]
    solid, colors = solid[bounds], colors[bounds]
    target = resize_plane(mask, 64, 64) > 0.3
    target_outer = ndimage.binary_fill_holes(target)
    best, alignment = 0.0, None
    for axis in (0, 2):
        volume = solid if axis == 0 else solid.transpose(2, 1, 0)
        rgb = colors if axis == 0 else colors.transpose(2, 1, 0, 3)
        profile = volume.any(axis=2).T[::-1]
        projected = resize_plane(profile, 64, 64) > 0.3
        # A silhouette alone cannot distinguish the broad face from a narrow edge
        # after stretching them to the same image dimensions.
        relative_aspect = (profile.shape[1] / profile.shape[0]) / (
            mask.shape[1] / mask.shape[0]
        )
        aspect_match = min(relative_aspect, 1 / relative_aspect)
        for flip in (False, True):
            visible = projected[:, ::-1] if flip else projected
            overlap = (target & visible).sum() / max(1, (target | visible).sum())
            outer = ndimage.binary_fill_holes(visible)
            outer_match = (outer & target_outer).sum() / max(
                1, (outer | target_outer).sum()
            )
            score = (0.4 * overlap + 0.6 * outer_match) * aspect_match**0.35
            if score > best:
                best = score
                alignment = (volume[::-1], rgb[::-1]) if flip else (volume, rgb)
    return alignment if best >= 0.48 else None


def parallel_strokes(mask, columns, rows):
    """Decimate long parallel sub-cell strokes at their measured locations on the output grid."""
    height, width = mask.shape
    cell_w, cell_h = width / columns, height / rows
    # Runs narrow enough to alias within one output column.
    broad = ndimage.binary_opening(
        mask, structure=np.ones((1, max(2, round(cell_w * 0.6))), bool)
    )
    fine = mask & ~broad
    long_runs = ndimage.binary_opening(
        fine, structure=np.ones((max(3, round(2.5 * cell_h)), 1), bool)
    )
    labels, _ = ndimage.label(long_runs, structure=np.ones((3, 3), bool))
    runs = []
    for label, (ys, xs) in enumerate(ndimage.find_objects(labels), 1):
        if xs.stop - xs.start > cell_w:
            continue
        x = min(columns - 1, int((xs.start + xs.stop) / (2 * cell_w)))
        runs.append((ys.stop - ys.start, x, ys, xs, label))
    if len(runs) < 3:
        return np.zeros_like(mask), []
    removed = np.zeros_like(mask)
    strokes = []
    for _, x, ys, xs, label in sorted(runs, key=lambda run: -run[0]):
        region = labels[ys, xs] == label
        removed[ys, xs] |= region
        lo = max(0, int(ys.start / cell_h))
        hi = min(rows, int((ys.stop - 1) / cell_h) + 1)
        if any(
            abs(x - col) < 2 and max(start, lo) < min(stop, hi)
            for col, start, stop, *_ in strokes
        ):
            continue
        strokes.append((x, lo, hi, ys, xs, region))
    return removed, strokes


def reference_cells(mask, rgb, w, h):
    """Sample opaque material and air independently of the neutral image background."""
    coverage = resize_plane(mask, w, h)
    channels = [
        resize_plane(channel * mask, w, h) for channel in rgb.transpose(2, 0, 1)
    ]
    color = np.stack(channels, axis=-1) / np.maximum(coverage[..., None], 1e-6) / 255
    vertical, lines = parallel_strokes(mask, w, h)
    horizontal, bars = parallel_strokes(mask.T, h, w)
    visible = resize_plane(mask & ~(vertical | horizontal.T), w, h) >= 0.33
    strands = []
    for transpose, target, shades, pixels, runs in (
        (False, visible, color, rgb, lines),
        (True, visible.T, color.transpose(1, 0, 2), rgb.transpose(1, 0, 2), bars),
    ):
        for col, lo, hi, ys, xs, region in runs:
            empty = ~target[lo:hi, col]
            samples = pixels[ys, xs][region]
            ink = samples[samples.mean(axis=-1) <= np.median(samples.mean(axis=-1))]
            shades[lo:hi, col][empty] = ink.mean(axis=0) / 255
            along = np.flatnonzero(empty) + lo
            if len(along):
                across = np.full_like(along, col)
                x, y = (along, h - 1 - across) if transpose else (across, h - 1 - along)
                strands.append((x, y))
            target[lo:hi, col] = True
    return visible[::-1].T, color[::-1].transpose(1, 0, 2), strands


def guided_grid(volume, colors, mask, rgb, longest):
    # Reference X/Y establishes lengths and openings; depth comes from the fitted 3D field.
    height, width = mask.shape
    scale = longest / max(height, width)
    w, h = np.maximum(1, np.rint([width * scale, height * scale]).astype(int))
    z_scale = min(w / volume.shape[0], h / volume.shape[1])
    d = int(np.clip(round(volume.shape[2] * z_scale), 1, 24))
    dims = np.array([w, h, d])
    visible, reference_rgb, strands = reference_cells(mask, rgb, w, h)
    points = np.argwhere(volume)
    cells = points * dims // volume.shape
    ix = np.ravel_multi_index(tuple(cells.T), tuple(dims))
    count = np.bincount(ix, minlength=w * h * d).reshape(tuple(dims))
    occupied = count >= max(1, 0.12 * np.prod(np.array(volume.shape) / dims))
    source = occupied.any(axis=2)
    if not source.any():
        return None
    depth = np.arange(d)
    center = (occupied * depth).sum(axis=2) / np.maximum(1, occupied.sum(axis=2))
    thickness = occupied.sum(axis=2)
    neighbors = tuple(ndimage.distance_transform_edt(~source, return_indices=True)[1])
    center = center[neighbors]
    local_radius = np.maximum(0, ndimage.distance_transform_edt(visible) - 0.75)
    radius = np.minimum(local_radius, (thickness[neighbors] - 1) / 2)
    inferred = np.abs(depth - center.round()[:, :, None]) <= radius[:, :, None]
    occupied = visible[:, :, None] & np.where(source[:, :, None], occupied, inferred)
    # A thin line in the reference should remain one voxel across the depth as well.
    # Interpolate between attachment depths so a continuous filament stays connected.
    for x, y in strands:
        z = np.rint(
            np.linspace(center[x[0], y[0]], center[x[-1], y[-1]], len(x))
        ).astype(int)
        occupied[x, y, :] = False
        occupied[x, y, z] = True
    indices = np.flatnonzero(occupied)
    if not 0 < len(indices) <= 4096:
        return None
    xyz = np.unravel_index(indices, tuple(dims))
    observed = reference_rgb[xyz[:2]]
    field_color = np.stack(
        [
            np.bincount(ix, weights=channel, minlength=w * h * d)[indices]
            for channel in colors[tuple(points.T)].T
        ],
        axis=-1,
    ) / np.maximum(1, count.ravel()[indices, None])
    # Retain depth shading where the field observed color. Newly restored strokes
    # only have a color measurement from the reference.
    blend = np.where(count.ravel()[indices, None] > 0, 0.20, 0.0)
    return dims, indices, material_indices(observed * (1 - blend) + field_color * blend)


def blueprint(density, colors, name, image=None):
    solid = density > 25.0
    labels, count = ndimage.label(solid, structure=np.ones((3, 3, 3)))
    if not count:
        raise ValueError("Empty reconstruction field")
    sizes = np.bincount(labels.ravel())[1:]
    solid = np.r_[False, sizes >= max(4, sizes.max() * 0.001)][labels]
    if not solid.any():
        raise ValueError("No substantial reconstruction component")
    exposed = (solid & ~ndimage.binary_erosion(solid)).sum()
    complexity = exposed / solid.sum() ** (2 / 3)
    target = int(np.clip(round(12 + 1.5 * complexity), 14, 24))
    if image is not None:
        rgb, mask = foreground(image)
        alignment = orient_field(solid, colors, mask)
        if alignment is not None:
            perimeter = np.count_nonzero(mask & ~ndimage.binary_erosion(mask))
            detail_target = 24 if perimeter / np.sqrt(mask.sum()) > 7 else target
            for longest in range(detail_target, 11, -1):
                grid = guided_grid(*alignment, mask, rgb, longest)
                if grid is not None:
                    encoded = pack(*grid, name)
                    if encoded:
                        return encoded
    points = np.argwhere(solid)
    low = points.min(axis=0)
    span = points.max(axis=0) - low + 1
    value = colors[tuple(points.T)]
    for longest in range(target, 5, -1):
        dims = np.maximum(1, np.rint(span / span.max() * longest).astype(int))
        cell = ((points - low) * dims // span).T
        linear = np.ravel_multi_index(tuple(cell), tuple(dims))
        counts = np.bincount(linear, minlength=int(dims.prod()))
        min_count = max(1, int(0.15 * np.prod(span / dims)))
        kept = np.flatnonzero(counts >= min_count)
        if not len(kept) or len(kept) > 4096:
            continue
        rgb = np.stack(
            [
                np.bincount(linear, weights=v, minlength=len(counts))[kept]
                / counts[kept]
                for v in value.T
            ],
            axis=-1,
        )
        encoded = pack(dims, kept, material_indices(rgb), name)
        if encoded:
            return encoded
    raise ValueError("Reconstruction exceeded blueprint limits")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--weights", type=Path, required=True)
    parser.add_argument("--request", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    request = json.loads(args.request.read_text(encoding="utf-8"))
    image = render(
        load_model(), request.get("brief") or request["prompt"], request["seed"]
    )
    density, colors = Reconstructor(args.weights).field(image)
    name = " ".join(request["prompt"].split())[:44] or "Sculpture"
    args.output.write_text(blueprint(density, colors, name, image), encoding="utf-8")


if __name__ == "__main__":
    main()
