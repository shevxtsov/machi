"""Builds the snow layers of a Machi city scene in Blender.

Roofs: faces of M_Roof* materials whose normal points up (z > 0.7) are copied, given a
thickness of ~0.15 m and the material M_Snow; one object per source object, named
SNOW_ROOF_<n>. Ground: snow patches (irregular octagons) are scattered over the up-facing
faces of M_Ground* / M_Road* that are open to the sky; they are grouped by quadrant into
SNOW_GROUND_<n>. The app shows SNOW_ROOF_* below 0 °C and adds SNOW_GROUND_* in heavy
snow (M4); the origin of every snow object is at its bottom centre, so it can grow in
height from 0 to 1 while parked (M5).

Usage:
    blender -b scene.blend -P tools/blender/snow_caps.py -- --replace --save
    blender -b -P tools/blender/snow_caps.py -- --gltf in.glb --replace --export out.glb

Options (after "--"):
    --thickness M   roof snow thickness, metres (default 0.15)
    --patches N     number of ground patches (default 60)
    --seed N        random seed for patches (default 1)
    --replace       delete existing SNOW_ROOF_* / SNOW_GROUND_* first
    --gltf PATH     import a .glb/.gltf into an empty scene first
    --save          save the .blend in place
    --export PATH   export the result as .glb
"""
import argparse
import math
import os
import random
import sys

import bmesh
import bpy
from mathutils import Matrix, Vector

UP_Z = 0.7
SNOW_MATERIAL = "M_Snow"
ROOF_PREFIX = "M_Roof"
GROUND_PREFIXES = ("M_Ground", "M_Road")
BUDGET_SNOW_TRIANGLES = 15_000


def parse_args():
    argv = sys.argv[sys.argv.index("--") + 1:] if "--" in sys.argv else []
    p = argparse.ArgumentParser(prog="snow_caps.py")
    p.add_argument("--thickness", type=float, default=0.15)
    p.add_argument("--patches", type=int, default=60)
    p.add_argument("--seed", type=int, default=1)
    p.add_argument("--replace", action="store_true")
    p.add_argument("--gltf")
    p.add_argument("--save", action="store_true")
    p.add_argument("--export")
    return p.parse_args(argv)


def snow_material():
    mat = bpy.data.materials.get(SNOW_MATERIAL)
    if mat is None:
        mat = bpy.data.materials.new(SNOW_MATERIAL)
        if mat.node_tree is None:  # Blender < 5 creates materials without a node tree
            mat.use_nodes = True
        bsdf = mat.node_tree.nodes.get("Principled BSDF")
        if bsdf:
            bsdf.inputs["Base Color"].default_value = (0.90, 0.93, 0.95, 1.0)
            bsdf.inputs["Roughness"].default_value = 0.65
    return mat


def delete_existing_snow():
    for obj in list(bpy.data.objects):
        if obj.name.startswith(("SNOW_ROOF_", "SNOW_GROUND_")):
            bpy.data.objects.remove(obj, do_unlink=True)


def material_name(obj, index):
    slots = obj.material_slots
    return slots[index].material.name if index < len(slots) and slots[index].material else ""


def new_object(name, bm, collection):
    """Creates a mesh object from a world-space bmesh, origin at the bottom centre."""
    xs = [v.co.x for v in bm.verts]
    ys = [v.co.y for v in bm.verts]
    zs = [v.co.z for v in bm.verts]
    pivot = Vector(((min(xs) + max(xs)) / 2, (min(ys) + max(ys)) / 2, min(zs)))
    bmesh.ops.translate(bm, vec=-pivot, verts=bm.verts)
    mesh = bpy.data.meshes.new(name)
    bm.to_mesh(mesh)
    bm.free()
    mesh.materials.append(snow_material())
    obj = bpy.data.objects.new(name, mesh)
    obj.location = pivot
    collection.objects.link(obj)
    return obj


def slab_from_faces(bm, thickness):
    """Extrudes the (world-space, up-facing) faces up by `thickness`; drops the bottom faces."""
    bottom = list(bm.faces)
    result = bmesh.ops.extrude_face_region(bm, geom=bottom)
    top_verts = [e for e in result["geom"] if isinstance(e, bmesh.types.BMVert)]
    bmesh.ops.translate(bm, vec=Vector((0, 0, thickness)), verts=top_verts)
    bmesh.ops.delete(bm, geom=bottom, context="FACES_ONLY")
    # A hair above the roof, so the two surfaces never fight in the depth buffer.
    bmesh.ops.translate(bm, vec=Vector((0, 0, 0.005)), verts=bm.verts)
    bmesh.ops.recalc_face_normals(bm, faces=bm.faces)


def build_roofs(thickness, collection):
    sources = [o for o in bpy.context.scene.objects
               if o.type == "MESH" and not o.name.startswith("SNOW_")]
    made = []
    for obj in sources:
        mesh = obj.data
        normal_matrix = obj.matrix_world.to_3x3().inverted().transposed()
        bm = bmesh.new()
        for poly in mesh.polygons:
            if not material_name(obj, poly.material_index).startswith(ROOF_PREFIX):
                continue
            n = (normal_matrix @ poly.normal).normalized()
            if n.z <= UP_Z:
                continue
            verts = [bm.verts.new(obj.matrix_world @ mesh.vertices[i].co) for i in poly.vertices]
            bm.faces.new(verts)
        if not bm.faces:
            bm.free()
            continue
        bmesh.ops.remove_doubles(bm, verts=bm.verts, dist=0.001)
        slab_from_faces(bm, thickness)
        made.append(new_object("SNOW_ROOF_%d" % (len(made) + 1), bm, collection))
    return made


