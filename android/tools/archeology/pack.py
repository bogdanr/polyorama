"""Build an artefact pack for the units from prepare.py's arrays (plan archeology v1, M1).

    python3 -I pack.py <recipe.json> <prepared_dir> <pack_dir>

The pack is a directory the agent reads from files/archeology/<id>/ (ArchPack.kt reads it):

  meta.json      id, dims_cm, lods [{file, verts, tris}], textures, material, source/licence
  lod<i>.bin     one mesh per level of detail, little endian:
                   "ARCM" | u32 version 1 | u32 flags (1 = tangents, 2 = colours) | u32 verts | u32 indices
                   | f32 bbox min xyz | f32 bbox max xyz | (pad to 48 bytes)
                   | verts x 16 B: u16 x,y,z quantised to the bbox, u16 0
                                   i16 x2 octahedral normal (snorm)
                                   u16 s,t (t = 0 at the image's top row)
                   | [flags & 1: verts x 4 B: i8 tangent xyz, i8 handedness]
                   | [flags & 2: verts x 4 B: u8 sRGB colour + 255 (scans coloured per vertex)]
                   | indices x u32
                 Metres, Y up, +Z towards the viewer, centred on the bounding box.
  albedo.ktx     KTX 1, ASTC 5x5 (GL_COMPRESSED_RGBA_ASTC_5x5_KHR; the agent uploads it as the sRGB
                 variant), full mip chain to 1x1, at most 4096 px: the agent may skip top levels on a
                 tight budget. Absent for scans coloured per vertex.
  normal.ktx     ASTC 5x5 normal map. Baked packs: object space, RGB = Blender's XYZ (meta "layout":
                 "object"; the shader swaps to GL axes). A scan's own tangent-space map: astcenc's
                 normal mode, X in RGB, Y in alpha, Z rebuilt in the shader ("layout": "xa").

Blocks come from ARM's astcenc (toolchain/astcenc, -thorough). ASTC 5x5 = 5.12 bits/texel: sharper
than ETC at a similar size, and both GPUs we target (Mali-G31, G52) decode it natively.
"""
import json, os, struct, subprocess, sys, tempfile
import numpy as np
from PIL import Image

Image.MAX_IMAGE_PIXELS = None
ASTCENC = "/mnt/nvme0n1p6/hy300/toolchain/astcenc/bin/astcenc-avx2"
GL_COMPRESSED_RGBA_ASTC_5x5 = 0x93B2
GL_RGBA = 0x1908
BLOCK = 5
KTX_ID = b"\xabKTX 11\xbb\r\n\x1a\n"
MAX_PX = 4096


def oct_encode(n):
    """Unit vectors -> 2 snorm16 (octahedral)."""
    n = n / np.maximum(np.abs(n).sum(1, keepdims=True), 1e-12)
    x, y, z = n[:, 0], n[:, 1], n[:, 2]
    neg = z < 0
    ox = np.where(neg, (1 - np.abs(y)) * np.sign(x + (x == 0)), x)
    oy = np.where(neg, (1 - np.abs(x)) * np.sign(y + (y == 0)), y)
    return np.round(np.stack([ox, oy], 1).clip(-1, 1) * 32767).astype(np.int16)


