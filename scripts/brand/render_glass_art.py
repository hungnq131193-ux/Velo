#!/usr/bin/env python3
"""The picture behind Velo's glass (app/res/drawable-nodpi/velo_glass_*.webp): wide ribbons fanned like pages.

A real 3D scene, path traced: crisp lit edges for the lens to bend, soft slopes for text to lie on. The render is then
graded: "light" is the picture of the Liquid look, whatever the theme; "dark" only shows inside toolbar buttons on a
dark web page; "incognito" behind incognito tabs. Needs Blender 4.5, numpy and Pillow; about three minutes:

    blender -b -P scripts/brand/render_glass_art.py -- render.png
    python3 scripts/brand/render_glass_art.py render.png
"""
import math
import os
import sys

import numpy as np

W, H = 720, 1600
OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "app", "res", "drawable-nodpi")
PAGES, ROLL = 12, math.radians(32)
# darkest to lightest, and the gamma that decides which end the picture leans to
GRADES = {
    "light": ((0x5FB4F7, 0x86CAFB, 0xB0DEFD, 0xD8EFFE, 0xFFFFFF), 0.75),
    "dark": ((0x060D1E, 0x0C1C3A, 0x15305F, 0x23497F, 0x5F8FCE), 1.15),
    "incognito": ((0x0C0914, 0x181227, 0x282040, 0x3A3060, 0x786AB2), 1.15),
}


def rgb(c):
    return np.array([c >> 16 & 255, c >> 8 & 255, c & 255], np.float32) / 255


def ramp(t, colours):
    x = np.clip(t, 0, 1) * (len(colours) - 1)
    i = np.minimum(x.astype(int), len(colours) - 2)
    f = (x - i)[..., None]
    return colours[i] * (1 - f) + colours[i + 1] * f


def page(k):
    """Points and colours of one page: it leaves the spine at its own angle and curls."""
    along, r = np.meshgrid(np.linspace(-17, 17, 300), np.linspace(0, 1, 70), indexing="ij")
    q = k / (PAGES - 1)
    ph = along * .21
    spine = -.6 + 2.3 * np.sin(ph * 1.5 + .4)
    step = (9.5 - 2.2 * abs(q - .5) + np.sin(k * .9 + ph * 1.2)) / 69
    lean = math.pi * (.985 - .97 * q) + .30 * np.sin(ph * 1.7 + .8 + q * 1.4)
    curl = (-.95 + .55 * np.sin(ph * 1.3 + q * 2.2)) * (.35 + .5 * q) + .25 * (1 - q)
    a = lean + curl * r ** 1.2
    x = spine + np.cumsum(np.cos(a) * step, 1)
    z = np.maximum(np.cumsum(np.sin(a) * step, 1), -1.2 + .02 * k)
    y = along + .28 * (x - spine) * np.sin(ph + .3)
    c, s = math.cos(ROLL), math.sin(ROLL)
    return np.stack([x * c - y * s, x * s + y * c, z], -1), .02 + r ** 1.15 + .10 * np.sin(ph * 2.3 + k * .5)


