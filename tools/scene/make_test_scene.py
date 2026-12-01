#!/usr/bin/env python3
"""Generates simple glTF test scenes (.glb) for Machi without Blender.

The output follows the same naming conventions as a real city scene
(material prefixes M_*, nodes SNOW_ROOF_*, SNOW_GROUND_*, FX_PRECIP_VOLUME),
so the app can be developed and tested before the real PLATEAU-based model exists.

Usage:
    python3 tools/scene/make_test_scene.py cube    out.glb
    python3 tools/scene/make_test_scene.py quarter app/src/main/assets/cities/osaka/scene.glb
    python3 tools/scene/make_test_scene.py quarter out.glb --no-snow   # input for snow_caps.py
    python3 tools/scene/make_test_scene.py quarter out.glb --no-snow --split out.json
    python3 tools/scene/make_test_scene.py quarter app/src/debug/assets/cities/sapporo/scene.glb --palette sapporo

Scenes:
    cube     M1: one cube on a plinth (surface, camera and stable area checks).
    quarter  A stylised Osaka block on a plinth, cut to what the city.json camera sees
             (an eye ~9.5 m up at the south-east corner, looking north-west): the shrine
             in front (torii, hall, stone lanterns, pond, sakura and a big old tree),
             the shopping street and low houses, the avenue, offices and an
             observation tower behind; streets along the shrine under the camera.
             Snow layers: SNOW_ROOF_* on every roof (light snow) and SNOW_GROUND_*
             (heavy snow: white lots and sidewalks, banks along the kerbs, patches),
             shown by the app according to the weather; FX_PRECIP_VOLUME in front of
             the camera.
             --no-snow   without the snow layers (input for snow_caps.py)
             --split F   one node set per element (I<n>_*) and their boxes in JSON F,
                         for checking what the camera sees
             --palette P colours: osaka (default) or sapporo — the same block, nodes and
                         materials in a cool northern palette (the M6 test city)

Units are metres, Y is up (glTF), the origin is the centre of the block at
ground level. Colours come from a small palette; baked ambient occlusion is a
darkening of vertex colours (COLOR_0) at the foot of walls and under tree crowns.
The script is deterministic: the same seed gives the same file.
"""
import colorsys
import json
import math
import random
import struct
import sys

# ---------------------------------------------------------------- budgets (spec)
BUDGET_TRIANGLES = 150000
BUDGET_SNOW_TRIANGLES = 15000
BUDGET_DRAWS = 120
BUDGET_MATERIALS = 16


def srgb_to_linear(c):
    return c / 12.92 if c <= 0.04045 else ((c + 0.055) / 1.055) ** 2.4


def _hex_to_linear_raw(hex_color):
    h = hex_color.lstrip("#")
    rgb = [int(h[i:i + 2], 16) / 255.0 for i in (0, 2, 4)]
    return [srgb_to_linear(c) for c in rgb]


def hex_to_linear(hex_color):
    """Surface colour (vertex colours, base colours) through the active palette."""
    return _hex_to_linear_raw(palette_color(hex_color))


# ---------------------------------------------------------------- palettes (M6)
# A palette swaps surface colours at the moment they are written, so the geometry, the node
# names and every random choice stay the same: `--palette sapporo` is the Osaka block in other
# colours (the M6 test city). Emissive colours (windows, signs, lamps) are left as they are.
# Unlisted colours go through the palette's fallback; neutral greys and white (foliage, snow,
# white material factors) never change, so the app's tints work as on the original.

def _cool_fallback(hex_color, desaturate=0.65, towards=(0.42, 0.50, 0.58), mix=0.18):
    """Northern look for colours the table does not list: less saturated, a little slate blue."""
    h = hex_color.lstrip("#")
    r, g, b = (int(h[i:i + 2], 16) / 255.0 for i in (0, 2, 4))
    hue, light, sat = colorsys.rgb_to_hls(r, g, b)
    if sat < 0.12:
        return hex_color
    r, g, b = colorsys.hls_to_rgb(hue, light, sat * desaturate)
    r, g, b = (c * (1 - mix) + t * mix for c, t in zip((r, g, b), towards))
    return "#%02X%02X%02X" % tuple(int(round(max(0.0, min(1.0, c)) * 255)) for c in (r, g, b))


PALETTES = {
    # The original colours.
    "osaka": ({}, None),
    # Cool northern city: red brick, slate and steel-blue facades, dark green and teal roofs,
    # grey-blue paving. Torii and lanterns keep their red.
    "sapporo": ({
        # facades
        "#E9DFCC": "#D9DEE3", "#F1EEE8": "#EEF1F4", "#B9B8B2": "#8F99A3", "#D8C3A0": "#B7C4CF",
        "#B46A4E": "#8E3B2E", "#A9C9B8": "#7FA3B5", "#9DB7C9": "#5E7E99", "#D99A8E": "#A8584A",
        "#C9B79C": "#C2C7BD",
        # roofs
        "#A7A59E": "#7C848C", "#9C9A94": "#6F7880", "#8E9A8F": "#6C7A72",
        "#4A5563": "#2F4A3C", "#55606B": "#3A4048", "#6A4B42": "#7A2E26", "#5E7D6A": "#2E5A6E",
        # ground
        "#55595F": "#4A4E55", "#C9C1B3": "#B9BEC2", "#BDB09A": "#A9AFB3", "#D3C7B2": "#C3C8CB",
        "#8BA06A": "#6E8A62", "#9A968D": "#8C9095", "#6B4F3A": "#4F4440", "#8C8276": "#80848A",
        "#A9A59C": "#9EA3A8", "#2E5B66": "#24485E",
        # keep the shrine's reds
        "#C8452F": "#C8452F", "#C8322B": "#C8322B",
    }, _cool_fallback),
}
_palette = PALETTES["osaka"]


def set_palette(name):
    global _palette
    if name not in PALETTES:
        raise SystemExit("unknown palette '%s' (known: %s)" % (name, ", ".join(sorted(PALETTES))))
    _palette = PALETTES[name]


def palette_color(hex_color):
    table, fallback = _palette
    key = hex_color.upper()
    if key in table:
        return table[key]
    return fallback(key) if fallback else hex_color


class Material:
    def __init__(self, name, color="#FFFFFF", roughness=0.8, metallic=0.0, emissive=None, emissive_strength=1.0):
        self.name = name
        self.color = color
        self.roughness = roughness
        self.metallic = metallic
        self.emissive = emissive
        self.emissive_strength = emissive_strength

    def to_gltf(self):
        m = {
            "name": self.name,
            "pbrMetallicRoughness": {
                "baseColorFactor": hex_to_linear(self.color) + [1.0],
                "metallicFactor": self.metallic,
                "roughnessFactor": self.roughness,
            },
        }
        if self.emissive:
            m["emissiveFactor"] = _hex_to_linear_raw(self.emissive)
            if self.emissive_strength != 1.0:
                m["extensions"] = {"KHR_materials_emissive_strength": {"emissiveStrength": self.emissive_strength}}
        return m


# ---------------------------------------------------------------- geometry helpers

def _sub(a, b):
    return (a[0] - b[0], a[1] - b[1], a[2] - b[2])


def _cross(a, b):
    return (a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])


def _dot(a, b):
    return a[0] * b[0] + a[1] * b[1] + a[2] * b[2]


def _norm(a):
    length = math.sqrt(_dot(a, a))
    return (a[0] / length, a[1] / length, a[2] / length) if length > 0 else (0.0, 1.0, 0.0)


def _rgba(color, scale=1.0):
    rgb = hex_to_linear(color) if isinstance(color, str) else list(color)
    return (rgb[0] * scale, rgb[1] * scale, rgb[2] * scale, 1.0)


# Box faces: name, outward normal, 4 corners (counter-clockwise seen from outside).
_FACES = [
    ("+x", (1, 0, 0), [(1, 0, 1), (1, 0, 0), (1, 1, 0), (1, 1, 1)]),
    ("-x", (-1, 0, 0), [(0, 0, 0), (0, 0, 1), (0, 1, 1), (0, 1, 0)]),
    ("+y", (0, 1, 0), [(0, 1, 1), (1, 1, 1), (1, 1, 0), (0, 1, 0)]),
    ("-y", (0, -1, 0), [(0, 0, 0), (1, 0, 0), (1, 0, 1), (0, 0, 1)]),
    ("+z", (0, 0, 1), [(0, 0, 1), (1, 0, 1), (1, 1, 1), (0, 1, 1)]),
    ("-z", (0, 0, -1), [(1, 0, 0), (0, 0, 0), (0, 1, 0), (1, 1, 0)]),
]

AO_FOOT = 0.68  # vertex colour at the foot of a wall standing on the ground


