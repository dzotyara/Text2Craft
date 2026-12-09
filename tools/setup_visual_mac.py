"""Install the optional Apple Silicon visual generator into one Minecraft game directory."""

import argparse
import hashlib
import os
import shutil
import subprocess
import tempfile
import urllib.request
from pathlib import Path

TRIPO_REPO = "https://huggingface.co/fernandotonon/QtMeshEditor-triposr-onnx/resolve/01b2f1add36601f964a89fd8a3159919ced4aa40"
CHECKSUMS = {
    "triposr_encoder_int8.onnx": "0439dd35121fde195e73f93b0d81113be67ef9c1caa1db6498ae6c16e12fe089",
    "triposr_decoder.onnx": "68ab06fb5ed4646c6dc15293ec83de62ba11d50294030795e860bea96cd81706",
}


def checksum(path):
    with path.open("rb") as stream:
        digest = hashlib.sha256()
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
        return digest.hexdigest()


def weights(directory, source, offline):
    directory.mkdir(exist_ok=True)
    for name, expected in CHECKSUMS.items():
        dest = directory / name
        if dest.exists() and checksum(dest) == expected:
            continue
        if not source and offline:
            raise SystemExit(f"Offline installation needs --weights for {name}")
        with tempfile.TemporaryDirectory(dir=directory) as tmp:
            stage = Path(tmp) / name
            if source:
                shutil.copyfile(source / name, stage)
            else:
                with (
                    urllib.request.urlopen(
                        f"{TRIPO_REPO}/{name}", timeout=120
                    ) as response,
                    stage.open("wb") as target,
                ):
                    shutil.copyfileobj(response, target)
            if checksum(stage) != expected:
                raise SystemExit(f"Checksum mismatch: {name}")
            os.replace(stage, dest)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("game_dir", type=Path)
    parser.add_argument("--uv", default="uv")
    parser.add_argument("--python", default="3.12")
    parser.add_argument(
        "--weights", type=Path, help="Directory containing both verified ONNX files"
    )
    parser.add_argument(
        "--offline",
        action="store_true",
        help="Use locally cached Python packages and reference model",
    )
    args = parser.parse_args()
    home = args.game_dir.expanduser().resolve() / "config/llmcraft/visual-generator"
    home.parent.mkdir(exist_ok=True, parents=True)
    offline = ["--offline"] if args.offline else []
    if not (home / "bin/python").exists():
        subprocess.run(
            [args.uv, "venv", *offline, "--python", args.python, str(home)], check=True
        )
    python = home / "bin/python"
    subprocess.run(
        [
            args.uv,
            "pip",
            "install",
            *offline,
            "--python",
            str(python),
            "mflux==0.24.0",
            "onnxruntime==1.32.0",
            "scipy==1.18.1",
        ],
        check=True,
    )
    env = dict(os.environ)
    if args.offline:
        env["HF_HUB_OFFLINE"] = "1"
    subprocess.run(
        [
            python,
            "-c",
            "import runpy,sys; runpy.run_path(sys.argv[1])['reference_weights'](sys.argv[2]=='1')",
            str(
                Path(__file__).resolve().parents[1]
                / "src/main/resources/assets/llmcraft/generator/visual_build.py"
            ),
            "1" if args.offline else "0",
        ],
        check=True,
        env=env,
    )
    weights(home / "weights", args.weights, args.offline)
    print(f"Visual generation installed in {home}")


if __name__ == "__main__":
    main()