def render(path):
    import bpy
    from mathutils import Vector

    def lin(c):
        v = rgb(c)
        return np.where(v <= .04045, v / 12.92, ((v + .055) / 1.055) ** 2.4)

    bpy.ops.wm.read_factory_settings(use_empty=True)
    sc = bpy.context.scene

    def add(name, data):
        o = bpy.data.objects.new(name, data)
        sc.collection.objects.link(o)
        return o

    m = bpy.data.materials.new("page")
    m.use_nodes = True
    n, link = m.node_tree.nodes, m.node_tree.links.new
    satin, tint = n["Principled BSDF"], n.new("ShaderNodeVertexColor")
    glow, mix = n.new("ShaderNodeBsdfTranslucent"), n.new("ShaderNodeMixShader")
    tint.layer_name = "Col"
    mix.inputs[0].default_value = .42
    satin.inputs["Roughness"].default_value = .33
    satin.inputs["Coat Weight"].default_value = .5
    satin.inputs["Coat Roughness"].default_value = .12
    link(tint.outputs[0], satin.inputs["Base Color"])
    link(tint.outputs[0], glow.inputs["Color"])
    link(satin.outputs[0], mix.inputs[1])
    link(glow.outputs[0], mix.inputs[2])
    link(mix.outputs[0], n["Material Output"].inputs["Surface"])

    shades = np.stack([lin(c) for c in (0x4FB4FF, 0x7FD0FF, 0xB5EAFF, 0xF6FDFF)])
    for k in range(PAGES):
        p, t = page(k)
        nu, nv = t.shape
        i = np.arange(nu * nv).reshape(nu, nv)
        quads = np.stack([i[:-1, :-1], i[1:, :-1], i[1:, 1:], i[:-1, 1:]], -1).reshape(-1, 4)
        me = bpy.data.meshes.new("page")
        me.from_pydata(p.reshape(-1, 3).tolist(), [], quads.tolist())
        me.polygons.foreach_set("use_smooth", [True] * len(quads))
        col = np.concatenate([ramp(t, shades).reshape(-1, 3), np.ones((nu * nv, 1))], 1)
        me.color_attributes.new("Col", "FLOAT_COLOR", "POINT").data.foreach_set("color", col.ravel())
        me.materials.append(m)
        o = add("page", me)
        thick = o.modifiers.new("s", "SOLIDIFY")
        thick.thickness, thick.offset = .07, 0
        edge = o.modifiers.new("b", "BEVEL")
        edge.width, edge.segments, edge.limit_method, edge.angle_limit = .0315, 4, "ANGLE", math.radians(50)

    for at, size, power, c in (((-9, 10, 15), 9, 1500, 0xFFFFFF), ((10, -8, 12), 10, 800, 0xDDF0FF),
                               ((0, 0, 22), 16, 900, 0xFFFFFF)):
        lamp = bpy.data.lights.new("lamp", "AREA")
        lamp.size, lamp.energy, lamp.color = size, power, lin(c).tolist()
        o = add("lamp", lamp)
        o.location = at
        o.rotation_euler = (-Vector(at)).to_track_quat("-Z", "Y").to_euler()
    sc.world = bpy.data.worlds.new("sky")
    sc.world.use_nodes = True
    sky = sc.world.node_tree.nodes["Background"].inputs
    sky[0].default_value, sky[1].default_value = lin(0xE6F2FF).tolist() + [1], .72
    cam = bpy.data.cameras.new("cam")
    cam.type, cam.ortho_scale = "ORTHO", 20
    sc.camera = add("cam", cam)
    sc.camera.location = (0, 0, 40)
    sc.render.engine = "CYCLES"
    sc.cycles.samples, sc.cycles.use_denoising, sc.cycles.max_bounces = 24, True, 6
    sc.render.resolution_x, sc.render.resolution_y = W, H
    sc.view_settings.view_transform = "Standard"
    sc.render.filepath = os.path.abspath(path)
    bpy.ops.render.render(write_still=True)


def grade(path):
    from PIL import Image
    a = np.asarray(Image.open(path).convert("RGB")).astype(np.float32) / 255
    bright = a @ np.array([.25, .6, .15], np.float32)
    lo, hi = np.percentile(bright, (.3, 99.3))
    for name, (colours, gamma) in GRADES.items():
        t = np.clip((bright - lo) / (hi - lo), 0, 1) ** gamma
        img = ramp(t, np.stack([rgb(c) for c in colours]))
        if name == "light":
            img += .16 * (a - a.mean(2, keepdims=True)) * (1 - t[..., None])  # a breath of the render's own colour
        img += np.random.default_rng(1).uniform(-.5, .5, img.shape) / 255  # no banding
        p = os.path.join(OUT, "velo_glass_%s.webp" % name)
        Image.fromarray((np.clip(img, 0, 1) * 255 + .5).astype(np.uint8)).save(p, quality=88, method=6)
        print(p, os.path.getsize(p))


if __name__ == "__main__":
    if "--" in sys.argv:
        render(sys.argv[-1])
    else:
        grade(sys.argv[1])
