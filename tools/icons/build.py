"""Render icons to SVG/PNG contact sheets and emit Android VectorDrawable XML.

    python3 build.py xml <res/drawable dir>        write every icon in icons.py as ic_*.xml
    python3 build.py sheet <out.png> [names...]    old-vs-new contact sheet (old XMLs read from ./old)

Needs rsvg-convert and Pillow for sheets; XML output has no dependencies.
"""
import os
import subprocess
import sys

sys.path.insert(0, os.path.dirname(__file__))
from icons import ICONS, COMMENTS  # noqa: E402
import vd2svg  # noqa: E402

NIGHT, PANEL, MUTED, MINT, INK, FAINT = "#101713", "#151E19", "#919E95", "#90EFAC", "#E8ECE4", "#5F6C64"
ATTRS = 'stroke-linecap="round" stroke-linejoin="round"'


def svg_layers(layers, tint):
    out = []
    for layer in layers:
        if layer[0] == "s":
            out.append(f'<path d="{layer[1]}" fill="none" stroke="{tint}" stroke-width="{layer[2]}" {ATTRS}/>')
        elif layer[0] == "f":
            out.append(f'<path d="{layer[1]}" fill="{tint}"/>')
        elif layer[0] == "g":
            out.append(f'<g transform="rotate({layer[1]} 12 12)">' + svg_layers(layer[2], tint) + "</g>")
    return "".join(out)


def to_svg(layers, tint, grid=False, bg=None):
    extra = ""
    if bg:
        extra += f'<rect width="24" height="24" fill="{bg}"/>'
    if grid:
        g = "".join(f'<path d="M{i},0V24M0,{i}H24" stroke="#22302a" stroke-width=".04"/>' for i in range(1, 24))
        g += '<rect x="3" y="3" width="18" height="18" fill="none" stroke="#35503f" stroke-width=".06"/>'
        g += '<circle cx="12" cy="12" r="9" fill="none" stroke="#35503f" stroke-width=".06"/>'
        extra += g
    return f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24">{extra}{svg_layers(layers, tint)}</svg>'


def xml_layers(layers, indent="    "):
    out = []
    for layer in layers:
        if layer[0] == "s":
            out.append(f'{indent}<path android:pathData="{layer[1]}" android:strokeColor="#FFFFFFFF" '
                       f'android:strokeWidth="{layer[2]}" android:fillColor="#00000000" '
                       f'android:strokeLineCap="round" android:strokeLineJoin="round"/>')
        elif layer[0] == "f":
            out.append(f'{indent}<path android:pathData="{layer[1]}" android:fillColor="#FFFFFFFF"/>')
        elif layer[0] == "g":
            out.append(f'{indent}<group android:rotation="{layer[1]}" android:pivotX="12" android:pivotY="12">')
            out.extend(xml_layers(layer[2], indent + "    "))
            out.append(f"{indent}</group>")
    return out


def to_xml(layers, comment=None):
    head = ('<vector xmlns:android="http://schemas.android.com/apk/res/android" android:width="24dp" '
            'android:height="24dp" android:viewportWidth="24" android:viewportHeight="24">')
    body = xml_layers(layers)
    if comment:
        body.insert(0, f"    <!-- {comment} -->")
    return "\n".join([head, *body, "</vector>"]) + "\n"


def render(svg, px, path):
    from PIL import Image
    tmp = path + ".svg"
    with open(tmp, "w") as fh:
        fh.write(svg)
    subprocess.run(["rsvg-convert", "-w", str(px), "-h", str(px), tmp, "-o", path], check=True)
    os.remove(tmp)
    return Image.open(path).convert("RGBA")


def sheet(names, out, old_dir="old", scale=2.75):
    from PIL import Image, ImageDraw, ImageFont
    os.makedirs("tmp", exist_ok=True)
    try:
        font = ImageFont.truetype("/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf", 15)
    except OSError:
        font = ImageFont.load_default()
    small = int(20 * scale)
    tiny = int(13 * scale)
    big = 168
    col_w = [190, small + 24, small + 24, small + 24, tiny + 24, big + 24, big + 24]
    row_h = big + 24
    W = sum(col_w)
    H = row_h * len(names) + 40
    img = Image.new("RGBA", (W, H), NIGHT)
    d = ImageDraw.Draw(img)
    heads = ["", "old", "new", "new mint", "13dp", "old 168px", "new 168px"]
    x = 0
    for i, h in enumerate(heads):
        d.text((x + 8, 12), h, fill=FAINT, font=font)
        x += col_w[i]
    for r, name in enumerate(names):
        y = 40 + r * row_h
        d.text((8, y + row_h // 2 - 8), name, fill=MUTED, font=font)
        layers = ICONS[name]
        base = name.split("__")[0]
        oldp = os.path.join(old_dir, base + ".xml")
        cells = []
        if os.path.exists(oldp):
            cells.append(("old", vd2svg.convert(oldp, MUTED), small))
        else:
            cells.append(None)
        cells.append(("new", to_svg(layers, MUTED), small))
        cells.append(("mint", to_svg(layers, MINT), small))
        cells.append(("tiny", to_svg(layers, MINT), tiny))
        if os.path.exists(oldp):
            ov = vd2svg.convert(oldp, INK).replace('viewBox="0 0 24 24">', 'viewBox="0 0 24 24">' +
                                                     to_svg([], INK, grid=True)[len('<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24">'):-6], 1)
            cells.append(("oldbig", ov, big))
        else:
            cells.append(None)
        cells.append(("big", to_svg(layers, INK, grid=True), big))
        x = col_w[0]
        for c, cell in enumerate(cells):
            if cell:
                im = render(cell[1], cell[2], f"tmp/{name}_{c}.png")
                img.alpha_composite(im, (x + 12, y + (row_h - cell[2]) // 2))
            x += col_w[c + 1]
        d.line((0, y + row_h - 1, W, y + row_h - 1), fill="#1D2721")
    img.convert("RGB").save(out)


def write_xml(outdir, names, comments):
    os.makedirs(outdir, exist_ok=True)
    for n in names:
        with open(os.path.join(outdir, n + ".xml"), "w") as fh:
            fh.write(to_xml(ICONS[n], comments.get(n)))


if __name__ == "__main__":
    if sys.argv[1] == "xml":
        write_xml(sys.argv[2], list(ICONS), COMMENTS)
    else:
        sheet(sys.argv[3:] or list(ICONS), sys.argv[2])
