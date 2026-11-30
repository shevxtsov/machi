"""Checks a Machi city scene in Blender: name conventions, snow layers and budgets.

Usage:
    blender -b scene.blend -P tools/blender/validate_scene.py
    blender -b -P tools/blender/validate_scene.py -- --gltf app/src/main/assets/cities/osaka/scene.glb

Options (after "--"):
    --gltf PATH   import a .glb/.gltf into an empty scene first; its size is checked too
    --glb PATH    exported file to check against the size budget (default: the --gltf file)

Exit code 0 when every check passes, 1 otherwise. Warnings do not fail the run.

Checks (see the spec, "Города и ассеты"):
  * every material in use starts with a known prefix (M_Building_, M_Roof_, M_Ground_,
    M_Road_, M_Foliage_ [incl. M_Foliage_Sakura_], M_Emissive_Window_/Sign_/Lamp_,
    M_Water_, M_Base_) or is exactly M_Snow;
  * snow layers exist: SNOW_ROOF_<n> and SNOW_GROUND_<n>, made only of M_Snow, and M_Snow
    is not used anywhere else (it would be visible without snow);
  * the FX_PRECIP_VOLUME box exists;
  * budgets: triangles <= 150 000 (snow <= 15 000), draws (mesh x material) <= 120,
    materials <= 16, at most 2 textures of at most 1024 x 1024, .glb <= 15 MB;
  * units are metres and the block is centred on the origin.
"""
import argparse
import os
import re
import sys

import bpy
from mathutils import Vector

MATERIAL_PREFIXES = (
    "M_Building_", "M_Roof_", "M_Ground_", "M_Road_", "M_Foliage_",
    "M_Emissive_Window_", "M_Emissive_Sign_", "M_Emissive_Lamp_", "M_Water_", "M_Base_",
)
SNOW_MATERIAL = "M_Snow"
SNOW_NODE = re.compile(r"^SNOW_(ROOF|GROUND)_\d+$")
PRECIP_VOLUME = "FX_PRECIP_VOLUME"

BUDGET_TRIANGLES = 150_000
BUDGET_SNOW_TRIANGLES = 15_000
BUDGET_DRAWS = 120
BUDGET_MATERIALS = 16
BUDGET_TEXTURES = 2
BUDGET_TEXTURE_SIZE = 1024
BUDGET_GLB_MB = 15.0


def parse_args():
    argv = sys.argv[sys.argv.index("--") + 1:] if "--" in sys.argv else []
    p = argparse.ArgumentParser(prog="validate_scene.py")
    p.add_argument("--gltf")
    p.add_argument("--glb")
    return p.parse_args(argv)


class Report:
    def __init__(self):
        self.errors = []
        self.warnings = []
        self.rows = []

    def error(self, msg):
        self.errors.append(msg)

    def warn(self, msg):
        self.warnings.append(msg)

    def row(self, name, value, limit=None):
        ok = limit is None or value <= limit
        self.rows.append((name, value, limit, ok))
        if not ok:
            self.error("%s: %s > %s" % (name, value, limit))

    def print(self):
        print("\n=== Machi scene validation ===")
        for name, value, limit, ok in self.rows:
            print("  %-26s %10s %s %s" % (name, value, "" if limit is None else "/ %s" % limit, "" if ok else "  <-- over budget"))
        for w in self.warnings:
            print("WARNING: " + w)
        for e in self.errors:
            print("ERROR:   " + e)
        print("RESULT:  %s\n" % ("OK" if not self.errors else "FAILED (%d errors)" % len(self.errors)))


def import_gltf(path):
    bpy.ops.wm.read_factory_settings(use_empty=True)
    bpy.ops.import_scene.gltf(filepath=os.path.abspath(path))


def material_ok(name):
    return name == SNOW_MATERIAL or name.startswith(MATERIAL_PREFIXES)


def used_materials(obj, mesh):
    """Material names actually used by the faces of an evaluated mesh."""
    names = set()
    slots = obj.material_slots
    for poly in mesh.polygons:
        idx = poly.material_index
        mat = slots[idx].material if idx < len(slots) else None
        names.add(mat.name if mat else "<none>")
    return names


def images_of(material):
    found = set()
    if material and material.node_tree:
        for node in material.node_tree.nodes:
            if node.type == "TEX_IMAGE" and node.image:
                found.add(node.image)
    return found