class Mesh:
    """One glTF node with one primitive (one material): flat-shaded faces with vertex colours."""

    def __init__(self, node_name, material):
        self.node_name = node_name
        self.material = material
        self.positions = []
        self.normals = []
        self.colors = []
        self.indices = []

    @property
    def triangles(self):
        return len(self.indices) // 3

    def poly(self, pts, colors, hint=None):
        """Convex planar polygon. colors: one colour or one per vertex. hint: rough outward direction."""
        n = _norm(_cross(_sub(pts[1], pts[0]), _sub(pts[2], pts[0])))
        if hint is not None and _dot(n, hint) < 0:
            pts = list(reversed(pts))
            if isinstance(colors, list):
                colors = list(reversed(colors))
            n = (-n[0], -n[1], -n[2])
        base = len(self.positions)
        for i, p in enumerate(pts):
            self.positions.append(tuple(float(v) for v in p))
            self.normals.append(n)
            self.colors.append(colors[i] if isinstance(colors, list) else colors)
        for i in range(1, len(pts) - 1):
            self.indices += [base, base + i, base + i + 1]

    def box(self, x0, y0, z0, x1, y1, z1, color, ao=False, skip=("-y",), only=None):
        """Axis-aligned box. ao: darken the foot of the side faces (walls standing on the ground)."""
        c = _rgba(color)
        foot = _rgba(color, AO_FOOT) if ao else c
        for name, normal, corners in _FACES:
            if name in skip or (only is not None and name not in only):
                continue
            pts, cols = [], []
            for (cx, cy, cz) in corners:
                pts.append((x1 if cx else x0, y1 if cy else y0, z1 if cz else z0))
                cols.append(foot if (cy == 0 and name not in ("+y", "-y")) else c)
            self.poly(pts, cols)

    def quad_on(self, face, a0, a1, b0, b1, plane, color):
        """Rectangle on a box face. face: '+x','-x','+z','-z','+y'. a/b ranges: (z|x, y) or (x, z) for +y."""
        c = _rgba(color)
        if face in ("+x", "-x"):
            pts = [(plane, b0, a0), (plane, b0, a1), (plane, b1, a1), (plane, b1, a0)]
            hint = (1, 0, 0) if face == "+x" else (-1, 0, 0)
        elif face in ("+z", "-z"):
            pts = [(a0, b0, plane), (a1, b0, plane), (a1, b1, plane), (a0, b1, plane)]
            hint = (0, 0, 1) if face == "+z" else (0, 0, -1)
        else:
            pts = [(a0, plane, b0), (a1, plane, b0), (a1, plane, b1), (a0, plane, b1)]
            hint = (0, 1, 0)
        self.poly(pts, c, hint)

    def prism(self, ring, y0, y1, color, top=True, ao=False):
        """Vertical prism over a convex polygon ring [(x, z), ...]."""
        c = _rgba(color)
        foot = _rgba(color, AO_FOOT) if ao else c
        cx = sum(p[0] for p in ring) / len(ring)
        cz = sum(p[1] for p in ring) / len(ring)
        for i in range(len(ring)):
            (ax, az), (bx, bz) = ring[i], ring[(i + 1) % len(ring)]
            hint = ((ax + bx) / 2 - cx, 0, (az + bz) / 2 - cz)
            self.poly([(ax, y0, az), (bx, y0, bz), (bx, y1, bz), (ax, y1, az)], [foot, foot, c, c], hint)
        if top:
            self.poly([(x, y1, z) for (x, z) in ring], c, (0, 1, 0))

    def gable(self, x0, z0, x1, z1, y0, rise, color, overhang=0.5, lift=0.0, ends=True):
        """Gable roof over a rectangle; the ridge runs along the longer side."""
        c = _rgba(color)
        side = _rgba(color, 0.82)
        x0, z0, x1, z1 = x0 - overhang, z0 - overhang, x1 + overhang, z1 + overhang
        y0 += lift
        yr = y0 + rise
        if (x1 - x0) >= (z1 - z0):
            zm = (z0 + z1) / 2
            self.poly([(x0, y0, z0), (x1, y0, z0), (x1, yr, zm), (x0, yr, zm)], c, (0, 1, -1))
            self.poly([(x0, y0, z1), (x1, y0, z1), (x1, yr, zm), (x0, yr, zm)], c, (0, 1, 1))
            if ends:
                self.poly([(x0, y0, z0), (x0, y0, z1), (x0, yr, zm)], side, (-1, 0, 0))
                self.poly([(x1, y0, z0), (x1, y0, z1), (x1, yr, zm)], side, (1, 0, 0))
        else:
            xm = (x0 + x1) / 2
            self.poly([(x0, y0, z0), (x0, y0, z1), (xm, yr, z1), (xm, yr, z0)], c, (-1, 1, 0))
            self.poly([(x1, y0, z0), (x1, y0, z1), (xm, yr, z1), (xm, yr, z0)], c, (1, 1, 0))
            if ends:
                self.poly([(x0, y0, z0), (x1, y0, z0), (xm, yr, z0)], side, (0, 0, -1))
                self.poly([(x0, y0, z1), (x1, y0, z1), (xm, yr, z1)], side, (0, 0, 1))

    def blob(self, cx, cy, cz, rx, ry, rz, rnd, shade=(0.82, 1.0)):
        """Low-poly crown: an icosphere (80 faces) with a little jitter, darker underneath (AO)."""
        t = (1 + math.sqrt(5)) / 2
        verts = [(-1, t, 0), (1, t, 0), (-1, -t, 0), (1, -t, 0), (0, -1, t), (0, 1, t), (0, -1, -t), (0, 1, -t),
                 (t, 0, -1), (t, 0, 1), (-t, 0, -1), (-t, 0, 1)]
        faces = [(0, 11, 5), (0, 5, 1), (0, 1, 7), (0, 7, 10), (0, 10, 11), (1, 5, 9), (5, 11, 4), (11, 10, 2),
                 (10, 7, 6), (7, 1, 8), (3, 9, 4), (3, 4, 2), (3, 2, 6), (3, 6, 8), (3, 8, 9), (4, 9, 5),
                 (2, 4, 11), (6, 2, 10), (8, 6, 7), (9, 8, 1)]
        verts = [_norm(v) for v in verts]
        cache = {}

        def mid(a, b):
            key = (min(a, b), max(a, b))
            if key not in cache:
                va, vb = verts[a], verts[b]
                verts.append(_norm(((va[0] + vb[0]) / 2, (va[1] + vb[1]) / 2, (va[2] + vb[2]) / 2)))
                cache[key] = len(verts) - 1
            return cache[key]

        sub = []
        for (a, b, c) in faces:
            ab, bc, ca = mid(a, b), mid(b, c), mid(c, a)
            sub += [(a, ab, ca), (b, bc, ab), (c, ca, bc), (ab, bc, ca)]
        jitter = [1.0 + rnd.uniform(-0.09, 0.09) for _ in verts]
        world = [(cx + v[0] * rx * j, cy + v[1] * ry * j, cz + v[2] * rz * j) for v, j in zip(verts, jitter)]
        lo, hi = shade
        for (a, b, c) in sub:
            pts = [world[a], world[b], world[c]]
            cols = []
            for i in (a, b, c):
                k = lo + (hi - lo) * (verts[i][1] * 0.5 + 0.5)
                cols.append((k, k, k, 1.0))
            centre = ((pts[0][0] + pts[1][0] + pts[2][0]) / 3 - cx, (pts[0][1] + pts[1][1] + pts[2][1]) / 3 - cy,
                      (pts[0][2] + pts[1][2] + pts[2][2]) / 3 - cz)
            self.poly(pts, cols, centre)


def octagon(cx, cz, r, phase=math.pi / 8):
    return [(cx + r * math.cos(phase + i * math.pi / 4), cz + r * math.sin(phase + i * math.pi / 4)) for i in range(8)]


# ---------------------------------------------------------------- glb writer

class EmptyNode:
    """A node without geometry, e.g. FX_PRECIP_VOLUME (a unit cube scaled to half extents)."""

    def __init__(self, name, translation, scale, extras=None, rotation=None):
        self.name = name
        self.translation = translation
        self.scale = scale
        self.extras = extras
        self.rotation = rotation


def write_glb(path, materials, meshes, empties=()):
    meshes = [m for m in meshes if m.indices]
    mat_index = {m.name: i for i, m in enumerate(materials)}
    bin_data = bytearray()
    buffer_views, accessors, gltf_meshes, nodes = [], [], [], []

    def add_view(data, target):
        while len(bin_data) % 4:
            bin_data.append(0)
        offset = len(bin_data)
        bin_data.extend(data)
        buffer_views.append({"buffer": 0, "byteOffset": offset, "byteLength": len(data), "target": target})
        return len(buffer_views) - 1

    for mesh in meshes:
        xs = [p[0] for p in mesh.positions]
        ys = [p[1] for p in mesh.positions]
        zs = [p[2] for p in mesh.positions]
        # Pivot at the bottom centre: lets snow layers grow from their base later (M5).
        pivot = ((min(xs) + max(xs)) / 2.0, min(ys), (min(zs) + max(zs)) / 2.0)
        local = [(p[0] - pivot[0], p[1] - pivot[1], p[2] - pivot[2]) for p in mesh.positions]
        pos_view = add_view(b"".join(struct.pack("<3f", *p) for p in local), 34962)
        nrm_view = add_view(b"".join(struct.pack("<3f", *n) for n in mesh.normals), 34962)
        col_view = add_view(b"".join(struct.pack("<4f", *c) for c in mesh.colors), 34962)
        wide = len(local) > 65535
        idx_view = add_view(struct.pack("<%d%s" % (len(mesh.indices), "I" if wide else "H"), *mesh.indices), 34963)
        accessors.append({
            "bufferView": pos_view, "componentType": 5126, "count": len(local), "type": "VEC3",
            "min": [min(p[i] for p in local) for i in range(3)],
            "max": [max(p[i] for p in local) for i in range(3)],
        })
        pos_acc = len(accessors) - 1
        accessors.append({"bufferView": nrm_view, "componentType": 5126, "count": len(local), "type": "VEC3"})
        nrm_acc = len(accessors) - 1
        accessors.append({"bufferView": col_view, "componentType": 5126, "count": len(local), "type": "VEC4"})
        col_acc = len(accessors) - 1
        accessors.append({"bufferView": idx_view, "componentType": 5125 if wide else 5123,
                          "count": len(mesh.indices), "type": "SCALAR"})
        idx_acc = len(accessors) - 1
        gltf_meshes.append({
            "name": mesh.node_name,
            "primitives": [{
                "attributes": {"POSITION": pos_acc, "NORMAL": nrm_acc, "COLOR_0": col_acc},
                "indices": idx_acc,
                "material": mat_index[mesh.material],
            }],
        })
        nodes.append({"name": mesh.node_name, "mesh": len(gltf_meshes) - 1, "translation": list(pivot)})

    for e in empties:
        node = {"name": e.name, "translation": list(e.translation), "scale": list(e.scale)}
        if e.rotation:
            node["rotation"] = list(e.rotation)
        if e.extras:
            node["extras"] = e.extras
        nodes.append(node)

    while len(bin_data) % 4:
        bin_data.append(0)

    used = sorted({m.material for m in meshes}, key=lambda n: mat_index[n])
    gltf = {
        "asset": {"version": "2.0", "generator": "machi make_test_scene.py"},
        "scene": 0,
        "scenes": [{"name": "Scene", "nodes": list(range(len(nodes)))}],
        "nodes": nodes,
        "meshes": gltf_meshes,
        "materials": [m.to_gltf() for m in materials],
        "accessors": accessors,
        "bufferViews": buffer_views,
        "buffers": [{"byteLength": len(bin_data)}],
    }
    if any(m.emissive and m.emissive_strength != 1.0 for m in materials):
        gltf["extensionsUsed"] = ["KHR_materials_emissive_strength"]

    json_bytes = json.dumps(gltf, separators=(",", ":")).encode("utf-8")
    while len(json_bytes) % 4:
        json_bytes += b" "
    total = 12 + 8 + len(json_bytes) + 8 + len(bin_data)
    with open(path, "wb") as f:
        f.write(struct.pack("<III", 0x46546C67, 2, total))
        f.write(struct.pack("<II", len(json_bytes), 0x4E4F534A))
        f.write(json_bytes)
        f.write(struct.pack("<II", len(bin_data), 0x004E4942))
        f.write(bin_data)

    triangles = sum(m.triangles for m in meshes)
    snow = sum(m.triangles for m in meshes if m.node_name.startswith("SNOW_"))
    print("wrote %s: %d nodes, %d draws, %d materials, %d triangles (snow %d), %.2f MB" % (
        path, len(nodes), len(meshes), len(used), triangles, snow, total / 1e6))
    problems = []
    if triangles > BUDGET_TRIANGLES:
        problems.append("triangles %d > %d" % (triangles, BUDGET_TRIANGLES))
    if snow > BUDGET_SNOW_TRIANGLES:
        problems.append("snow triangles %d > %d" % (snow, BUDGET_SNOW_TRIANGLES))
    if len(meshes) > BUDGET_DRAWS:
        problems.append("draws %d > %d" % (len(meshes), BUDGET_DRAWS))
    if len(materials) > BUDGET_MATERIALS:
        problems.append("materials %d > %d" % (len(materials), BUDGET_MATERIALS))
    if problems:
        raise SystemExit("over budget: " + "; ".join(problems))


