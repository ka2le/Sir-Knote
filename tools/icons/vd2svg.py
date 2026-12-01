"""Convert an Android VectorDrawable XML into an SVG string, recolouring white to a tint."""
import sys
import xml.etree.ElementTree as ET

A = "{http://schemas.android.com/apk/res/android}"


def color(value, tint):
    if value is None:
        return "none"
    v = value.strip()
    if v.startswith("@android:color/transparent"):
        return "none"
    if v.startswith("#"):
        h = v[1:]
        if len(h) == 8:
            alpha, rgb = h[:2], h[2:]
        else:
            alpha, rgb = "FF", h[-6:]
        if alpha.upper() == "00":
            return "none"
        if rgb.upper() == "FFFFFF" and tint:
            return tint
        return "#" + rgb
    return "none"


def convert(path, tint=None):
    root = ET.parse(path).getroot()
    vw, vh = root.get(A + "viewportWidth"), root.get(A + "viewportHeight")
    out = [f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {vw} {vh}">']

    def walk(node, depth):
        for child in node:
            tag = child.tag
            if tag == "group":
                tx, ty = child.get(A + "translateX", "0"), child.get(A + "translateY", "0")
                rot = child.get(A + "rotation", "0")
                px, py = child.get(A + "pivotX", "0"), child.get(A + "pivotY", "0")
                out.append(f'<g transform="translate({tx},{ty}) rotate({rot} {px} {py})">')
                walk(child, depth + 1)
                out.append("</g>")
            elif tag == "path":
                d = child.get(A + "pathData")
                fill = color(child.get(A + "fillColor"), tint)
                stroke = color(child.get(A + "strokeColor"), tint)
                sw = child.get(A + "strokeWidth", "0")
                cap = child.get(A + "strokeLineCap", "butt")
                join = child.get(A + "strokeLineJoin", "miter")
                out.append(f'<path d="{d}" fill="{fill}" stroke="{stroke}" stroke-width="{sw}" '
                           f'stroke-linecap="{cap}" stroke-linejoin="{join}"/>')
            elif tag == "clip-path":
                pass
    walk(root, 0)
    out.append("</svg>")
    return "\n".join(out)


if __name__ == "__main__":
    print(convert(sys.argv[1], sys.argv[2] if len(sys.argv) > 2 else None))
