"""Regression fixtures for sampling fine structures with a bounded Minecraft grid."""

import sys
import unittest
from pathlib import Path

import numpy as np

sys.path.insert(
    0,
    str(
        Path(__file__).resolve().parents[1]
        / "src/main/resources/assets/llmcraft/generator"
    ),
)
import visual_build as visual


class ReferenceSamplingTest(unittest.TestCase):
    def test_subcell_parallel_strokes_are_separate_and_connected(self):
        mask = np.zeros((240, 240), bool)
        mask[10:20, 10:230] = mask[220:230, 10:230] = True
        mask[20:220, 25:220:7] = True
        rgb = np.full((240, 240, 3), 30, dtype=np.float32)
        for silhouette in (mask, mask.T):
            volume = np.ones((24, 24, 5), bool)
            color = np.full((*volume.shape, 3), 0.1, dtype=np.float32)
            dims, cells, _ = visual.guided_grid(volume, color, silhouette, rgb, 24)
            solid = np.zeros(dims, bool)
            solid.flat[cells] = True
            if silhouette is mask:
                cross = solid[:, 12, :]
            else:
                cross = solid[12, :, :]
            visible = np.flatnonzero(cross.any(axis=1))
            self.assertGreaterEqual(len(visible), 3)
            self.assertTrue(np.all(np.diff(visible) >= 2))
            self.assertTrue(np.all(cross[visible].sum(axis=1) == 1))
            self.assertEqual(visual.ndimage.label(solid, np.ones((3, 3, 3)))[1], 1)

    def test_projected_extension_and_measured_depth(self):
        solid = np.zeros((16, 12, 8), bool)
        solid[3:12, 2:10, 1:7] = True
        mask = np.zeros((120, 160), bool)
        mask[20:100, 30:120] = True
        mask[30:50, :40] = True
        rgb = np.zeros((*mask.shape, 3), dtype=np.float32)
        dims, cells, _ = visual.guided_grid(
            solid, np.zeros((*solid.shape, 3)), mask, rgb, 16
        )
        result = np.zeros(dims, bool)
        result.flat[cells] = True
        self.assertTrue(result[0, 7:9].any())
        self.assertGreater(result[7, 5].sum(), result[0, 7].sum())
        self.assertFalse(result[0, 0].any())

    def test_mismatched_projection_and_empty_density(self):
        mask = np.eye(80, dtype=bool)
        solid = np.ones((10, 10, 10), bool)
        self.assertIsNone(visual.orient_field(solid, np.zeros((*solid.shape, 3)), mask))
        with self.assertRaises(ValueError):
            visual.blueprint(np.zeros((10, 10, 10)), np.zeros((10, 10, 10, 3)), "empty")


if __name__ == "__main__":
    unittest.main()