# ---------------------------------------------------------------- M1 cube

def build_cube(_args):
    """M1: one cube on a plinth — enough to check the surface, camera and stable area."""
    materials = [
        Material("M_Base_Plinth", "#B9AE9E", roughness=0.95),
        Material("M_Ground_Asphalt", "#6E7178", roughness=0.9),
        Material("M_Building_Test", "#E8DCCB", roughness=0.7),
        Material("M_Roof_Test", "#C0504D", roughness=0.6),
    ]
    white = "#FFFFFF"
    meshes = []
    for node, mat, box in [
        ("BASE_Plinth", "M_Base_Plinth", (-40, -6, -40, 40, -0.2, 40)),
        ("GROUND_Asphalt", "M_Ground_Asphalt", (-40, -0.2, -40, 40, 0, 40)),
        ("BUILDING_TestCube", "M_Building_Test", (-15, 0, -15, 15, 30, 15)),
        ("ROOF_TestCube", "M_Roof_Test", (-16, 30, -16, 16, 32, 16)),
    ]:
        m = Mesh(node, mat)
        m.box(*box, color=white)
        meshes.append(m)
    return materials, meshes, []


# ---------------------------------------------------------------- M3 quarter

# Materials (15 of 16 allowed). Colours of opaque surfaces come from vertex colours,
# so most base colour factors are white; foliage is light grey in the vertices and the
# factor carries the tint (M4 changes it by season).
M_BASE = "M_Base_Plinth"
M_GROUND = "M_Ground_Paving"
M_ROAD = "M_Road_Asphalt"
M_BUILDING = "M_Building_Palette"
M_ROOF = "M_Roof_Palette"
M_FOLIAGE = "M_Foliage_Tree"
M_SAKURA = "M_Foliage_Sakura_Tree"
M_WIN_WARM = "M_Emissive_Window_Warm"
M_WIN_COOL = "M_Emissive_Window_Cool"
M_SIGN_PINK = "M_Emissive_Sign_Pink"
M_SIGN_CYAN = "M_Emissive_Sign_Cyan"
M_SIGN_AMBER = "M_Emissive_Sign_Amber"
M_LAMP = "M_Emissive_Lamp_Warm"
M_WATER = "M_Water_Canal"
M_SNOW = "M_Snow"

QUARTER_MATERIALS = [
    Material(M_BASE, roughness=0.95),
    Material(M_GROUND, roughness=0.85),
    Material(M_ROAD, roughness=0.75),
    Material(M_BUILDING, roughness=0.8),
    Material(M_ROOF, roughness=0.6),
    Material(M_FOLIAGE, "#4F8A3A", roughness=0.9),
    Material(M_SAKURA, "#4F8A3A", roughness=0.9),
    Material(M_WIN_WARM, "#3A4656", roughness=0.25, emissive="#FFC98A", emissive_strength=6.0),
    Material(M_WIN_COOL, "#3A4656", roughness=0.25, emissive="#D2E6FF", emissive_strength=5.0),
    Material(M_SIGN_PINK, "#E8559A", roughness=0.5, emissive="#FF4FA3", emissive_strength=9.0),
    Material(M_SIGN_CYAN, "#3FB6D8", roughness=0.5, emissive="#3FD8FF", emissive_strength=9.0),
    Material(M_SIGN_AMBER, "#E9A23B", roughness=0.5, emissive="#FFB238", emissive_strength=9.0),
    Material(M_LAMP, roughness=0.5, emissive="#FFD9A0", emissive_strength=10.0),
    Material(M_WATER, "#2E5B66", roughness=0.08),
    Material(M_SNOW, "#F4F7FA", roughness=0.65),
]

# Palette (sRGB): 12 base colours plus a few technical ones.
FACADES = ["#E9DFCC", "#F1EEE8", "#B9B8B2", "#D8C3A0", "#B46A4E", "#A9C9B8", "#9DB7C9", "#D99A8E", "#C9B79C"]
ROOFS_FLAT = ["#A7A59E", "#9C9A94", "#8E9A8F"]
ROOFS_TILE = ["#4A5563", "#55606B", "#6A4B42", "#5E7D6A"]
GLASS_DARK = "#2C3540"
ASPHALT = "#55595F"
MARKING = "#E8E8E2"
SIDEWALK = "#C9C1B3"
PAVING = "#BDB09A"
PAVING_ALT = "#D3C7B2"
GRASS = "#8BA06A"
STONE = "#9A968D"
SOIL = "#6B4F3A"
GRAVEL = "#8C8276"
METAL = "#3D4148"
CONCRETE = "#A9A59C"
TRUNK = "#6B4A35"
VERMILION = "#C8452F"
WHITE = "#FFFFFF"
LANTERN = "#C8322B"

FLOOR = 3.2
GROUND_Y = 0.15  # top of the blocks (sidewalks are a kerb above the asphalt at 0)

# The tile, cut to what the camera sees (it looks from the south-east corner at ~9 m toward
# the north-west). The south-west quarter and the canal strip in the north were never in view
# and are gone; two streets along the shrine corner keep the bottom of the frame on the tile.
NORTH, SOUTH, EAST = -86.0, 114.0, 118.0
FRONT_X0 = 20.0  # where the street in front of the shrine begins (wide screens see far to the left)
TILE = [(-100, NORTH, 100, 7), (-5, 7, 100, 100), (FRONT_X0, 100, EAST, SOUTH), (100, NORTH, EAST, 100)]


def element(fn):
    """Marks a scene element (a building, a tree, a lamp...). With --split every element gets
    its own nodes (I<n>_<material>), so a visibility pass can tell which ones the camera sees."""
    def wrapper(self, *args, **kwargs):
        if not self.split or self.tag is not None:
            return fn(self, *args, **kwargs)
        self.tag = "I%04d" % len(self.elements)
        self.elements[self.tag] = {"kind": fn.__name__, "group": args[0] if args and isinstance(args[0], str) else None}
        try:
            return fn(self, *args, **kwargs)
        finally:
            self.tag = None
    return wrapper


