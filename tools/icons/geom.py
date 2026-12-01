"""Small geometry helpers for authoring 24x24 stroke icons."""
import math


def f(v):
    s = f"{v:.2f}".rstrip("0").rstrip(".")
    return "0" if s in ("-0", "") else s


def circle(cx, cy, r):
    return f"M{f(cx - r)},{f(cy)}a{f(r)},{f(r)} 0 1,0 {f(2 * r)},0a{f(r)},{f(r)} 0 1,0 {f(-2 * r)},0Z"


def rrect(x, y, w, h, r):
    return (f"M{f(x + r)},{f(y)}H{f(x + w - r)}A{f(r)},{f(r)} 0 0 1 {f(x + w)},{f(y + r)}"
            f"V{f(y + h - r)}A{f(r)},{f(r)} 0 0 1 {f(x + w - r)},{f(y + h)}"
            f"H{f(x + r)}A{f(r)},{f(r)} 0 0 1 {f(x)},{f(y + h - r)}"
            f"V{f(y + r)}A{f(r)},{f(r)} 0 0 1 {f(x + r)},{f(y)}Z")


def pt(cx, cy, r, deg):
    """Point on a circle; deg is a maths angle (counter-clockwise, y up)."""
    a = math.radians(deg)
    return cx + r * math.cos(a), cy - r * math.sin(a)


def tangent(deg, clockwise):
    """Screen-space unit direction of travel along a circle at deg."""
    a = math.radians(deg)
    if clockwise:   # decreasing maths angle
        return math.sin(a), math.cos(a)
    return -math.sin(a), -math.cos(a)


def chevron(tip, direction, arm=4.2, spread=45):
    """Open arrowhead whose point is at tip, pointing along direction."""
    dx, dy = direction
    n = math.hypot(dx, dy)
    dx, dy = dx / n, dy / n
    pts = []
    for s in (spread, -spread):
        a = math.radians(s)
        rx = dx * math.cos(a) - dy * math.sin(a)
        ry = dx * math.sin(a) + dy * math.cos(a)
        pts.append((tip[0] - rx * arm, tip[1] - ry * arm))
    (ax, ay), (bx, by) = pts
    return f"M{f(ax)},{f(ay)}L{f(tip[0])},{f(tip[1])}L{f(bx)},{f(by)}"


def arc_arrow(cx, cy, r, start, sweep, clockwise, arm=4.2, spread=45, head_nudge=0.0):
    """Circular arc from maths angle start, sweeping `sweep` degrees, arrowhead at the end."""
    end = start - sweep if clockwise else start + sweep
    sx, sy = pt(cx, cy, r, start)
    ex, ey = pt(cx, cy, r, end)
    large = 1 if sweep > 180 else 0
    flag = 1 if clockwise else 0
    d = f"M{f(sx)},{f(sy)}A{f(r)},{f(r)} 0 {large} {flag} {f(ex)},{f(ey)}"
    # Aim the head slightly back along the curve so it reads as following the arc.
    t = tangent(end - (head_nudge if not clockwise else -head_nudge), clockwise)
    return d + chevron((ex, ey), t, arm, spread)


def rot180(path_points):
    return [(24 - x, 24 - y) for x, y in path_points]


def cubic_path(start, segs):
    d = f"M{f(start[0])},{f(start[1])}"
    for c1, c2, p in segs:
        d += f"C{f(c1[0])},{f(c1[1])} {f(c2[0])},{f(c2[1])} {f(p[0])},{f(p[1])}"
    return d
