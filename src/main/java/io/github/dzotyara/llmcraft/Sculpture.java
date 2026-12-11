package io.github.dzotyara.llmcraft;

import com.google.gson.Gson;
import com.google.gson.JsonObject;

import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Declarative modelling tools shared by all subjects. There are no subject lookup tables. */
final class Sculpture {
    private static final List<String> KINDS =
            List.of(
                    "oval",
                    "box",
                    "tube",
                    "triangle",
                    "ring_x",
                    "ring_y",
                    "ring_z",
                    "cut",
                    "posts",
                    "walls",
                    "cylinder_x",
                    "cylinder_y",
                    "cylinder_z",
                    "cone_y",
                    "ridge_z");
    static final String BRIEF =
            """
            You are the art director for an iconic miniature voxel sculpture. Describe a specific recognizable silhouette for the requested subject. Work from big shapes to small shapes. Give concrete coordinates for centers, tips, paired attachment points and the outline of broad thin surfaces. X goes from front (-11) to back (+11), Z spans the left and right sides (-11..11), Y is height (0..18). Use the full available space in the appropriate directions. Detail how the forms TOUCH. Use only a few distinctive colors and clearly separate the limbs, holes and outline. Write 100-180 words of final build specifications for the modeler.
            """;
    static final String DESIGN =
            """
            You are a professional low-poly 3D modeler. Sculpt the subject named by the player. Compose a legible 3D silhouette from connected masses, tapered strokes and sloping triangular surfaces. Choose a clear pose. Use meaningful materials; show small distinguishing details in relief. Coordinates are XYZ in blocks: X runs lengthwise with the FRONT at NEGATIVE X, Y points UP from ground 0, Z is sideways with the symmetry plane at Z=0. Near and far sides are +Z and -Z. Work within X=-11..11, Y=0..18, Z=-11..11. Spread parts throughout the space; adjacent end points must touch or overlap. Build broad flat or swept shapes from multiple joined triangles with shared vertices. For curved shapes join several tapered strokes end to end. Make each important part visible outside the other volumes. Keep slender parts long enough to read. Bilateral parts: author ONE on the +Z side and set mirror=true to reflect across Z=0. Central body parts use mirror=false.
            Return JSON with "name" and "forms". Each form has "label", "kind", "material" (Minecraft block id), "mirror" (boolean), "points" (a flat integer array). For oval, box, ring_x, ring_y, ring_z and cut: points=[x0,y0,z0,x1,y1,z1] are OPPOSITE BOUNDS, not center and size. For tube: points=[x0,y0,z0,x1,y1,z1,startRadius,endRadius], radii 0..4, 0 means a single block. For triangle: points=[ax,ay,az,bx,by,bz,cx,cy,cz], THREE arbitrary corner points of a filled thin surface in space. Include 7..24 forms as the request needs. A mirror produces a second form. Keep paired pieces attached to the central assembly. Do not output commentary.
            posts places four corner posts; walls leaves the inside open; cylinder_x/y/z, cone_y, and ridge_z use two opposite bounds.
            """;
    static final JsonObject SCHEMA;

    static {
        var integer = Map.of("type", "integer", "minimum", -24, "maximum", 24);
        var ordinary =
                KINDS.stream().filter(k -> !k.equals("triangle") && !k.equals("tube")).toList();
        var forms =
                List.of(
                        formSchema(ordinary, 6, integer),
                        formSchema(List.of("triangle"), 9, integer),
                        formSchema(List.of("tube"), 8, integer));
        SCHEMA =
                new Gson()
                        .toJsonTree(
                                Map.of(
                                        "type",
                                        "object",
                                        "properties",
                                        Map.of(
                                                "name",
                                                Map.of(
                                                        "type",
                                                        "string",
                                                        "minLength",
                                                        1,
                                                        "maxLength",
                                                        48),
                                                "forms",
                                                Map.of(
                                                        "type",
                                                        "array",
                                                        "minItems",
                                                        1,
                                                        "maxItems",
                                                        24,
                                                        "items",
                                                        Map.of("anyOf", forms))),
                                        "required",
                                        List.of("name", "forms"),
                                        "additionalProperties",
                                        false))
                        .getAsJsonObject();
    }

    private static Map<String, Object> formSchema(List<String> kinds, int length, Object integer) {
        var fields = new java.util.LinkedHashMap<String, Object>();
        fields.put("label", Map.of("type", "string", "minLength", 1, "maxLength", 40));
        fields.put("kind", Map.of("enum", kinds));
        fields.put("material", Map.of("enum", StructureBlueprint.MATERIALS));
        fields.put("mirror", Map.of("type", "boolean"));
        fields.put(
                "points",
                Map.of("type", "array", "items", integer, "minItems", length, "maxItems", length));
        return Map.of(
                "type",
                "object",
                "properties",
                fields,
                "required",
                List.copyOf(fields.keySet()),
                "additionalProperties",
                false);
    }