class Quarter:
    def __init__(self, seed, snow, split=False):
        self.seed = seed
        self.rnd = random.Random(seed)
        self.with_snow = snow
        self.split = split
        self.tag = None
        self.elements = {}
        self.meshes = {}
        self.snow_roof = {}
        self.snow_ground = {}

    # Meshes are grouped per area and material: few draw calls, but tight boxes for camera fitting.
    # Small details (lit windows, signs, lamps, trees) are grouped per region to save draws.
    def m(self, group, material):
        if self.split and self.tag is not None:
            group = self.tag
        elif material.startswith("M_Emissive_") or material.startswith("M_Foliage_"):
            group = _region(group)
        key = (group, material)
        if key not in self.meshes:
            self.meshes[key] = Mesh("%s_%s" % (group, material[2:]), material)
        return self.meshes[key]

    def sroof(self, group):
        group = _region(group)
        if group not in self.snow_roof:
            self.snow_roof[group] = Mesh("SNOW_ROOF_%d" % (len(self.snow_roof) + 1), M_SNOW)
        return self.snow_roof[group]

    def sground(self, group):
        if group not in self.snow_ground:
            self.snow_ground[group] = Mesh("SNOW_GROUND_%d" % (len(self.snow_ground) + 1), M_SNOW)
        return self.snow_ground[group]

    # ------------------------------------------------------------ plinth and roads

    def plinth(self):
        """The cut "tile" (gravel under the paving, soil below), only where the camera looks:
        the north half, the south-east quarter and the streets in front of the shrine."""
        b = self.m("BASE", M_BASE)
        for (x0, z0, x1, z1) in TILE:
            b.box(x0, -1.6, z0, x1, -0.3, z1, GRAVEL)
            b.box(x0, -8, z0, x1, -1.6, z1, SOIL)

        g = self.m("GROUND", M_GROUND)
        r = self.m("ROADS", M_ROAD)
        # Avenue along X (14 m), the cross street along Z (10 m), and the two streets that run
        # along the shrine corner (7 m) under the camera.
        r.box(-100, -0.3, -7, 100, 0, 7, ASPHALT)
        r.box(-5, -0.3, NORTH, 5, 0, -7, ASPHALT)
        r.box(107, -0.3, -7, EAST, 0, 7, ASPHALT)
        r.box(-5, -0.3, 7, 5, 0, 100, ASPHALT)
        r.box(FRONT_X0, -0.3, 100, 107, 0, 107, ASPHALT)
        r.box(100, -0.3, NORTH, 107, 0, 100, ASPHALT)
        # Kerb-high blocks: sidewalks and lots.
        for (x0, z0, x1, z1) in [(-100, NORTH, -5, -7), (5, NORTH, 100, -7), (5, 7, 100, 100),
                                 (FRONT_X0, 107, EAST, SOUTH), (107, 7, EAST, 107), (107, NORTH, EAST, -7)]:
            g.box(x0, -0.3, z0, x1, GROUND_Y, z1, PAVING)
        # Sidewalk bands (a lighter strip along the roads), slightly above the lot paving.
        y = GROUND_Y + 0.01
        for (x0, z0, x1, z1) in [(-100, -10, -5, -7), (5, -10, 100, -7), (5, 7, 100, 10),
                                 (-8, NORTH, -5, -10), (5, NORTH, 8, -10), (5, 10, 8, 100),
                                 (-100, NORTH, -8, NORTH + 6), (8, NORTH, 100, NORTH + 6),
                                 (FRONT_X0, 97.5, 100, 100), (97.5, -7, 100, 97.5), (97.5, NORTH, 100, -7),
                                 (FRONT_X0, 107, EAST, 110), (107, 7, 110, 107), (107, NORTH, 110, -7)]:
            g.quad_on("+y", x0, x1, z0, z1, y, SIDEWALK)
        self.markings()

    def markings(self):
        r = self.m("ROADS", M_ROAD)
        y = 0.03
        x = -98.0
        while x < 96:
            if not -12 < x < 9:
                r.quad_on("+y", x, x + 3.0, -0.12, 0.12, y, MARKING)  # dashed centre line
            x += 6.0
        for zz in (-6.6, 6.4):
            for (a, b) in [(-100, -13), (11, 100)]:
                r.quad_on("+y", a, b, zz, zz + 0.2, y, MARKING)  # edge lines
        z = NORTH + 2.0
        while z < 98:
            if not -16 < z < 13:
                r.quad_on("+y", -0.1, 0.1, z, z + 3.0, y, MARKING)
            z += 6.0
        # Zebra crossings on the four sides of the crossing.
        for i in range(7):
            zz = -6 + i * 1.8
            r.quad_on("+y", -12.5, -9.5, zz, zz + 0.9, y, MARKING)
            r.quad_on("+y", 8.5, 11.5, zz, zz + 0.9, y, MARKING)
        for i in range(5):
            xx = -4.4 + i * 1.9
            r.quad_on("+y", xx, xx + 0.95, -12.5, -9.5, y, MARKING)
            r.quad_on("+y", xx, xx + 0.95, 9.5, 12.5, y, MARKING)
        # The corner in front of the shrine: centre lines and a zebra across each street.
        x = FRONT_X0 + 2.0
        while x < 96:
            r.quad_on("+y", x, x + 2.5, 103.4, 103.6, y, MARKING)
            x += 5.0
        z = NORTH + 2.0
        while z < 96:
            if not -10 < z < 10:
                r.quad_on("+y", 103.4, 103.6, z, z + 2.5, y, MARKING)
            z += 5.0
        for i in range(4):
            zz = 100.6 + i * 1.6
            r.quad_on("+y", 95.0, 97.8, zz, zz + 0.8, y, MARKING)
            xx = 100.6 + i * 1.6
            r.quad_on("+y", xx, xx + 0.8, 95.0, 97.8, y, MARKING)

    # ------------------------------------------------------------ props

    @element
    def tree(self, group, x, z, sakura=False, scale=1.0):
        """A tree seen from a few storeys up: a tapered trunk and a crown of a few lobes.
        Street trees ~9 m tall with a 6–7 m crown; sakura ~7 m with a wide, flat crown."""
        rnd = self.rnd
        s = scale * rnd.uniform(0.9, 1.1)
        b = self.m(group, M_BUILDING)
        trunk_h = (2.5 if sakura else 3.2) * s
        r0 = 0.3 * s
        b.prism(octagon(x, z, r0), GROUND_Y, GROUND_Y + trunk_h * 0.55, TRUNK, top=False, ao=True)
        b.prism(octagon(x, z, r0 * 0.7), GROUND_Y + trunk_h * 0.55, GROUND_Y + trunk_h + 0.8 * s, TRUNK, top=False)
        f = self.m(group, M_SAKURA if sakura else M_FOLIAGE)
        rx, ry = (3.6 * s, 2.2 * s) if sakura else (2.9 * s, 3.0 * s)
        cy = GROUND_Y + trunk_h + ry * 0.75
        # Trees get frost by colour in M4, not snow geometry.
        f.blob(x, cy, z, rx, ry, rx, rnd)
        # Smaller lobes around the main crown break the "ball on a stick" silhouette.
        a0 = rnd.uniform(0, 2 * math.pi)
        for k in range(3):
            a = a0 + k * 2 * math.pi / 3 + rnd.uniform(-0.4, 0.4)
            d = rx * rnd.uniform(0.55, 0.75)
            lr = rx * rnd.uniform(0.5, 0.62)
            ly = cy + ry * rnd.uniform(-0.35, 0.25)
            f.blob(x + d * math.cos(a), ly, z + d * math.sin(a), lr, lr * (0.8 if sakura else 0.95), lr, rnd)

    @element
    def lamp(self, group, x, z, toward):
        b = self.m(group, M_BUILDING)
        b.box(x - 0.09, GROUND_Y, z - 0.09, x + 0.09, GROUND_Y + 5.6, z + 0.09, METAL)
        dx, dz = {"+x": (1, 0), "-x": (-1, 0), "+z": (0, 1), "-z": (0, -1)}[toward]
        ax0, ax1 = sorted((x, x + dx * 1.2))
        az0, az1 = sorted((z, z + dz * 1.2))
        b.box(ax0 - 0.06, GROUND_Y + 5.5, az0 - 0.06, ax1 + 0.06, GROUND_Y + 5.62, az1 + 0.06, METAL)
        hx, hz = x + dx * 1.2, z + dz * 1.2
        self.m(group, M_LAMP).box(hx - 0.3, GROUND_Y + 5.25, hz - 0.3, hx + 0.3, GROUND_Y + 5.5, hz + 0.3, WHITE, skip=())

    @element
    def bench(self, group, x, z):
        b = self.m(group, M_BUILDING)
        b.box(x - 1, GROUND_Y + 0.4, z - 0.25, x + 1, GROUND_Y + 0.5, z + 0.25, "#8A5A3C")
        b.box(x - 0.9, GROUND_Y, z - 0.2, x - 0.8, GROUND_Y + 0.4, z + 0.2, METAL)
        b.box(x + 0.8, GROUND_Y, z - 0.2, x + 0.9, GROUND_Y + 0.4, z + 0.2, METAL)

    def vending(self, group, x, z, face):
        """A pair of vending machines with glowing fronts, facing `face`."""
        b = self.m(group, M_BUILDING)
        front = self.m(group, M_SIGN_CYAN)
        for k in range(2):
            col = self.rnd.choice(["#F1EEE8", "#C8322B", "#2F5FA8"])
            if face in ("+z", "-z"):
                x0, x1 = x + k * 0.95, x + k * 0.95 + 0.9
                z0, z1 = (z, z + 0.75) if face == "+z" else (z - 0.75, z)
                b.box(x0, GROUND_Y, z0, x1, GROUND_Y + 1.85, z1, col, ao=True)
                plane = z1 + 0.02 if face == "+z" else z0 - 0.02
                front.quad_on(face, x0 + 0.1, x1 - 0.1, GROUND_Y + 0.9, GROUND_Y + 1.7, plane, WHITE)
            else:
                z0, z1 = z + k * 0.95, z + k * 0.95 + 0.9
                x0, x1 = (x, x + 0.75) if face == "+x" else (x - 0.75, x)
                b.box(x0, GROUND_Y, z0, x1, GROUND_Y + 1.85, z1, col, ao=True)
                plane = x1 + 0.02 if face == "+x" else x0 - 0.02
                front.quad_on(face, z0 + 0.1, z1 - 0.1, GROUND_Y + 0.9, GROUND_Y + 1.7, plane, WHITE)

    def bicycle(self, group, x, z, along_x):
        b = self.m(group, M_BUILDING)
        col = self.rnd.choice(["#2F5FA8", "#C8322B", "#3D4148", "#E9DFCC"])
        if along_x:
            for dx in (0.0, 1.1):
                b.box(x + dx, GROUND_Y, z, x + dx + 0.65, GROUND_Y + 0.65, z + 0.05, METAL, skip=())
            b.box(x + 0.3, GROUND_Y + 0.55, z, x + 1.45, GROUND_Y + 0.65, z + 0.05, col)
            b.box(x + 0.4, GROUND_Y + 0.65, z - 0.05, x + 0.65, GROUND_Y + 0.95, z + 0.1, col)
        else:
            for dz in (0.0, 1.1):
                b.box(x, GROUND_Y, z + dz, x + 0.05, GROUND_Y + 0.65, z + dz + 0.65, METAL, skip=())
            b.box(x, GROUND_Y + 0.55, z + 0.3, x + 0.05, GROUND_Y + 0.65, z + 1.45, col)
            b.box(x - 0.05, GROUND_Y + 0.65, z + 0.4, x + 0.1, GROUND_Y + 0.95, z + 0.65, col)

    @element
    def utility_poles(self, group, points, along_x):
        """Concrete poles with a cross arm and two wires between neighbours."""
        b = self.m(group, M_BUILDING)
        for (x, z) in points:
            b.box(x - 0.16, GROUND_Y, z - 0.16, x + 0.16, GROUND_Y + 9.0, z + 0.16, CONCRETE, ao=True)
            if along_x:
                b.box(x - 0.08, GROUND_Y + 8.2, z - 0.8, x + 0.08, GROUND_Y + 8.35, z + 0.8, METAL)
            else:
                b.box(x - 0.8, GROUND_Y + 8.2, z - 0.08, x + 0.8, GROUND_Y + 8.35, z + 0.08, METAL)
            if self.rnd.random() < 0.4:
                b.prism(octagon(x + (0.45 if not along_x else 0), z + (0.45 if along_x else 0), 0.28),
                        GROUND_Y + 6.2, GROUND_Y + 7.1, "#8E9399")
        for (a, c) in zip(points, points[1:]):
            for off, hgt in ((-0.6, 8.3), (0.6, 8.3), (0.0, 7.4)):
                if along_x:
                    b.box(a[0], GROUND_Y + hgt, a[1] + off - 0.03, c[0], GROUND_Y + hgt + 0.05, a[1] + off + 0.03,
                          "#2A2D31", only=("+y", "+z", "-z"))
                else:
                    b.box(a[0] + off - 0.03, GROUND_Y + hgt, a[1], a[0] + off + 0.03, GROUND_Y + hgt + 0.05, c[1],
                          "#2A2D31", only=("+y", "+x", "-x"))

    def glyphs(self, mesh, face, a0, a1, b0, b1, plane, vertical):
        """Made-up characters: small white bars on a sign face (no real brands)."""
        n = max(2, int(((b1 - b0) if vertical else (a1 - a0)) / 0.9))
        for i in range(n):
            if vertical:
                cb0 = b1 - (i + 1) * (b1 - b0) / n + 0.12
                cb1 = cb0 + (b1 - b0) / n - 0.24
                for k in range(self.rnd.randint(1, 2)):
                    w0 = a0 + 0.12 + k * 0.18
                    mesh.quad_on(face, min(w0, a1 - 0.2), min(w0 + 0.12, a1 - 0.08), cb0, cb1, plane, "#FBF6EC")
                mesh.quad_on(face, a0 + 0.1, a1 - 0.1, (cb0 + cb1) / 2 - 0.05, (cb0 + cb1) / 2 + 0.05, plane, "#FBF6EC")
            else:
                ca0 = a0 + i * (a1 - a0) / n + 0.15
                ca1 = ca0 + (a1 - a0) / n - 0.3
                mesh.quad_on(face, ca0, ca1, b0 + 0.18, b0 + 0.28, plane, "#FBF6EC")
                mesh.quad_on(face, (ca0 + ca1) / 2 - 0.05, (ca0 + ca1) / 2 + 0.05, b0 + 0.12, b1 - 0.12, plane, "#FBF6EC")

    # ------------------------------------------------------------ buildings

    @element
    def building(self, group, x0, z0, x1, z1, floors, street, style="mid", office=False, shop=False,
                 lanterns=False, side_windows=True):
        """A block building. street: face toward the street ('+x','-x','+z','-z')."""
        rnd = self.rnd
        facade = rnd.choice(FACADES)
        h = GROUND_Y + floors * FLOOR + (0.6 if shop else 0.0)
        b = self.m(group, M_BUILDING)
        b.box(x0, GROUND_Y, z0, x1, h, z1, facade, ao=True)

        faces = {"+x": (x1, z0, z1), "-x": (x0, z0, z1), "+z": (z1, x0, x1), "-z": (z0, x0, x1)}
        opposite = {"+x": "-x", "-x": "+x", "+z": "-z", "-z": "+z"}
        with_windows = [street, opposite[street]]
        if side_windows:
            with_windows += [f for f in faces if f not in with_windows]
        lit_warm = 0.35 if office else 0.55
        lit_cool = 0.4 if office else 0.12
        first_floor = 1 if shop else 0
        for face in with_windows:
            plane, a0, a1 = faces[face]
            out = 0.04 if face in ("+x", "+z") else -0.04
            span = a1 - a0
            bays = int(span / (2.6 if office else 3.2))
            if bays < 1:
                continue
            step = span / bays
            ww = step * (0.7 if office else 0.48)
            for f in range(first_floor, floors):
                yb = GROUND_Y + f * FLOOR + (0.6 if shop else 0.0) + 0.85
                yt = yb + (1.6 if office else 1.35)
                for k in range(bays):
                    ca = a0 + (k + 0.5) * step
                    roll = rnd.random()
                    mat = M_WIN_WARM if roll < lit_warm else M_WIN_COOL if roll < lit_warm + lit_cool else None
                    mesh = self.m(group, mat) if mat else b
                    mesh.quad_on(face, ca - ww / 2, ca + ww / 2, yb, yt, plane + out, WHITE if mat else GLASS_DARK)
        if shop:
            self.shopfront(group, faces[street], street, lanterns)
        if style == "house":
            roof = rnd.choice(ROOFS_TILE)
            rise = 0.35 * min(x1 - x0, z1 - z0)
            self.m(group, M_ROOF).gable(x0, z0, x1, z1, h, rise, roof, overhang=0.55)
            if self.with_snow:
                self.sroof(group).gable(x0, z0, x1, z1, h, rise, "#FFFFFF", overhang=0.45, lift=0.15, ends=False)
        else:
            self.flat_roof(group, x0, z0, x1, z1, h, facade)
        if style != "house" and floors >= 4 and rnd.random() < 0.55:
            self.vertical_sign(group, faces[street], street, h)

    def flat_roof(self, group, x0, z0, x1, z1, h, facade):
        rnd = self.rnd
        r = self.m(group, M_ROOF)
        t = 0.3
        r.box(x0 + t, h, z0 + t, x1 - t, h + 0.12, z1 - t, rnd.choice(ROOFS_FLAT), skip=("-y", "+x", "-x", "+z", "-z"))
        b = self.m(group, M_BUILDING)
        par = _darker(facade)
        b.box(x0, h, z0, x1, h + 0.9, z0 + t, par)
        b.box(x0, h, z1 - t, x1, h + 0.9, z1, par)
        b.box(x0, h, z0 + t, x0 + t, h + 0.9, z1 - t, par)
        b.box(x1 - t, h, z0 + t, x1, h + 0.9, z1 - t, par)
        if self.with_snow:
            self.sroof(group).box(x0 + t, h + 0.12, z0 + t, x1 - t, h + 0.27, z1 - t, WHITE,
                                  skip=("-y",))
        # Rooftop equipment.
        cx, cz = (x0 + x1) / 2, (z0 + z1) / 2
        roll = rnd.random()
        if roll < 0.4 and min(x1 - x0, z1 - z0) > 6:
            for (lx, lz) in ((-0.8, -0.8), (0.8, -0.8), (-0.8, 0.8), (0.8, 0.8)):
                b.box(cx + lx - 0.1, h + 0.12, cz + lz - 0.1, cx + lx + 0.1, h + 1.6, cz + lz + 0.1, METAL)
            r.prism(octagon(cx, cz, 1.25), h + 1.6, h + 3.4, "#C9C6BE", ao=True)
            if self.with_snow:
                self.sroof(group).prism(octagon(cx, cz, 1.2), h + 3.4, h + 3.55, WHITE)
        elif roll < 0.8:
            for k in range(rnd.randint(2, 4)):
                ux = rnd.uniform(x0 + 1.2, x1 - 2.2)
                uz = rnd.uniform(z0 + 1.2, z1 - 2.2)
                r.box(ux, h + 0.12, uz, ux + 1.0, h + 0.9, uz + 0.8, "#B8BCC0", ao=True)
        else:
            sx, sz = x0 + 1.0, z0 + 1.0
            b.box(sx, h, sz, sx + 3.0, h + 2.6, sz + 3.0, facade, ao=True)
            if self.with_snow:
                self.sroof(group).box(sx, h + 2.6, sz, sx + 3.0, h + 2.75, sz + 3.0, WHITE)

    def shopfront(self, group, face_def, face, lanterns):
        rnd = self.rnd
        plane, a0, a1 = face_def
        sgn = 1 if face in ("+x", "+z") else -1
        b = self.m(group, M_BUILDING)
        lit = rnd.random() < 0.7
        glass = self.m(group, M_WIN_WARM) if lit else b
        glass.quad_on(face, a0 + 0.4, a1 - 0.4, GROUND_Y + 0.1, GROUND_Y + 2.5, plane + sgn * 0.04,
                      WHITE if lit else GLASS_DARK)
        # Awning.
        awning = rnd.choice(["#C8452F", "#2F5FA8", "#3F7F5F", "#E9A23B", "#F1EEE8"])
        d = 1.3
        if face in ("+x", "-x"):
            px0, px1 = sorted((plane, plane + sgn * d))
            b.box(px0, GROUND_Y + 2.75, a0 + 0.2, px1, GROUND_Y + 2.95, a1 - 0.2, awning, skip=())
        else:
            pz0, pz1 = sorted((plane, plane + sgn * d))
            b.box(a0 + 0.2, GROUND_Y + 2.75, pz0, a1 - 0.2, GROUND_Y + 2.95, pz1, awning, skip=())
        # Horizontal sign above the awning.
        sign_mat = rnd.choice([M_SIGN_PINK, M_SIGN_CYAN, M_SIGN_AMBER])
        s = self.m(group, sign_mat)
        width = (a1 - a0) * rnd.uniform(0.55, 0.85)
        ca = (a0 + a1) / 2
        sb0, sb1 = GROUND_Y + 3.05, GROUND_Y + 3.85
        if face in ("+x", "-x"):
            px0, px1 = sorted((plane, plane + sgn * 0.15))
            s.box(px0, sb0, ca - width / 2, px1, sb1, ca + width / 2, WHITE)
        else:
            pz0, pz1 = sorted((plane, plane + sgn * 0.15))
            s.box(ca - width / 2, sb0, pz0, ca + width / 2, sb1, pz1, WHITE)
        self.glyphs(b, face, ca - width / 2, ca + width / 2, sb0, sb1, plane + sgn * 0.17, vertical=False)
        if lanterns:
            lamp = self.m(group, M_LAMP)
            n = int((a1 - a0 - 0.8) / 1.25)
            for k in range(n):
                la = a0 + 0.8 + k * 1.25
                if face in ("+x", "-x"):
                    lx, lz = plane + sgn * 1.0, la
                else:
                    lx, lz = la, plane + sgn * 1.0
                lamp.prism(octagon(lx, lz, 0.24), GROUND_Y + 2.15, GROUND_Y + 2.7,
                           LANTERN if k % 3 else "#F1EEE8")
        if rnd.random() < 0.35:
            if face in ("+x", "-x"):
                self.vending(group, plane, a1 - 2.4, face)
            else:
                self.vending(group, a1 - 2.4, plane, face)
        if rnd.random() < 0.3:
            for k in range(rnd.randint(1, 3)):
                if face in ("+x", "-x"):
                    self.bicycle(group, plane + sgn * (1.7 + k * 0.6), a0 + 0.6, along_x=False)
                else:
                    self.bicycle(group, a0 + 0.6, plane + sgn * (1.7 + k * 0.6), along_x=True)

    def vertical_sign(self, group, face_def, face, h):
        """Tategaki sign sticking out of the facade, glowing at night."""
        rnd = self.rnd
        plane, a0, a1 = face_def
        sgn = 1 if face in ("+x", "+z") else -1
        mat = rnd.choice([M_SIGN_PINK, M_SIGN_CYAN, M_SIGN_AMBER])
        s = self.m(group, mat)
        b = self.m(group, M_BUILDING)
        ca = a0 + 0.8 if rnd.random() < 0.5 else a1 - 1.1
        y0, y1 = GROUND_Y + 4.4, min(h - 0.8, GROUND_Y + 4.4 + rnd.uniform(5, 10))
        if y1 - y0 < 2.5:
            return
        p0, p1 = sorted((plane, plane + sgn * 1.1))
        if face in ("+x", "-x"):
            s.box(p0, y0, ca, p1, y1, ca + 0.3, WHITE, skip=())
            for side, pl in (("-z", ca - 0.02), ("+z", ca + 0.32)):
                self.glyphs(b, side, p0 + 0.05, p1 - 0.05, y0, y1, pl, vertical=True)
        else:
            s.box(ca, y0, p0, ca + 0.3, y1, p1, WHITE, skip=())
            for side, pl in (("-x", ca - 0.02), ("+x", ca + 0.32)):
                self.glyphs(b, side, p0 + 0.05, p1 - 0.05, y0, y1, pl, vertical=True)

    def row_x(self, group, x0, x1, z_street, depth, street, floors, **kw):
        """Lots along X; buildings run from the street line back by up to `depth`."""
        rnd = self.rnd
        empty = kw.pop("empty", 0.0)
        x = x0
        while x1 - x > 5.5:
            w = rnd.uniform(7.0, 13.5)
            if x1 - x - w < 6.0:
                w = x1 - x
            gap = rnd.choice([0.0, 0.0, 0.8, 1.5])
            d = depth * rnd.uniform(0.75, 1.0)
            setback = rnd.uniform(0.3, 1.0)
            if street == "-z":
                bz0, bz1 = z_street + setback, z_street + setback + d
            else:
                bz0, bz1 = z_street - setback - d, z_street - setback
            fl = rnd.randint(*floors)
            if rnd.random() < empty:
                self.tree(group, x + w / 2, (bz0 + bz1) / 2)
            else:
                self.building(group, x, bz0, x + w - gap, bz1, fl, street,
                              side_windows=gap > 0 or x == x0 or x + w >= x1, **kw)
            x += w

    def row_z(self, group, z0, z1, x_street, depth, street, floors, **kw):
        """Lots along Z; buildings run from the street line back by up to `depth`."""
        rnd = self.rnd
        z = z0
        while z1 - z > 5.5:
            w = rnd.uniform(7.0, 13.5)
            if z1 - z - w < 6.0:
                w = z1 - z
            gap = rnd.choice([0.0, 0.0, 0.8, 1.5])
            d = depth * rnd.uniform(0.75, 1.0)
            setback = rnd.uniform(0.3, 1.0)
            if street == "-x":
                bx0, bx1 = x_street + setback, x_street + setback + d
            else:
                bx0, bx1 = x_street - setback - d, x_street - setback
            fl = rnd.randint(*floors)
            self.building(group, bx0, z, bx1, z + w - gap, fl, street,
                          side_windows=gap > 0 or z == z0 or z + w >= z1, **kw)
            z += w

    # ------------------------------------------------------------ districts

    def district(self, name):
        """Each district draws from its own random stream: removing one never changes the others."""
        self.rnd = random.Random("%d-%s" % (self.seed, name))

    def north_west(self):
        # Tall offices and a hotel at the back (the left skyline of the view), mid-rise toward the avenue.
        self.district("NW")
        self.row_x("NW_BACK", -99, -10, -80, 15, "-z", (8, 13), office=True)
        self.row_x("NW_BACK", -99, -60, -62, 14, "-z", (6, 10), office=True)
        self.row_x("NW_BACK", -54, -10, -62, 14, "-z", (5, 9), office=True)
        self.row_x("NW_FRONT", -99, -10, -10.5, 16, "+z", (3, 7), shop=True)
        self.row_x("NW_FRONT", -99, -10, -30, 12, "+z", (4, 8))
        for x in (-88, -64, -40, -20):
            self.tree("NW_FRONT", x, -8.6)
        for x in (-96, -76, -56, -36, -16):
            self.lamp("NW_FRONT", x, -7.6, "+z")

    def north_east(self):
        # Shops on the avenue, a paved plaza with an observation tower behind them.
        self.district("NE")
        self.row_x("NE_FRONT", 10, 99, -10.5, 13, "+z", (3, 6), shop=True)
        self.row_z("NE_BACK", -80, -26, 8.5, 13, "-x", (3, 6), shop=True)
        self.row_x("NE_BACK", 26, 99, -80, 11, "-z", (4, 7))
        self.row_z("NE_BACK", -66, -26, 99, 11, "+x", (3, 5))
        g = self.m("NE_PLAZA", M_GROUND)
        y = GROUND_Y + 0.012
        for i in range(10):
            for j in range(7):
                col = PAVING_ALT if (i + j) % 2 == 0 else "#C4B8A2"
                g.quad_on("+y", 27 + i * 6, 33 + i * 6, -66 + j * 6, -60 + j * 6, y, col)
        self.tower("NE_TOWER", 57, -45)
        for (x, z) in [(31, -62), (83, -62), (31, -30), (83, -30), (45, -64), (69, -64), (45, -28), (69, -28)]:
            self.tree("NE_PLAZA", x, z, scale=0.9)
        for (x, z) in [(40, -46), (74, -46)]:
            self.bench("NE_PLAZA", x, z)
        for x in (16, 36, 56, 76, 96):
            self.lamp("NE_FRONT", x, -7.6, "+z")
        for x in (24, 44, 64, 84):
            self.tree("NE_FRONT", x, -8.6)
        if self.with_snow:
            sg = self.sground("NE")
            for (x, z, r) in [(36, -55, 3.5), (78, -38, 4.0), (50, -32, 2.6), (64, -60, 3.0), (30, -40, 2.2)]:
                self.snow_patch(sg, x, z, r)

    @element
    def tower(self, group, cx, cz):
        """Stylised observation tower (generic, not a real landmark)."""
        b = self.m(group, M_BUILDING)
        steel = "#C9CDD2"
        for (lx, lz) in ((-5, -5), (5, -5), (-5, 5), (5, 5)):
            b.box(cx + lx - 0.6, GROUND_Y, cz + lz - 0.6, cx + lx + 0.6, GROUND_Y + 24, cz + lz + 0.6, steel, ao=True)
        for hh in (7.0, 15.0):
            b.box(cx - 5.6, GROUND_Y + hh, cz - 5.3, cx + 5.6, GROUND_Y + hh + 0.6, cz - 4.7, steel)
            b.box(cx - 5.6, GROUND_Y + hh, cz + 4.7, cx + 5.6, GROUND_Y + hh + 0.6, cz + 5.3, steel)
            b.box(cx - 5.3, GROUND_Y + hh, cz - 4.7, cx - 4.7, GROUND_Y + hh + 0.6, cz + 4.7, steel)
            b.box(cx + 4.7, GROUND_Y + hh, cz - 4.7, cx + 5.3, GROUND_Y + hh + 0.6, cz + 4.7, steel)
        b.box(cx - 7, GROUND_Y + 24, cz - 7, cx + 7, GROUND_Y + 28.5, cz + 7, "#E9E6DF")
        w = self.m(group, M_WIN_WARM)
        for face, plane in (("+x", cx + 7.04), ("-x", cx - 7.04)):
            w.quad_on(face, cz - 6.2, cz + 6.2, GROUND_Y + 25.2, GROUND_Y + 27.4, plane, WHITE)
        for face, plane in (("+z", cz + 7.04), ("-z", cz - 7.04)):
            w.quad_on(face, cx - 6.2, cx + 6.2, GROUND_Y + 25.2, GROUND_Y + 27.4, plane, WHITE)
        r = self.m(group, M_ROOF)
        r.box(cx - 7.4, GROUND_Y + 28.5, cz - 7.4, cx + 7.4, GROUND_Y + 29.0, cz + 7.4, "#7E8A96")
        b.box(cx - 2.6, GROUND_Y + 29.0, cz - 2.6, cx + 2.6, GROUND_Y + 46, cz + 2.6, steel, ao=True)
        b.box(cx - 4.5, GROUND_Y + 46, cz - 4.5, cx + 4.5, GROUND_Y + 50.5, cz + 4.5, "#E9E6DF")
        a = self.m(group, M_SIGN_AMBER)
        for face, plane in (("+x", cx + 4.54), ("-x", cx - 4.54)):
            a.quad_on(face, cz - 4.0, cz + 4.0, GROUND_Y + 47.0, GROUND_Y + 49.6, plane, WHITE)
        for face, plane in (("+z", cz + 4.54), ("-z", cz - 4.54)):
            a.quad_on(face, cx - 4.0, cx + 4.0, GROUND_Y + 47.0, GROUND_Y + 49.6, plane, WHITE)
        r.box(cx - 4.8, GROUND_Y + 50.5, cz - 4.8, cx + 4.8, GROUND_Y + 51.0, cz + 4.8, "#7E8A96")
        b.box(cx - 0.3, GROUND_Y + 51.0, cz - 0.3, cx + 0.3, GROUND_Y + 58.0, cz + 0.3, METAL)
        self.m(group, M_LAMP).box(cx - 0.35, GROUND_Y + 58.0, cz - 0.35, cx + 0.35, GROUND_Y + 58.6, cz + 0.35,
                                  "#FF6A5A", skip=())
        if self.with_snow:
            s = self.sroof("NE_TOWER")
            s.box(cx - 7.4, GROUND_Y + 29.0, cz - 7.4, cx + 7.4, GROUND_Y + 29.15, cz + 7.4, WHITE, skip=("-y",))
            s.box(cx - 4.8, GROUND_Y + 51.0, cz - 4.8, cx + 4.8, GROUND_Y + 51.15, cz + 4.8, WHITE, skip=("-y",))

    def south_east(self):
        """South-east blocks, between the avenue and the shrine: mid-rise on the avenue, a shopping
        street (shotengai) with lanterns, a lane of low houses. The south-west quarter is not built:
        from the camera it was hidden behind these blocks or under the card panel."""
        self.district("SE")
        g_front, g_mid, g_back = "SE_AVENUE", "SE_ARCADE", "SE_HOUSES"
        xa, xb = 10, 99
        ha, hb = 10, 68  # the corner lot is the shrine's
        self.row_x(g_front, xa, xb, 10.5, 15, "-z", (3, 8), shop=True)
        self.row_x(g_mid, xa, xb, 45.5, 12, "+z", (2, 3), shop=True, lanterns=True)
        self.row_x(g_mid, xa, xb, 52.5, 10, "-z", (2, 3), shop=True, lanterns=True)
        self.row_x(g_back, ha, hb, 68, 10, "-z", (2, 2), style="house", empty=0.15)
        self.row_x(g_back, ha, hb, 97.2, 10, "+z", (2, 2), style="house", empty=0.2)
        # Shotengai paving, a residential lane, and an entrance gate sign on the cross street.
        g = self.m(g_mid, M_GROUND)
        g.quad_on("+y", xa, xb, 46, 52, GROUND_Y + 0.012, "#B8A88F")
        g.quad_on("+y", xa, xb, 63.5, 67.5, GROUND_Y + 0.012, "#A9A398")
        gx = 8.0
        b = self.m(g_mid, M_BUILDING)
        b.box(gx, GROUND_Y, 45.6, gx + 0.4, GROUND_Y + 5.6, 46.0, METAL)
        b.box(gx, GROUND_Y, 52.0, gx + 0.4, GROUND_Y + 5.6, 52.4, METAL)
        s = self.m(g_mid, M_SIGN_PINK)
        s.box(gx - 0.1, GROUND_Y + 4.6, 45.6, gx + 0.5, GROUND_Y + 5.9, 52.4, WHITE)
        self.glyphs(b, "-x", 46.0, 52.0, GROUND_Y + 4.6, GROUND_Y + 5.9, gx - 0.12, vertical=False)
        for x in range(xa + 6, xb - 3, 20):
            self.tree(g_front, x, 8.6)
            self.lamp(g_front, x + 10, 7.6, "-z")
        self.utility_poles(g_back, [(7.4, z) for z in (14, 38, 62, 86)], along_x=False)
        self.utility_poles(g_back, [(x, 65.5) for x in range(ha + 4, hb, 22)], along_x=True)
        # Poles along the street in front of the shrine: wires against the sky at the bottom right.
        self.utility_poles("SE_FRONT", [(110.6, z) for z in (64, 84, 104)], along_x=False)
        if self.with_snow:
            sg = self.sground("E")
            for _ in range(10):
                x = self.rnd.uniform(xa + 4, xb - 4)
                z = self.rnd.choice([self.rnd.uniform(64.5, 66.5), self.rnd.uniform(8, 9.5),
                                     self.rnd.uniform(47.5, 50.5)])
                self.snow_patch(sg, x, z, self.rnd.uniform(1.0, 2.0))
            for _ in range(4):
                self.snow_patch(sg, 4.0, self.rnd.uniform(20, 95), 0.9, y=0.0)

    def east_row(self):
        """Across the street east of the block: narrow shops and flats that close the right edge
        of wide car screens (behind them the tile ends)."""
        self.district("EAST")
        self.row_z("EAST_ROW", -80, -10, 110.4, 6.6, "-x", (3, 6), shop=True)
        self.row_z("EAST_ROW", 10, 58, 110.4, 6.6, "-x", (3, 5), shop=True)
        for z in (-60, -30, 25, 45):
            self.tree("EAST_ROW", 108.6, z)

    @element
    def shrine(self):
        """The shrine precinct in the front corner: the first thing the camera sees.
        A vermilion torii facing the street, a stone approach, a hall with a deep copper roof
        on a stone base, stone lanterns, a low vermilion fence, a big old tree and sakura."""
        self.district("SHRINE")
        g = "SHRINE"
        b = self.m(g, M_BUILDING)
        gr = self.m(g, M_GROUND)
        x0, z0, x1, z1 = 69.0, 69.0, 97.5, 97.5
        cx = 84.0
        # Gravel court and the stone approach (sandō) from the torii to the hall.
        gr.quad_on("+y", x0, x1, z0, z1, GROUND_Y + 0.012, "#D9D2C3")
        gr.box(cx - 1.5, GROUND_Y, 85.5, cx + 1.5, GROUND_Y + 0.06, z1, "#B9B3A6", skip=("-y", "-x", "+x", "-z", "+z"))
        for k in range(8):
            z = 86.4 + k * 1.45
            gr.quad_on("+y", cx - 1.45, cx + 1.45, z, z + 0.06, GROUND_Y + 0.07, "#9E978A")
        # Torii: two pillars, the lower tie beam (nuki) and the black-capped top beam (kasagi).
        tz = 94.0
        for dx in (-2.45, 2.45):
            b.prism(octagon(cx + dx, tz, 0.3), GROUND_Y, GROUND_Y + 5.6, VERMILION, top=False, ao=True)
            b.box(cx + dx - 0.36, GROUND_Y, tz - 0.36, cx + dx + 0.36, GROUND_Y + 0.5, tz + 0.36, "#2A2D31")
        b.box(cx - 3.3, GROUND_Y + 4.3, tz - 0.2, cx + 3.3, GROUND_Y + 4.7, tz + 0.2, VERMILION)
        b.box(cx - 0.18, GROUND_Y + 4.7, tz - 0.16, cx + 0.18, GROUND_Y + 5.5, tz + 0.16, VERMILION)
        b.box(cx - 3.9, GROUND_Y + 5.5, tz - 0.3, cx + 3.9, GROUND_Y + 5.85, tz + 0.3, VERMILION)
        b.box(cx - 4.3, GROUND_Y + 5.85, tz - 0.38, cx + 4.3, GROUND_Y + 6.2, tz + 0.38, "#2A2D31", skip=())
        # Hall (haiden) on a stone base, vermilion posts along the front veranda.
        hx0, hx1, hz0, hz1 = 78.5, 89.5, 75.5, 82.5
        b.box(hx0 - 0.8, GROUND_Y, hz0 - 0.8, hx1 + 0.8, GROUND_Y + 0.6, hz1 + 1.6, STONE, ao=True)
        yb = GROUND_Y + 0.6
        b.box(hx0, yb, hz0, hx1, yb + 3.2, hz1, "#E9DFCC", ao=True)
        b.quad_on("+z", cx - 2.0, cx + 2.0, yb + 0.1, yb + 2.5, hz1 + 0.02, "#4A3A2E")
        for k in range(5):
            px = hx0 + 0.2 + k * (hx1 - hx0 - 0.4) / 4
            b.prism(octagon(px, hz1 + 1.0, 0.17), yb, yb + 3.2, VERMILION, top=False)
        b.box(hx0, yb + 2.95, hz1, hx1, yb + 3.2, hz1 + 1.2, VERMILION)
        self.m(g, M_ROOF).gable(hx0, hz0, hx1, hz1 + 1.2, yb + 3.2, 3.0, "#4E6B5E", overhang=1.25)
        b.box(hx0 - 1.1, yb + 6.15, (hz0 + hz1 + 1.2) / 2 - 0.22, hx1 + 1.1, yb + 6.45,
              (hz0 + hz1 + 1.2) / 2 + 0.22, "#2F3B36")  # ridge
        if self.with_snow:
            self.sroof(g).gable(hx0, hz0, hx1, hz1 + 1.2, yb + 3.2, 3.0, WHITE, overhang=1.15, lift=0.15, ends=False)
        # Stone lanterns (tōrō) along the approach; their fire boxes glow at night.
        for (lx, lz) in [(cx - 3.2, 88.0), (cx + 3.2, 88.0), (cx - 3.2, 92.0), (cx + 3.2, 92.0)]:
            b.box(lx - 0.45, GROUND_Y, lz - 0.45, lx + 0.45, GROUND_Y + 0.35, lz + 0.45, STONE, ao=True)
            b.prism(octagon(lx, lz, 0.16), GROUND_Y + 0.35, GROUND_Y + 1.25, STONE, top=False)
            b.box(lx - 0.45, GROUND_Y + 1.25, lz - 0.45, lx + 0.45, GROUND_Y + 1.38, lz + 0.45, STONE)
            self.m(g, M_LAMP).box(lx - 0.3, GROUND_Y + 1.38, lz - 0.3, lx + 0.3, GROUND_Y + 1.85, lz + 0.3, "#F1EEE8", skip=())
            b.box(lx - 0.55, GROUND_Y + 1.85, lz - 0.55, lx + 0.55, GROUND_Y + 2.05, lz + 0.55, STONE)
            b.box(lx - 0.18, GROUND_Y + 2.05, lz - 0.18, lx + 0.18, GROUND_Y + 2.3, lz + 0.18, STONE)
        # Low vermilion fence (tamagaki) around the court, open at the torii.
        for (a0, a1, fixed, along_x) in [(x0, x1, z0, True), (z0, z1, x0, False), (z0, z1, x1 - 0.3, False),
                                         (x0, cx - 4.6, z1 - 0.3, True), (cx + 4.6, x1, z1 - 0.3, True)]:
            self.fence(b, a0, a1, fixed, along_x)
        # A small pond with a stone rim (the scene's M_Water: ripples in the rain).
        pc = (75.2, 91.6)
        b.prism(octagon(pc[0], pc[1], 3.6), GROUND_Y, GROUND_Y + 0.3, STONE, ao=True)
        self.m(g, M_WATER).prism(octagon(pc[0], pc[1], 3.25), GROUND_Y + 0.3, GROUND_Y + 0.32, WHITE)
        for (rx, rz, rr) in [(72.4, 89.3, 0.6), (78.3, 93.9, 0.5), (73.0, 94.6, 0.45)]:
            b.prism(octagon(rx, rz, rr, phase=0.3), GROUND_Y + 0.25, GROUND_Y + 0.6, "#8E8A82")
        # A big old tree behind the hall, sakura in the court.
        self.tree(g, 72.8, 73.6, scale=1.5)
        for (x, z, s) in [(71.8, 85.4, 1.1), (94.6, 76.0, 1.2), (94.6, 90.0, 1.1)]:
            self.tree(g, x, z, sakura=True, scale=s)

    def fence(self, mesh, a0, a1, fixed, along_x, h=1.1):
        """Posts every ~2 m and two rails; along X at z = fixed, or along Z at x = fixed."""
        n = max(1, int(round((a1 - a0) / 2.0)))
        for k in range(n + 1):
            a = a0 + k * (a1 - a0) / n
            if along_x:
                mesh.box(a - 0.1, GROUND_Y, fixed, a + 0.1, GROUND_Y + h, fixed + 0.2, VERMILION)
            else:
                mesh.box(fixed, GROUND_Y, a - 0.1, fixed + 0.2, GROUND_Y + h, a + 0.1, VERMILION)
        for y in (h * 0.45, h - 0.12):
            if along_x:
                mesh.box(a0, GROUND_Y + y, fixed + 0.04, a1, GROUND_Y + y + 0.12, fixed + 0.16, VERMILION)
            else:
                mesh.box(fixed + 0.04, GROUND_Y + y, a0, fixed + 0.16, GROUND_Y + y + 0.12, a1, VERMILION)

    def snow_patch(self, mesh, x, z, r, y=GROUND_Y + 0.02):
        """Irregular flat snow patch (octagon with jittered radius)."""
        ring = []
        for i in range(8):
            a = i * math.pi / 4 + self.rnd.uniform(-0.2, 0.2)
            rr = r * self.rnd.uniform(0.7, 1.15)
            ring.append((x + rr * math.cos(a), z + rr * math.sin(a) * 0.8))
        mesh.prism(ring, y, y + 0.08, WHITE)

    def snow_cover(self):
        """Heavy snow (M4): a thin white sheet over every lot (sidewalks, yards, plaza, lanes)
        and snow banks along the kerbs, while the middle of the roads stays clear asphalt.
        Buildings stand on the same lots and simply hide the sheet under them."""
        y = GROUND_Y + 0.035
        inset = 0.35  # keep the kerb line visible
        for group, (x0, z0, x1, z1) in [("NW", (-100, NORTH, -5, -7)), ("NE", (5, NORTH, 100, -7)),
                                        ("E", (5, 7, 100, 100)), ("FRONT", (FRONT_X0, 107, EAST, SOUTH)),
                                        ("FRONT", (107, 7, EAST, 107)), ("NE", (107, NORTH, EAST, -7))]:
            self.sground(group).quad_on("+y", x0 + inset, x1 - inset, z0 + inset, z1 - inset, y, WHITE)
        # Banks of ploughed snow along the kerbs (avenue along X, cross street along Z, the streets
        # in front of the shrine).
        yb = 0.045
        self.sground("NW").quad_on("+y", -100, -5.2, -7.0, -5.5, yb, WHITE)
        self.sground("NE").quad_on("+y", 5.2, 100, -7.0, -5.5, yb, WHITE)
        self.sground("E").quad_on("+y", 5.2, 100, 5.5, 7.0, yb, WHITE)
        self.sground("NW").quad_on("+y", -5.0, -3.9, NORTH, -7.2, yb, WHITE)
        self.sground("NE").quad_on("+y", 3.9, 5.0, NORTH, -7.2, yb, WHITE)
        self.sground("E").quad_on("+y", 3.9, 5.0, 7.2, 100, yb, WHITE)
        f = self.sground("FRONT")
        f.quad_on("+y", FRONT_X0, 99.0, 100.2, 101.2, yb, WHITE)
        f.quad_on("+y", 100.2, 101.2, 7.2, 99.0, yb, WHITE)
        f.quad_on("+y", FRONT_X0, 106.0, 105.8, 106.8, yb, WHITE)
        f.quad_on("+y", 105.8, 106.8, 7.2, 105.6, yb, WHITE)

    def build(self):
        self.plinth()
        self.north_west()
        self.north_east()
        self.south_east()
        self.east_row()
        self.shrine()
        if self.with_snow:
            self.district("SNOW")
            self.snow_cover()
            sg = self.sground("NW")
            for x in (-90, -70, -45, -25):
                self.snow_patch(sg, x, -8.6, self.rnd.uniform(1.0, 1.6))
            sg = self.sground("FRONT")
            for (x, z) in [(70, 110.5), (88, 111.5), (110.5, 76), (111.5, 92), (66, 98.6), (98.6, 70)]:
                self.snow_patch(sg, x, z, self.rnd.uniform(0.8, 1.5))
        meshes = list(self.meshes.values()) + list(self.snow_roof.values()) + list(self.snow_ground.values())
        return QUARTER_MATERIALS, meshes, [precip_volume()]