def write_mesh(npz, path):
    d = np.load(npz)
    pos, nrm, uv, idx = d["pos"], d["nrm"], d["uv"], d["idx"].reshape(-1)
    tan = d["tan"] if "tan" in d.files else None
    col = d["col"] if "col" in d.files else None
    lo, hi = pos.min(0), pos.max(0)
    q = np.round((pos - lo) / np.maximum(hi - lo, 1e-9) * 65535).astype(np.uint16)
    n = len(pos)
    v = np.zeros((n, 8), np.uint16)
    v[:, :3] = q
    v[:, 4:6] = oct_encode(nrm.astype(np.float64)).view(np.uint16)
    st = np.stack([uv[:, 0], 1 - uv[:, 1]], 1)
    v[:, 6:8] = np.round(st.clip(0, 1) * 65535).astype(np.uint16)
    flags = (1 if tan is not None else 0) | (2 if col is not None else 0)
    head = b"ARCM" + struct.pack("<4I6f", 1, flags, n, len(idx), *lo, *hi)
    head += b"\0" * (48 - len(head))
    with open(path, "wb") as f:
        f.write(head)
        f.write(v.astype("<u2").tobytes())
        if tan is not None:
            t = np.concatenate([tan[:, :3] / np.maximum(np.linalg.norm(tan[:, :3], axis=1, keepdims=True), 1e-12),
                                np.sign(tan[:, 3:] + (tan[:, 3:] == 0))], 1)
            f.write(np.round(t * 127).astype(np.int8).tobytes())
        if col is not None:
            c = np.asarray(col, np.uint8).copy()
            c[:, 3] = 255
            f.write(c.tobytes())
        f.write(idx.astype("<u4").tobytes())
    return {"verts": int(n), "tris": int(len(idx) // 3)}


def write_ktx(src, path, normal=False, object_space=False, grade=None):
    im = Image.open(src).convert("RGB")
    if grade:
        # Recipe "grade": {"gain": [r, g, b], "gamma": g} on the sRGB albedo. A scan's gold can come
        # out as dull bronze (the Ţufalău axe): brighter and yellower here, before compression.
        import numpy as np
        a = np.asarray(im).astype(np.float32) / 255
        a = np.clip(a * np.array(grade.get("gain", [1, 1, 1]), np.float32), 0, 1) ** grade.get("gamma", 1.0)
        im = Image.fromarray((a * 255 + 0.5).astype(np.uint8))
    side = min(MAX_PX, max(im.size))
    im = im.resize((side, side), Image.LANCZOS) if im.size != (side, side) else im
    levels = []
    with tempfile.TemporaryDirectory(dir=os.environ.get("TMPDIR")) as tmp:
        s = side
        while s >= 1:
            lvl = im if s == side else im.resize((s, s), Image.LANCZOS)
            png, out = os.path.join(tmp, "l.png"), os.path.join(tmp, "l.astc")
            lvl.save(png)
            if normal and object_space:
                mode = ["-cl", png, out, "%dx%d" % (BLOCK, BLOCK), "-thorough"]
            elif normal:
                mode = ["-cl", png, out, "%dx%d" % (BLOCK, BLOCK), "-thorough", "-normal"]
            else:
                mode = ["-cs", png, out, "%dx%d" % (BLOCK, BLOCK), "-thorough"]
            subprocess.run([ASTCENC] + mode + ["-silent"], check=True, capture_output=True)
            data = open(out, "rb").read()[16:]  # the .astc file's own header
            blocks = -(-s // BLOCK)
            assert len(data) == blocks * blocks * 16, (s, len(data))
            levels.append(data)
            s //= 2
    with open(path, "wb") as f:
        f.write(KTX_ID)
        f.write(struct.pack("<13I", 0x04030201, 0, 1, 0, GL_COMPRESSED_RGBA_ASTC_5x5, GL_RGBA,
                            side, side, 0, 0, 1, len(levels), 0))
        for data in levels:
            f.write(struct.pack("<I", len(data)))
            f.write(data)
            f.write(b"\0" * (-len(data) % 4))
    info = {"file": os.path.basename(path), "px": side, "levels": len(levels), "format": "astc5x5"}
    if normal:
        info["layout"] = "object" if object_space else "xa"
    return info


def main():
    recipe = json.load(open(sys.argv[1]))
    prep, out = sys.argv[2], sys.argv[3]
    os.makedirs(out, exist_ok=True)
    for f in os.listdir(out) if os.path.isdir(out) else []:
        if f.startswith("lod") and f.endswith(".bin"):
            os.remove(os.path.join(out, f))
    meta = {"format": "polyorama.artefact", "version": 2, "id": recipe["id"],
            "dims_cm": json.load(open(os.path.join(prep, "dims.json")))["dims_cm"],
            "material": recipe.get("material", {"roughness": 0.7, "specular": 0.3}),
            "source": recipe.get("source", {}), "lods": [], "textures": {}}
    baked = os.path.exists(os.path.join(prep, "mesh.npz"))
    if baked:
        # prepare.py's bake: one mesh, its normal map [and colour] baked from the full scan.
        info = write_mesh(os.path.join(prep, "mesh.npz"), os.path.join(out, "lod0.bin"))
        meta["lods"].append({"file": "lod0.bin", **info})
        print("mesh", info)
    i = 0
    while not baked and os.path.exists(os.path.join(prep, "lod%d.npz" % i)):
        info = write_mesh(os.path.join(prep, "lod%d.npz" % i), os.path.join(out, "lod%d.bin" % i))
        meta["lods"].append({"file": "lod%d.bin" % i, **info})
        print("lod%d" % i, info)
        i += 1
    # ARCH_TEX=0: keep the textures already in the pack (re-cut LODs without re-encoding ASTC).
    old = os.path.join(out, "meta.json")
    if os.environ.get("ARCH_TEX", "1") == "0" and os.path.exists(old):
        meta["textures"] = json.load(open(old))["textures"]
        json.dump(meta, open(os.path.join(out, "meta.json"), "w"), indent=1)
        print("textures kept", meta["textures"])
        return
    albedo = os.path.join(prep, "albedo.png") if baked and os.path.exists(os.path.join(prep, "albedo.png")) else recipe.get("albedo")
    normal = os.path.join(prep, "normal.png") if baked else recipe.get("normal_map")
    if albedo:
        meta["textures"]["albedo"] = write_ktx(albedo, os.path.join(out, "albedo.ktx"), grade=recipe.get("grade"))
    if normal:
        obj = baked and os.path.exists(os.path.join(prep, "bake.json")) and \
            json.load(open(os.path.join(prep, "bake.json"))).get("normal_space") == "object"
        meta["textures"]["normal"] = write_ktx(normal, os.path.join(out, "normal.ktx"), normal=True, object_space=obj)
    json.dump(meta, open(os.path.join(out, "meta.json"), "w"), indent=1)
    print("textures", meta["textures"])


if __name__ == "__main__":
    main()
