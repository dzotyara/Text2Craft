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
    prompt = f"A museum-quality 3D sculpture: {subject}. A realistic, unmistakable depiction, anatomically and structurally coherent, rounded forms with detailed visible features. Entire subject shown side-on from a slightly elevated three-quarter angle. Show the full silhouette and all major appendages spread apart in a dramatic open pose. Rich solid material colors. Isolated against plain white without a plinth, background objects, or lettering."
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


def isolate(image):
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
    field = np.where(mask[:, :, None], rgb, 128).astype(np.uint8)
    crop = Image.fromarray(field[y:yy, x:xx])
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


def blueprint(density, colors, name):
    solid = density > 25.0
    labels, count = ndimage.label(solid, structure=np.ones((3, 3, 3)))
    if not count:
        raise ValueError("Empty reconstruction field")
    sizes = np.bincount(labels.ravel())[1:]
    solid = np.r_[False, sizes >= max(4, sizes.max() * 0.001)][labels]
    points = np.argwhere(solid)
    low = points.min(axis=0)
    span = points.max(axis=0) - low + 1
    # More exposed surface per occupied cell calls for finer detail at the same extent.
    exposed = (solid & ~ndimage.binary_erosion(solid)).sum()
    complexity = exposed / max(1, len(points) ** (2 / 3))
    target = int(np.clip(round(12 + 1.5 * complexity), 14, 24))
    palette = list(PALETTE)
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
        materials = material_indices(rgb)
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
    raise ValueError("Reconstruction exceeded blueprint limits")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--weights", type=Path, required=True)
    parser.add_argument("--request", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    request = json.loads(args.request.read_text(encoding="utf-8"))
    image = render(load_model(), request["prompt"], request["seed"])
    density, colors = Reconstructor(args.weights).field(image)
    name = " ".join(request["prompt"].split())[:44] or "Sculpture"
    args.output.write_text(blueprint(density, colors, name), encoding="utf-8")


if __name__ == "__main__":
    main()
