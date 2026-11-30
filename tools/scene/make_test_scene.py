#!/usr/bin/env python3
"""Generates simple box-based glTF scenes (.glb) for Machi without Blender.

The output follows the same naming conventions as a real city scene
(material prefixes M_*, node names SNOW_ROOF_*, ...), so the app code can be
developed and tested before the real PLATEAU-based model exists.

Usage:
    python3 tools/scene/make_test_scene.py cube  app/src/main/assets/debug/test_cube.glb

Units are metres, Y is up (glTF), the origin is the centre of the block at
ground level.
"""
import json
import struct
import sys


def srgb_to_linear(c):
    return c / 12.92 if c <= 0.04045 else ((c + 0.055) / 1.055) ** 2.4


def hex_to_linear(hex_color):
    h = hex_color.lstrip("#")
    rgb = [int(h[i:i + 2], 16) / 255.0 for i in (0, 2, 4)]
    return [srgb_to_linear(c) for c in rgb]


class Material:
    def __init__(self, name, color, roughness=0.8, metallic=0.0, emissive=None, emissive_strength=1.0):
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
            m["emissiveFactor"] = hex_to_linear(self.emissive)
            if self.emissive_strength != 1.0:
                m["extensions"] = {"KHR_materials_emissive_strength": {"emissiveStrength": self.emissive_strength}}
        return m


# Each face: outward normal and 4 corners (counter-clockwise seen from outside).
_FACES = [
    ((1, 0, 0), [(1, 0, 1), (1, 0, 0), (1, 1, 0), (1, 1, 1)]),
    ((-1, 0, 0), [(0, 0, 0), (0, 0, 1), (0, 1, 1), (0, 1, 0)]),
    ((0, 1, 0), [(0, 1, 1), (1, 1, 1), (1, 1, 0), (0, 1, 0)]),
    ((0, -1, 0), [(0, 0, 0), (1, 0, 0), (1, 0, 1), (0, 0, 1)]),
    ((0, 0, 1), [(0, 0, 1), (1, 0, 1), (1, 1, 1), (0, 1, 1)]),
    ((0, 0, -1), [(1, 0, 0), (0, 0, 0), (0, 1, 0), (1, 1, 0)]),
]


class Mesh:
    """A node with one primitive: several axis-aligned boxes merged together."""

    def __init__(self, node_name, material, boxes):
        self.node_name = node_name
        self.material = material
        self.boxes = boxes  # (x0, y0, z0, x1, y1, z1) in world space

    def geometry(self):
        xs = [b[0] for b in self.boxes] + [b[3] for b in self.boxes]
        ys = [b[1] for b in self.boxes] + [b[4] for b in self.boxes]
        zs = [b[2] for b in self.boxes] + [b[5] for b in self.boxes]
        # Pivot at the bottom centre: lets snow layers grow from their base later.
        pivot = ((min(xs) + max(xs)) / 2.0, min(ys), (min(zs) + max(zs)) / 2.0)
        positions, normals, indices = [], [], []
        for (x0, y0, z0, x1, y1, z1) in self.boxes:
            for normal, corners in _FACES:
                base = len(positions)
                for (cx, cy, cz) in corners:
                    positions.append((
                        (x1 if cx else x0) - pivot[0],
                        (y1 if cy else y0) - pivot[1],
                        (z1 if cz else z0) - pivot[2],
                    ))
                    normals.append(normal)
                indices += [base, base + 1, base + 2, base, base + 2, base + 3]
        return pivot, positions, normals, indices


def write_glb(path, materials, meshes):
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
        pivot, positions, normals, indices = mesh.geometry()
        if len(positions) > 65535:
            raise ValueError("mesh %s is too large for 16-bit indices" % mesh.node_name)
        pos_view = add_view(b"".join(struct.pack("<3f", *p) for p in positions), 34962)
        nrm_view = add_view(b"".join(struct.pack("<3f", *n) for n in normals), 34962)
        idx_view = add_view(struct.pack("<%dH" % len(indices), *indices), 34963)
        accessors.append({
            "bufferView": pos_view, "componentType": 5126, "count": len(positions), "type": "VEC3",
            "min": [min(p[i] for p in positions) for i in range(3)],
            "max": [max(p[i] for p in positions) for i in range(3)],
        })
        pos_acc = len(accessors) - 1
        accessors.append({"bufferView": nrm_view, "componentType": 5126, "count": len(normals), "type": "VEC3"})
        nrm_acc = len(accessors) - 1
        accessors.append({"bufferView": idx_view, "componentType": 5123, "count": len(indices), "type": "SCALAR"})
        idx_acc = len(accessors) - 1
        gltf_meshes.append({
            "name": mesh.node_name,
            "primitives": [{
                "attributes": {"POSITION": pos_acc, "NORMAL": nrm_acc},
                "indices": idx_acc,
                "material": mat_index[mesh.material],
            }],
        })
        nodes.append({"name": mesh.node_name, "mesh": len(gltf_meshes) - 1, "translation": list(pivot)})

    while len(bin_data) % 4:
        bin_data.append(0)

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
    triangles = sum(len(m.geometry()[3]) // 3 for m in meshes)
    print("wrote %s: %d nodes, %d materials, %d triangles, %d bytes" % (
        path, len(nodes), len(materials), triangles, total))


def build_cube():
    """M1: one cube on a plinth — enough to check the surface, camera and stable area."""
    materials = [
        Material("M_Base_Plinth", "#B9AE9E", roughness=0.95),
        Material("M_Ground_Asphalt", "#6E7178", roughness=0.9),
        Material("M_Building_Test", "#E8DCCB", roughness=0.7),
        Material("M_Roof_Test", "#C0504D", roughness=0.6),
    ]
    meshes = [
        Mesh("BASE_Plinth", "M_Base_Plinth", [(-40, -6, -40, 40, -0.2, 40)]),
        Mesh("GROUND_Asphalt", "M_Ground_Asphalt", [(-40, -0.2, -40, 40, 0, 40)]),
        Mesh("BUILDING_TestCube", "M_Building_Test", [(-15, 0, -15, 15, 30, 15)]),
        Mesh("ROOF_TestCube", "M_Roof_Test", [(-16, 30, -16, 16, 32, 16)]),
    ]
    return materials, meshes


SCENES = {"cube": build_cube}

if __name__ == "__main__":
    if len(sys.argv) != 3 or sys.argv[1] not in SCENES:
        print(__doc__)
        print("scenes: %s" % ", ".join(sorted(SCENES)))
        sys.exit(2)
    write_glb(sys.argv[2], *SCENES[sys.argv[1]]())
