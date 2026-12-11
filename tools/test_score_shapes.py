import unittest

from score_shapes import score


def assess(subject, blocks):
    return score({"subject": subject, "size": "-", "material": "-"}, blocks)


class ShapeScoreTests(unittest.TestCase):
    def test_solid_pillar_has_no_dragon_features(self):
        pillar = {
            (x, y, z): "obsidian" for x in range(5) for y in range(24) for z in range(5)
        }
        checks = assess("dragon", pillar)
        self.assertTrue(checks.pop("connected main structure"))
        self.assertFalse(any(checks.values()))
        narrow = {(0, y, 0): "stone" for y in range(6)}
        self.assertTrue(all(assess("column", narrow).values()))

    def test_tailplane_must_extend_beyond_the_fuselage(self):
        fuselage = {(x, 0, z): "stone" for z in range(12) for x in range(5, 8)}
        fuselage.update({(x, 0, 5): "stone" for x in range(13)})
        self.assertFalse(all(assess("airplane", fuselage).values()))
        fuselage.update({(x, 0, 11): "stone" for x in range(3, 10)})
        self.assertTrue(all(assess("airplane", fuselage).values()))

    def test_arch_needs_clearance_through_its_entire_depth(self):
        arch = {
            (x, y, z): "sandstone"
            for x in range(7)
            for y in range(6)
            for z in range(3)
            if x in (0, 6) or y == 5
        }
        self.assertTrue(all(assess("arch", arch).values()))
        rotated = {(z, y, 6 - x): mat for (x, y, z), mat in arch.items()}
        self.assertTrue(all(assess("arch", rotated).values()))
        arch[3, 0, 1] = "sandstone"
        self.assertFalse(all(assess("arch", arch).values()))
