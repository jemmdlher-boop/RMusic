# -*- coding: utf-8 -*-
"""
Genera las imágenes del canal (póster, splash, logo, fondo, iconos, marcos de foco) a partir del
icono de RMusic Android (ic_launcher_foreground.xml): la "R" blanca dentro de un anillo de
progreso cian -> coral -> magenta con su punto de reproducción, sobre negro con brillo violeta.

Uso:  python tools/generar_imagenes.py      (necesita Pillow)
"""
import math, os, sys
from PIL import Image, ImageDraw, ImageFilter, ImageFont

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(ROOT, "images")
os.makedirs(OUT, exist_ok=True)

CYAN = (0x19, 0xD9, 0xFF)
CORAL = (0xFF, 0x5A, 0x3C)
MAGENTA = (0xFF, 0x2B, 0xD6)
VIOLET = (0x22, 0x12, 0x3A)
DEEP = (0x0B, 0x08, 0x14)
BLACK = (0x04, 0x04, 0x07)
SS = 4  # supermuestreo para bordes suaves

R_PATH = [  # contorno exterior de la "R" (espacio de 108 unidades)
    ("M", 43, 38), ("L", 43, 70), ("L", 49.5, 70), ("L", 49.5, 57), ("L", 54, 57), ("L", 60.5, 70), ("L", 68, 70),
    ("L", 60.6, 55.6), ("C", 64.8, 54, 67, 50.6, 67, 46.8), ("C", 67, 41.4, 62.8, 38, 56.6, 38), ("Z",)]
R_HOLE = [("M", 49.5, 43.6), ("L", 56.2, 43.6), ("C", 59, 43.6, 60.5, 44.9, 60.5, 47.4),
          ("C", 60.5, 49.9, 59, 51.4, 56.2, 51.4), ("L", 49.5, 51.4), ("Z",)]


def lerp(a, b, t):
    return tuple(int(round(a[i] + (b[i] - a[i]) * t)) for i in range(len(a)))


def grad3(t):
    t = max(0.0, min(1.0, t))
    return lerp(CYAN, CORAL, t * 2) if t < 0.5 else lerp(CORAL, MAGENTA, (t - 0.5) * 2)


def path_points(cmds, scale, ox, oy):
    pts, cur = [], (0, 0)
    for c in cmds:
        if c[0] in ("M", "L"):
            cur = (c[1], c[2]); pts.append(cur)
        elif c[0] == "C":
            x0, y0 = cur
            for i in range(1, 25):
                t = i / 24.0
                x = (1-t)**3*x0 + 3*(1-t)**2*t*c[1] + 3*(1-t)*t*t*c[3] + t**3*c[5]
                y = (1-t)**3*y0 + 3*(1-t)**2*t*c[2] + 3*(1-t)*t*t*c[4] + t**3*c[6]
                pts.append((x, y))
            cur = (c[5], c[6])
    return [(ox + x * scale, oy + y * scale) for x, y in pts]


def radial_bg(w, h, cx=0.5, cy=0.46, radius=0.62, strength=1.0):
    img = Image.new("RGB", (w, h))
    px = img.load()
    rad = max(w, h) * radius
    for y in range(h):
        for x in range(w):
            d = math.hypot(x - w * cx, y - h * cy) / rad
            if d < 0.55:
                c = lerp(VIOLET, DEEP, d / 0.55)
            else:
                c = lerp(DEEP, BLACK, min(1.0, (d - 0.55) / 0.45))
            if strength < 1:
                c = lerp(BLACK, c, strength)
            px[x, y] = c
    return img