    static StructureBlueprint build(JsonObject design, BuildSize.Hints hints) {
        var forms = design.getAsJsonArray("forms");
        if (forms == null || forms.isEmpty() || forms.size() > 24)
            throw new IllegalArgumentException("Expected 1..24 forms");
        var parts = new ArrayList<BuildScene.Part>();
        for (var element : forms) {
            var f = element.getAsJsonObject();
            String kind = f.get("kind").getAsString(),
                    mat = f.get("material").getAsString(),
                    label = f.get("label").getAsString();
            if (label.isBlank()
                    || label.length() > 40
                    || !KINDS.contains(kind)
                    || !StructureBlueprint.MATERIALS.contains(mat))
                throw new IllegalArgumentException("Invalid form or block");
            var values = f.getAsJsonArray("points");
            int required = kind.equals("triangle") ? 9 : kind.equals("tube") ? 8 : 6;
            if (values.size() != required)
                throw new IllegalArgumentException(kind + " needs " + required + " coordinates");
            int[] p = new int[required];
            for (int i = 0; i < p.length; i++) {
                p[i] = values.get(i).getAsBigDecimal().intValueExact();
                if (Math.abs(p[i]) > 24 || kind.equals("tube") && i >= 6 && (p[i] < 0 || p[i] > 4))
                    throw new IllegalArgumentException("Coordinate or radius outside limits");
            }
            parts.add(part(label, kind, mat, p));
            if (f.get("mirror").getAsBoolean()) {
                int[] mirror = p.clone();
                for (int i = 2; i < (kind.equals("triangle") ? 9 : 6); i += 3)
                    mirror[i] = -mirror[i];
                if (!java.util.Arrays.equals(p, mirror))
                    parts.add(part(label + " mirror", kind, mat, mirror));
            }
        }
        var result =
                BuildScene.sculpted(design.get("name").getAsString(), parts, hints).blueprint();
        hints.resolve(BuildSize.measured(result.blockIds().keySet()))
                .check(result.blockIds().keySet());
        return result;
    }

    private static BuildScene.Part part(String label, String kind, String mat, int[] p) {
        if (!kind.equals("triangle") && !kind.equals("tube")) {
            return new BuildScene.Part(
                    label,
                    kind.equals("oval") ? "ellipsoid" : kind,
                    mat,
                    new BuildScene.Range(p[0], p[3]),
                    new BuildScene.Range(p[1], p[4]),
                    new BuildScene.Range(p[2], p[5]));
        }
        Set<BlockPos> voxels = new HashSet<>();
        if (kind.equals("triangle")) {
            // Densely sample barycentric coordinates so thin oblique membranes have no holes.
            int steps =
                    2
                            * Math.max(
                                    1,
                                    Math.max(
                                            span(p, 0, 3), Math.max(span(p, 0, 6), span(p, 3, 6))));
            for (int a = 0; a <= steps; a++)
                for (int b = 0; b <= steps - a; b++) {
                    int c = steps - a - b;
                    voxels.add(
                            new BlockPos(
                                    blend(p, 0, a, b, c, steps),
                                    blend(p, 1, a, b, c, steps),
                                    blend(p, 2, a, b, c, steps)));
                }
        } else {
            int steps = 2 * Math.max(1, span(p, 0, 3));
            for (int i = 0; i <= steps; i++) {
                double t = (double) i / steps, r = (1 - t) * p[6] + t * p[7] + 0.51;
                double x = (1 - t) * p[0] + t * p[3],
                        y = (1 - t) * p[1] + t * p[4],
                        z = (1 - t) * p[2] + t * p[5];
                for (int a = (int) Math.ceil(x - r); a <= x + r; a++)
                    for (int b = (int) Math.ceil(y - r); b <= y + r; b++)
                        for (int c = (int) Math.ceil(z - r); c <= z + r; c++)
                            if ((a - x) * (a - x) + (b - y) * (b - y) + (c - z) * (c - z) <= r * r)
                                voxels.add(new BlockPos(a, b, c));
                voxels.add(
                        new BlockPos(
                                (int) Math.round(x), (int) Math.round(y), (int) Math.round(z)));
            }
        }
        return VoxelStencil.part(label, mat, voxels);
    }

    private static int span(int[] p, int a, int b) {
        return Math.max(
                Math.abs(p[a] - p[b]),
                Math.max(Math.abs(p[a + 1] - p[b + 1]), Math.abs(p[a + 2] - p[b + 2])));
    }

    private static int blend(int[] p, int k, int a, int b, int c, int steps) {
        return (int) Math.round((a * p[k] + b * p[k + 3] + c * p[k + 6]) / (double) steps);
    }
}