def validate(report, glb_path):
    scene = bpy.context.scene
    depsgraph = bpy.context.evaluated_depsgraph_get()

    triangles = snow_triangles = draws = 0
    all_used = set()
    snow_roof = snow_ground = 0
    images = set()
    min_xyz = [float("inf")] * 3
    max_xyz = [float("-inf")] * 3

    for obj in scene.objects:
        if obj.type != "MESH":
            if obj.name.startswith("SNOW_"):
                report.error("%s is not a mesh" % obj.name)
            continue
        eval_obj = obj.evaluated_get(depsgraph)
        mesh = eval_obj.to_mesh()
        try:
            mesh.calc_loop_triangles()
            tris = len(mesh.loop_triangles)
            mats = used_materials(obj, mesh)
            for corner in obj.bound_box:
                world = obj.matrix_world @ Vector(corner)
                for i in range(3):
                    min_xyz[i] = min(min_xyz[i], world[i])
                    max_xyz[i] = max(max_xyz[i], world[i])
        finally:
            eval_obj.to_mesh_clear()

        triangles += tris
        draws += len(mats)
        all_used |= mats
        for slot in obj.material_slots:
            if slot.material and slot.material.name in mats:
                images |= images_of(slot.material)

        is_snow_node = obj.name.startswith("SNOW_")
        if is_snow_node:
            snow_triangles += tris
            if not SNOW_NODE.match(obj.name):
                report.error("snow node %r must be named SNOW_ROOF_<n> or SNOW_GROUND_<n>" % obj.name)
            if obj.name.startswith("SNOW_ROOF_"):
                snow_roof += 1
            elif obj.name.startswith("SNOW_GROUND_"):
                snow_ground += 1
            if mats != {SNOW_MATERIAL}:
                report.error("%s must use only %s, uses %s" % (obj.name, SNOW_MATERIAL, sorted(mats)))
        elif SNOW_MATERIAL in mats:
            report.error("%s uses %s but is not a SNOW_* node: that snow would always be visible"
                         % (obj.name, SNOW_MATERIAL))
        if obj.name == PRECIP_VOLUME:
            report.warn("%s is a mesh: the app keeps it out of the scene, an empty box is enough" % PRECIP_VOLUME)

    for name in sorted(all_used):
        if not material_ok(name):
            report.error("material %r does not follow the naming convention" % name)
        if re.search(r"\.\d{3}$", name):
            report.warn("material %r looks like a Blender duplicate (.001)" % name)
    unused = sorted(m.name for m in bpy.data.materials if m.users and m.name not in all_used)
    if unused:
        report.warn("materials assigned but not used by any face: %s" % ", ".join(unused))

    if snow_roof == 0:
        report.error("no SNOW_ROOF_* nodes (run snow_caps.py)")
    if snow_ground == 0:
        report.error("no SNOW_GROUND_* nodes (run snow_caps.py)")
    if PRECIP_VOLUME not in scene.objects:
        report.error("no %s box" % PRECIP_VOLUME)

    report.row("triangles", triangles, BUDGET_TRIANGLES)
    report.row("snow triangles", snow_triangles, BUDGET_SNOW_TRIANGLES)
    report.row("draws (mesh x material)", draws, BUDGET_DRAWS)
    report.row("materials", len(all_used), BUDGET_MATERIALS)
    report.row("textures", len(images), BUDGET_TEXTURES)
    report.row("snow nodes (roof/ground)", "%d/%d" % (snow_roof, snow_ground))
    for img in images:
        w, h = img.size
        if max(w, h) > BUDGET_TEXTURE_SIZE:
            report.error("texture %s is %dx%d, limit %d" % (img.name, w, h, BUDGET_TEXTURE_SIZE))

    units = scene.unit_settings
    if units.system != "METRIC" or abs(units.scale_length - 1.0) > 1e-6:
        report.warn("scene units are %s x %.3f, expected metres" % (units.system, units.scale_length))
    if triangles:
        size_x, size_y = max_xyz[0] - min_xyz[0], max_xyz[1] - min_xyz[1]
        cx, cy = (max_xyz[0] + min_xyz[0]) / 2, (max_xyz[1] + min_xyz[1]) / 2
        report.row("size x/y/z, m", "%.0f/%.0f/%.0f" % (size_x, size_y, max_xyz[2] - min_xyz[2]))
        if abs(cx) > 0.1 * size_x or abs(cy) > 0.1 * size_y:
            report.warn("block centre is at (%.1f, %.1f): the origin should be the centre of the block" % (cx, cy))

    if glb_path:
        mb = os.path.getsize(glb_path) / 1e6
        report.row("glb size, MB", round(mb, 2), BUDGET_GLB_MB)


def main():
    args = parse_args()
    if args.gltf:
        import_gltf(args.gltf)
    report = Report()
    validate(report, args.glb or args.gltf)
    report.print()
    sys.exit(1 if report.errors else 0)


main()