def _region(group):
    return "N" if group.startswith(("NW", "NE")) else group[:2]


# The camera of city.json (osaka): eye over the corner in front of the shrine, looking north-west.
VIEW_EYE = (104.0, 124.0)
VIEW_HEADING = -24.0  # degrees: 0 = north (-Z), 90 = east (+X)


def precip_volume():
    """FX_PRECIP_VOLUME (M5): a box turned to face the camera, from ~10 m to ~130 m in front of it
    and 32 m high — rain and snow only where they are seen, dense enough near the camera."""
    h = math.radians(VIEW_HEADING)
    fwd = (math.sin(h), -math.cos(h))
    near, far, half_width, top = 10.0, 130.0, 50.0, 32.0
    mid = (near + far) / 2
    centre = (VIEW_EYE[0] + fwd[0] * mid, top / 2, VIEW_EYE[1] + fwd[1] * mid)
    # Turn the box about Y so its local Z runs along the view.
    a = math.atan2(-fwd[0], -fwd[1])
    rotation = (0.0, math.sin(a / 2), 0.0, math.cos(a / 2))
    return EmptyNode("FX_PRECIP_VOLUME", centre, (half_width, top / 2, (far - near) / 2),
                     {"role": "precipitation volume (M5): unit cube scaled to half extents"}, rotation)