def logo(size, ring=True, glow=True, letter=True, track=True, dot=True):
    """Icono: anillo con degradado, R blanca y punto. Unidades 18..90 llenan la imagen."""
    S = size * SS
    u = S / 72.0
    def p(x, y): return ((x - 18) * u, (y - 18) * u)
    layer = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    cx, cy = p(54, 54); r = 27 * u
    if glow:
        halo = Image.new("RGBA", (S, S), (0, 0, 0, 0))
        hd = ImageDraw.Draw(halo)
        for i in range(40, 0, -1):
            rr = r * (0.6 + i / 40.0 * 0.62)
            a = int(46 * (1 - i / 40.0) ** 1.5)
            col = lerp(MAGENTA, CYAN, i / 40.0)
            hd.ellipse([cx - rr, cy - rr, cx + rr, cy + rr], fill=col + (a,))
        layer = Image.alpha_composite(layer, halo.filter(ImageFilter.GaussianBlur(S / 28)))
    d = ImageDraw.Draw(layer)
    w = 5.5 * u
    # pista
    if track:
        d.ellipse([cx - r, cy - r, cx + r, cy + r], outline=(255, 255, 255, 31), width=int(w))
    if ring:
        # progreso: 300 grados desde las 12 en sentido horario, color según la diagonal (80,24)->(28,84)
        gx0, gy0 = p(80, 24); gx1, gy1 = p(28, 84)
        L2 = (gx1 - gx0) ** 2 + (gy1 - gy0) ** 2
        steps = 600
        for i in range(steps + 1):
            ang = -90 + 300 * i / steps
            x = cx + r * math.cos(math.radians(ang)); y = cy + r * math.sin(math.radians(ang))
            t = ((x - gx0) * (gx1 - gx0) + (y - gy0) * (gy1 - gy0)) / L2
            col = grad3(t)
            d.ellipse([x - w / 2, y - w / 2, x + w / 2, y + w / 2], fill=col + (255,))
    # R (desplazada -1.5 unidades) con su hueco
    ox, oy = (-18 - 1.5) * u, -18 * u
    mask = Image.new("L", (S, S), 0)
    md = ImageDraw.Draw(mask)
    md.polygon(path_points(R_PATH, u, ox, oy), fill=255)
    md.polygon(path_points(R_HOLE, u, ox, oy), fill=0)
    white = Image.new("RGBA", (S, S), (255, 255, 255, 255))
    if letter:
        layer.paste(white, (0, 0), mask)
    # punto de reproducción al final del anillo (30.62, 40.5)
    dx, dy = p(30.62, 40.5)
    if dot:
        d.ellipse([dx - 7 * u, dy - 7 * u, dx + 7 * u, dy + 7 * u], fill=MAGENTA + (77,))
        d.ellipse([dx - 4.4 * u, dy - 4.4 * u, dx + 4.4 * u, dy + 4.4 * u], fill=(255, 255, 255, 255))
    return layer.resize((size, size), Image.LANCZOS)


def font(size, bold=True):
    for name in (["segoeuib.ttf", "arialbd.ttf"] if bold else ["segoeui.ttf", "arial.ttf"]):
        path = os.path.join(os.environ.get("WINDIR", "C:\\Windows"), "Fonts", name)
        if os.path.exists(path):
            return ImageFont.truetype(path, size)
    return ImageFont.load_default()


def text_center(img, text, y, size, fill, bold=True):
    d = ImageDraw.Draw(img)
    f = font(size, bold)
    w = d.textlength(text, font=f)
    d.text(((img.width - w) / 2, y), text, font=f, fill=fill)