def ground_candidates():
    """Up-facing ground/road triangles in world space with their areas."""
    tris = []
    depsgraph = bpy.context.evaluated_depsgraph_get()
    for obj in bpy.context.scene.objects:
        if obj.type != "MESH" or obj.name.startswith("SNOW_"):
            continue
        eval_obj = obj.evaluated_get(depsgraph)
        mesh = eval_obj.to_mesh()
        mesh.calc_loop_triangles()
        mw = obj.matrix_world
        for lt in mesh.loop_triangles:
            if not material_name(obj, lt.material_index).startswith(GROUND_PREFIXES):
                continue
            a, b, c = (mw @ mesh.vertices[i].co for i in lt.vertices)
            n = (b - a).cross(c - a)
            if n.length == 0 or n.normalized().z <= UP_Z:
                continue
            tris.append((a, b, c, n.length / 2))
        eval_obj.to_mesh_clear()
    return tris


def surface_hit(depsgraph, x, y):
    """Top surface under (x, y): (height, is_ground) or None when nothing is there."""
    scene = bpy.context.scene
    hit, loc, _normal, index, obj, _m = scene.ray_cast(depsgraph, Vector((x, y, 1000.0)), Vector((0, 0, -1)))
    if not hit or obj.name.startswith("SNOW_"):
        return None
    eval_mesh = obj.evaluated_get(depsgraph).data
    poly = eval_mesh.polygons[index] if index < len(eval_mesh.polygons) else None
    name = material_name(obj, poly.material_index) if poly else ""
    return loc.z, name.startswith(GROUND_PREFIXES)


def build_ground_patches(count, seed, collection):
    rnd = random.Random(seed)
    tris = ground_candidates()
    if not tris:
        print("snow_caps: no M_Ground*/M_Road* faces facing up, no ground snow")
        return []
    total = sum(t[3] for t in tris)
    depsgraph = bpy.context.evaluated_depsgraph_get()
    quadrants = {}
    attempts = 0
    placed = 0
    while placed < count and attempts < count * 20:
        attempts += 1
        pick = rnd.uniform(0, total)
        for a, b, c, area in tris:
            pick -= area
            if pick <= 0:
                break
        r1, r2 = rnd.random(), rnd.random()
        if r1 + r2 > 1:
            r1, r2 = 1 - r1, 1 - r2
        p = a + (b - a) * r1 + (c - a) * r2
        centre = surface_hit(depsgraph, p.x, p.y)
        if centre is None or not centre[1]:
            continue  # covered by a building, a tree or a roof
        z = centre[0]
        radius = rnd.uniform(0.8, 2.4)
        ring = []
        for i in range(8):
            ang = i * math.pi / 4 + rnd.uniform(-0.2, 0.2)
            rr = radius * rnd.uniform(0.7, 1.15)
            for _ in range(3):  # shrink toward the centre until the point is on the same open ground
                x, y = p.x + rr * math.cos(ang), p.y + rr * math.sin(ang)
                h = surface_hit(depsgraph, x, y)
                if h is not None and h[1] and abs(h[0] - z) < 0.05:
                    break
                rr *= 0.5
            ring.append((x, y))
        key = (p.x >= 0, p.y >= 0)
        bm = quadrants.setdefault(key, bmesh.new())
        thickness = rnd.uniform(0.05, 0.1)
        verts = [bm.verts.new((x, y, z + 0.02)) for (x, y) in ring]
        face = bm.faces.new(verts)
        if face.normal.z < 0:
            face.normal_flip()
        ext = bmesh.ops.extrude_face_region(bm, geom=[face])
        top = [e for e in ext["geom"] if isinstance(e, bmesh.types.BMVert)]
        bmesh.ops.translate(bm, vec=Vector((0, 0, thickness)), verts=top)
        bmesh.ops.delete(bm, geom=[face], context="FACES_ONLY")
        placed += 1
    made = []
    for key in sorted(quadrants):
        bm = quadrants[key]
        bmesh.ops.recalc_face_normals(bm, faces=bm.faces)
        made.append(new_object("SNOW_GROUND_%d" % (len(made) + 1), bm, collection))
    print("snow_caps: %d ground patches in %d attempts" % (placed, attempts))
    return made


def triangles(objs):
    total = 0
    for obj in objs:
        obj.data.calc_loop_triangles()
        total += len(obj.data.loop_triangles)
    return total


def main():
    args = parse_args()
    if args.gltf:
        bpy.ops.wm.read_factory_settings(use_empty=True)
        bpy.ops.import_scene.gltf(filepath=os.path.abspath(args.gltf))
    if args.replace:
        delete_existing_snow()
    elif any(o.name.startswith(("SNOW_ROOF_", "SNOW_GROUND_")) for o in bpy.data.objects):
        print("snow_caps: snow layers already exist; use --replace to rebuild them")
        sys.exit(1)
    collection = bpy.context.scene.collection
    roofs = build_roofs(args.thickness, collection)
    ground = build_ground_patches(args.patches, args.seed, collection)
    tri = triangles(roofs + ground)
    print("snow_caps: %d SNOW_ROOF_*, %d SNOW_GROUND_*, %d triangles (budget %d)"
          % (len(roofs), len(ground), tri, BUDGET_SNOW_TRIANGLES))
    if tri > BUDGET_SNOW_TRIANGLES:
        print("snow_caps: WARNING snow is over budget: fewer patches or simpler roofs")
    if args.save and bpy.data.filepath:
        bpy.ops.wm.save_mainfile()
    if args.export:
        bpy.ops.export_scene.gltf(filepath=os.path.abspath(args.export), export_format="GLB", export_yup=True,
                                  export_apply=True)
        print("snow_caps: exported %s" % args.export)


main()