def _darker(color, k=0.85):
    rgb = hex_to_linear(color)
    return tuple(c * k for c in rgb)


def build_quarter(args):
    if "--palette" in args:
        set_palette(args[args.index("--palette") + 1])
    q = Quarter(seed=7, snow="--no-snow" not in args, split="--split" in args)
    result = q.build()
    if q.split:
        # Sidecar for the visibility pass: element id -> kind, district, footprint.
        info = {}
        for (group, _mat), mesh in q.meshes.items():
            if group not in q.elements or not mesh.positions:
                continue
            e = info.setdefault(group, dict(q.elements[group], box=[1e9, 1e9, 1e9, -1e9, -1e9, -1e9]))
            for p in mesh.positions:
                for i in range(3):
                    e["box"][i] = min(e["box"][i], p[i])
                    e["box"][i + 3] = max(e["box"][i + 3], p[i])
        with open(args[args.index("--split") + 1], "w") as f:
            json.dump(info, f, indent=0)
    return result


SCENES = {"cube": build_cube, "quarter": build_quarter}

if __name__ == "__main__":
    if len(sys.argv) < 3 or sys.argv[1] not in SCENES:
        print(__doc__)
        print("scenes: %s" % ", ".join(sorted(SCENES)))
        sys.exit(2)
    write_glb(sys.argv[2], *SCENES[sys.argv[1]](sys.argv[3:]))