def poster(w, h, name):
    img = radial_bg(w, h, cy=0.5, radius=0.75).convert("RGBA")
    s = int(h * 0.62)
    lg = logo(s)
    img.alpha_composite(lg, ((w - s) // 2, int(h * 0.06)))
    text_center(img, "RMusic", int(h * 0.70), int(h * 0.17), (255, 255, 255, 255))
    img.convert("RGB").save(os.path.join(OUT, name))


def splash(w, h, name):
    img = radial_bg(w, h).convert("RGBA")
    s = int(h * 0.34)
    lg = logo(s)
    img.alpha_composite(lg, ((w - s) // 2, int(h * 0.27)))
    text_center(img, "RMusic", int(h * 0.64), int(h * 0.075), (255, 255, 255, 255))
    text_center(img, "Tu música, en grande", int(h * 0.735), int(h * 0.03), (200, 194, 214, 255), bold=False)
    img.convert("RGB").save(os.path.join(OUT, name), quality=92)


def nine_patch(name, w, h, radius, fill, border=None, bw=0):
    S = SS
    img = Image.new("RGBA", (w * S, h * S), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    d.rounded_rectangle([0, 0, w * S - 1, h * S - 1], radius=radius * S, fill=fill,
                        outline=border, width=bw * S if border else 0)
    img = img.resize((w, h), Image.LANCZOS)
    out = Image.new("RGBA", (w + 2, h + 2), (0, 0, 0, 0))
    out.paste(img, (1, 1))
    px = out.load()
    for x in range(radius + 2, w - radius):  # zona estirable arriba
        px[x, 0] = (0, 0, 0, 255)
    for y in range(radius + 2, h - radius):  # zona estirable a la izquierda
        px[0, y] = (0, 0, 0, 255)
    out.save(os.path.join(OUT, name))


def icon(name, draw_fn, size=64):
    S = size * SS
    img = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    draw_fn(d, S)
    img.resize((size, size), Image.LANCZOS).save(os.path.join(OUT, "ic_" + name + ".png"))


W = (255, 255, 255, 255)


def tri(d, S, x0, x1, inset=0.2):
    d.polygon([(S * x0, S * inset), (S * x1, S * 0.5), (S * x0, S * (1 - inset))], fill=W)


def ic_play(d, S): d.polygon([(S*.30, S*.18), (S*.82, S*.5), (S*.30, S*.82)], fill=W)
def ic_pause(d, S):
    d.rounded_rectangle([S*.24, S*.18, S*.42, S*.82], radius=S*.04, fill=W)
    d.rounded_rectangle([S*.58, S*.18, S*.76, S*.82], radius=S*.04, fill=W)
def ic_next(d, S):
    d.polygon([(S*.2, S*.2), (S*.66, S*.5), (S*.2, S*.8)], fill=W)
    d.rounded_rectangle([S*.68, S*.2, S*.8, S*.8], radius=S*.03, fill=W)
def ic_prev(d, S):
    d.polygon([(S*.8, S*.2), (S*.34, S*.5), (S*.8, S*.8)], fill=W)
    d.rounded_rectangle([S*.2, S*.2, S*.32, S*.8], radius=S*.03, fill=W)
def ic_ffwd(d, S):
    d.polygon([(S*.12, S*.24), (S*.5, S*.5), (S*.12, S*.76)], fill=W)
    d.polygon([(S*.5, S*.24), (S*.88, S*.5), (S*.5, S*.76)], fill=W)
def ic_rew(d, S):
    d.polygon([(S*.88, S*.24), (S*.5, S*.5), (S*.88, S*.76)], fill=W)
    d.polygon([(S*.5, S*.24), (S*.12, S*.5), (S*.5, S*.76)], fill=W)
def heart_poly(S):
    pts = []
    for i in range(200):
        t = math.pi * 2 * i / 200
        x = 16 * math.sin(t) ** 3
        y = 13 * math.cos(t) - 5 * math.cos(2*t) - 2 * math.cos(3*t) - math.cos(4*t)
        pts.append((S*.5 + x * S * .028, S*.47 - y * S * .028))
    return pts
def ic_heart(d, S): d.line(heart_poly(S) + [heart_poly(S)[0]], fill=W, width=int(S*.07), joint="curve")
def ic_heart_fill(d, S): d.polygon(heart_poly(S), fill=W)
def ic_shuffle(d, S):
    w = int(S*.075)
    d.line([(S*.14, S*.3), (S*.36, S*.3), (S*.62, S*.7), (S*.8, S*.7)], fill=W, width=w, joint="curve")
    d.line([(S*.14, S*.7), (S*.36, S*.7), (S*.62, S*.3), (S*.8, S*.3)], fill=W, width=w, joint="curve")
    d.polygon([(S*.76, S*.18), (S*.92, S*.3), (S*.76, S*.42)], fill=W)
    d.polygon([(S*.76, S*.58), (S*.92, S*.7), (S*.76, S*.82)], fill=W)
def ic_repeat(d, S, one=False):
    w = int(S*.075)
    d.line([(S*.2, S*.56), (S*.2, S*.32), (S*.74, S*.32)], fill=W, width=w, joint="curve")
    d.polygon([(S*.7, S*.2), (S*.86, S*.32), (S*.7, S*.44)], fill=W)
    d.line([(S*.8, S*.44), (S*.8, S*.68), (S*.26, S*.68)], fill=W, width=w, joint="curve")
    d.polygon([(S*.3, S*.56), (S*.14, S*.68), (S*.3, S*.8)], fill=W)
    if one:
        f = font(int(S*.3)); d.text((S*.42, S*.33), "1", font=f, fill=W)
def ic_repeat_one(d, S): ic_repeat(d, S, True)
def ic_lyrics(d, S):
    w = int(S*.07)
    for i, (a, b) in enumerate([(.16, .84), (.16, .7), (.16, .84), (.16, .56)]):
        y = S * (.24 + i * .17)
        d.line([(S*a, y), (S*b, y)], fill=W, width=w)
def ic_queue(d, S):
    w = int(S*.07)
    for i in range(3):
        y = S * (.26 + i * .2)
        d.line([(S*.14, y), (S*.62, y)], fill=W, width=w)
    d.polygon([(S*.7, S*.56), (S*.9, S*.7), (S*.7, S*.84)], fill=W)
def ic_video(d, S):
    d.rounded_rectangle([S*.1, S*.24, S*.66, S*.76], radius=S*.08, fill=W)
    d.polygon([(S*.7, S*.44), (S*.92, S*.28), (S*.92, S*.72), (S*.7, S*.56)], fill=W)
def ic_home(d, S):
    d.polygon([(S*.5, S*.14), (S*.88, S*.48), (S*.78, S*.48), (S*.78, S*.86), (S*.22, S*.86), (S*.22, S*.48), (S*.12, S*.48)], fill=W)
    d.rectangle([S*.42, S*.6, S*.58, S*.86], fill=(0, 0, 0, 0))
def ic_search(d, S):
    d.ellipse([S*.14, S*.14, S*.62, S*.62], outline=W, width=int(S*.08))
    d.line([(S*.56, S*.56), (S*.86, S*.86)], fill=W, width=int(S*.1))
def ic_note(d, S):
    d.ellipse([S*.16, S*.6, S*.44, S*.84], fill=W)
    d.rectangle([S*.38, S*.16, S*.45, S*.72], fill=W)
    d.polygon([(S*.38, S*.16), (S*.82, S*.1), (S*.82, S*.26), (S*.45, S*.32)], fill=W)
    d.ellipse([S*.56, S*.52, S*.84, S*.76], fill=W)
    d.rectangle([S*.76, S*.12, S*.83, S*.64], fill=W)
def ic_gear(d, S):
    c = S * .5
    for i in range(8):
        a = math.pi * 2 * i / 8
        x, y = c + math.cos(a) * S*.34, c + math.sin(a) * S*.34
        d.ellipse([x - S*.09, y - S*.09, x + S*.09, y + S*.09], fill=W)
    d.ellipse([c - S*.32, c - S*.32, c + S*.32, c + S*.32], fill=W)
    d.ellipse([c - S*.13, c - S*.13, c + S*.13, c + S*.13], fill=(0, 0, 0, 0))
def ic_plus(d, S):
    w = int(S*.09)
    d.line([(S*.5, S*.16), (S*.5, S*.84)], fill=W, width=w)
    d.line([(S*.16, S*.5), (S*.84, S*.5)], fill=W, width=w)
def ic_shuffle_play(d, S): ic_shuffle(d, S)
def ic_library(d, S):
    # Tres discos/estuches apilados: la biblioteca.
    d.rounded_rectangle([S*.14, S*.16, S*.30, S*.84], radius=S*.04, fill=W)
    d.rounded_rectangle([S*.38, S*.16, S*.54, S*.84], radius=S*.04, fill=W)
    d.polygon([(S*.62, S*.22), (S*.76, S*.17), (S*.90, S*.80), (S*.76, S*.85)], fill=W)
def ic_trash(d, S):
    w = int(S*.07)
    d.line([(S*.18, S*.26), (S*.82, S*.26)], fill=W, width=w)
    d.rectangle([S*.40, S*.14, S*.60, S*.22], fill=W)
    d.polygon([(S*.26, S*.32), (S*.74, S*.32), (S*.68, S*.88), (S*.32, S*.88)], fill=W)


def main():
    poster(540, 405, "icon_fhd.png")
    poster(290, 218, "icon_hd.png")
    poster(246, 140, "icon_sd.png")
    splash(1920, 1080, "splash_fhd.jpg")
    splash(1280, 720, "splash_hd.jpg")
    splash(720, 480, "splash_sd.jpg")
    radial_bg(1920, 1080, cy=0.3, radius=0.7, strength=0.75).save(os.path.join(OUT, "bg.jpg"), quality=90)
    logo(420).save(os.path.join(OUT, "logo.png"))
    logo(420, letter=False).save(os.path.join(OUT, "logo_ring.png"))
    logo(420, ring=False, glow=False, track=False, dot=False).save(os.path.join(OUT, "logo_letter.png"))
    logo(96, glow=False).save(os.path.join(OUT, "logo_small.png"))
    # marcos de foco y paneles (9-patch)
    nine_patch("focus_card.9.png", 64, 64, 18, (0, 0, 0, 0), CYAN + (255,), 5)
    nine_patch("focus_row.9.png", 64, 64, 16, (255, 255, 255, 34), CYAN + (255,), 3)
    nine_patch("pill.9.png", 64, 64, 30, (255, 255, 255, 255))
    nine_patch("panel.9.png", 64, 64, 22, (255, 255, 255, 255))
    nine_patch("transparent.9.png", 16, 16, 2, (0, 0, 0, 0))
    # círculo para el foco de los controles
    S = 160 * SS
    c = Image.new("RGBA", (S, S), (0, 0, 0, 0)); ImageDraw.Draw(c).ellipse([0, 0, S - 1, S - 1], fill=W)
    c.resize((160, 160), Image.LANCZOS).save(os.path.join(OUT, "circle.png"))
    # degradado de la barra de progreso
    g = Image.new("RGBA", (512, 12))
    for x in range(512):
        for y in range(12):
            g.putpixel((x, y), grad3(x / 511) + (255,))
    g.save(os.path.join(OUT, "bar_gradient.png"))
    # rueda de carga
    S = 128 * SS
    sp = Image.new("RGBA", (S, S), (0, 0, 0, 0)); sd = ImageDraw.Draw(sp)
    for i in range(300):
        a = -90 + 280 * i / 300
        x = S/2 + S*.4 * math.cos(math.radians(a)); y = S/2 + S*.4 * math.sin(math.radians(a))
        col = grad3(i / 300); r = S * .055
        sd.ellipse([x - r, y - r, x + r, y + r], fill=col + (int(60 + 195 * i / 300),))
    sp.resize((128, 128), Image.LANCZOS).save(os.path.join(OUT, "spinner.png"))
    # portada de reserva
    ph = radial_bg(300, 300, cy=0.4, radius=0.9).convert("RGBA")
    n = Image.new("RGBA", (120 * SS, 120 * SS), (0, 0, 0, 0)); ic_note(ImageDraw.Draw(n), 120 * SS)
    n = n.resize((120, 120), Image.LANCZOS)
    ph.alpha_composite(Image.eval(n, lambda v: v), (90, 90))
    ph.convert("RGB").save(os.path.join(OUT, "cover_placeholder.jpg"), quality=90)
    for name, fn in [("play", ic_play), ("pause", ic_pause), ("next", ic_next), ("prev", ic_prev), ("ffwd", ic_ffwd),
                     ("rew", ic_rew), ("heart", ic_heart), ("heart_fill", ic_heart_fill), ("shuffle", ic_shuffle),
                     ("repeat", ic_repeat), ("repeat_one", ic_repeat_one), ("lyrics", ic_lyrics), ("queue", ic_queue),
                     ("video", ic_video), ("home", ic_home), ("search", ic_search), ("note", ic_note), ("gear", ic_gear),
                     ("plus", ic_plus), ("library", ic_library), ("trash", ic_trash)]:
        icon(name, fn)
    # Degradados del escaparate de Inicio: oscurecen la izquierda y el borde inferior del fondo.
    FW, FH = 1600, 760
    fade = Image.new("RGBA", (FW, FH))
    px = fade.load()
    for x in range(FW):
        ax = max(0.0, 1.0 - x / (FW * 0.78)) ** 1.4
        for y in range(FH):
            ay = max(0.0, (y - FH * 0.45) / (FH * 0.55)) ** 1.6
            a = min(1.0, 0.35 + 0.6 * ax + ay)
            px[x, y] = (7, 6, 12, int(255 * a))
    fade.save(os.path.join(OUT, "hero_fade.png"))
    # Sombra suave bajo la portada destacada.
    S = 460
    sh = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    ImageDraw.Draw(sh).rectangle([40, 40, S - 40, S - 40], fill=(0, 0, 0, 200))
    sh.filter(ImageFilter.GaussianBlur(22)).save(os.path.join(OUT, "shadow.png"))
    # Halo suave para la animación de entrada (se tiñe con blendColor).
    G = 512
    halo = Image.new("RGBA", (G, G), (255, 255, 255, 0))
    hp = halo.load()
    for y in range(G):
        for x in range(G):
            d = math.hypot(x - G / 2, y - G / 2) / (G / 2)
            if d < 1:
                hp[x, y] = (255, 255, 255, int(255 * (1 - d) ** 2.2))
    halo.save(os.path.join(OUT, "glow.png"))
    print("Imágenes generadas en", OUT)


if __name__ == "__main__":
    main()
