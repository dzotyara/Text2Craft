"""Draw a repeatable sample of prompts and a separate rubric for its reviewer."""

import argparse
import csv
import random
from pathlib import Path


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path)
    parser.add_argument("--seed", type=int, required=True)
    parser.add_argument("--count", type=int, default=24)
    default_pool = (
        Path(__file__).resolve().parents[1]
        / "src/test/resources/quality/prompt-pool.tsv"
    )
    parser.add_argument("--pool", type=Path, default=default_pool)
    args = parser.parse_args()
    with args.pool.open() as f:
        rows = list(csv.DictReader(f, delimiter="\t"))
    if not 1 <= args.count <= len(rows):
        parser.error(f"count must be between 1 and {len(rows)}")
    cases = random.Random(args.seed).sample(rows, args.count)
    args.directory.mkdir(exist_ok=True, parents=True)
    with (
        (args.directory / "prompts.tsv").open("w", newline="") as prompts,
        (args.directory / "rubric.tsv").open("w", newline="") as rubric,
    ):
        p = csv.writer(prompts, delimiter="\t", lineterminator="\n")
        r = csv.writer(rubric, delimiter="\t", lineterminator="\n")
        p.writerow(["id", "split", "subject", "size", "material", "prompt"])
        r.writerow(["id", "required visible features"])
        for row in cases:
            p.writerow([row["id"], "random", row["id"], "-", "-", row["prompt"]])
            r.writerow([row["id"], row["required visible features"]])


if __name__ == "__main__":
    main()
