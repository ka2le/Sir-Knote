"""Sir Knote icon set.

Rules: 24-unit grid, content inside 3..21, 1.6 strokes with round caps and joins, 2-unit
corner radii, open 45-degree arrowheads. Filled "studs" (the shirt studs from the launcher
icon) stand in for dots, knobs and keys, and stationery details (ribbon, section mark,
paperclip, luggage tag, monocle, pocket watch, service bell) carry the butler-and-notebook theme.
"""
from geom import *

W = 1.6
STUD = 1.2


def S(d, w=W):
    return ("s", d, w)


def F(d):
    return ("f", d)


def G(rotation, layers):
    return ("g", rotation, layers)


def section_mark():
    top = [(15.1, 6.5), (14.7, 5.1), (13.5, 4.3), (12, 4.3), (10.3, 4.3), (9.1, 5.3), (9.1, 6.7),
           (9.1, 8.4), (10.9, 9.0), (12.5, 9.6), (14.3, 10.2), (15.5, 11.0), (15.5, 12.5),
           (15.5, 13.5), (14.8, 14.2), (13.8, 14.6)]
    def build(p):
        segs = [(p[i], p[i + 1], p[i + 2]) for i in range(1, len(p) - 1, 3)]
        return cubic_path(p[0], segs)
    return build(top) + build(rot180(top))


def sparkle(cx, cy, r, k):
    """Four-point star with concave sides; k pulls the waist in (smaller = thinner)."""
    return (f"M{f(cx)},{f(cy - r)}Q{f(cx + k)},{f(cy - k)} {f(cx + r)},{f(cy)}"
            f"Q{f(cx + k)},{f(cy + k)} {f(cx)},{f(cy + r)}Q{f(cx - k)},{f(cy + k)} {f(cx - r)},{f(cy)}"
            f"Q{f(cx - k)},{f(cy - k)} {f(cx)},{f(cy - r)}Z")


ICONS = {}

# --- Navigation and arrows -------------------------------------------------------------------
ICONS["ic_back"] = [S("M19.4,12H4.8M10.6,6.2L4.8,12L10.6,17.8")]
ICONS["ic_send"] = [S("M12,19.5V4.8M6.4,10.4L12,4.8L17.6,10.4")]
# Undo: an anticlockwise swoop over the top (the ↶ of a ledger correction), not a bent return arrow.
ICONS["ic_undoall"] = [S(arc_arrow(12.6, 14.3, 7.3, -30, 218, clockwise=False, arm=4.4, head_nudge=14))]
ICONS["ic_retry"] = [S(arc_arrow(12, 12, 7.4, -28, 296, clockwise=True, arm=4.2, head_nudge=12))]
ICONS["ic_keep_sync"] = [S(arc_arrow(12, 12, 7.2, 168, 142, clockwise=True, arm=3.8, head_nudge=12) +
                           arc_arrow(12, 12, 7.2, -12, 142, clockwise=True, arm=3.8, head_nudge=12))]
ICONS["ic_sort"] = [S("M4,6.5H13.5M4,12H10.5M4,17.5H7.5M17.5,4.8V19" + chevron((17.5, 19.2), (0, 1), 4.0))]

# --- Actions ---------------------------------------------------------------------------------
ICONS["ic_check"] = [S("M4.6,12.9L9.3,17.4L19.6,6.9")]
ICONS["ic_close"] = [S("M6.6,6.6L17.4,17.4M17.4,6.6L6.6,17.4")]
ICONS["ic_plus"] = [S("M12,5V19M5,12H19")]
ICONS["ic_stop"] = [F(rrect(6.4, 6.4, 11.2, 11.2, 2.2))]
ICONS["ic_more"] = [F(circle(5.4, 12, 1.5) + circle(12, 12, 1.5) + circle(18.6, 12, 1.5))]
ICONS["ic_grip"] = [F(circle(8.8, 6, 1.35) + circle(15.2, 6, 1.35) + circle(8.8, 12, 1.35) +
                      circle(15.2, 12, 1.35) + circle(8.8, 18, 1.35) + circle(15.2, 18, 1.35))]
ICONS["ic_copy"] = [S(rrect(8.5, 8.5, 12, 12, 2.2) +
                      "M15.5,8.5V5.7A2.2,2.2 0 0 0 13.3,3.5H5.7A2.2,2.2 0 0 0 3.5,5.7V13.3A2.2,2.2 0 0 0 5.7,15.5H8.5")]
ICONS["ic_trash"] = [S("M3.8,6.6H20.2M9.4,6.4V5A1.4,1.4 0 0 1 10.8,3.6H13.2A1.4,1.4 0 0 1 14.6,5V6.4"
                       "M5.9,6.8L6.9,19A2,2 0 0 0 8.9,20.8H15.1A2,2 0 0 0 17.1,19L18.1,6.8M10.2,10.6V16.6M13.8,10.6V16.6")]
ICONS["ic_settings"] = [S("M3.5,6.5H7.1M11.9,6.5H20.5M3.5,12H12.6M17.4,12H20.5M3.5,17.5H5.6M10.4,17.5H20.5" +
                          circle(9.5, 6.5, 2.4) + circle(15, 12, 2.4) + circle(8, 17.5, 2.4))]

# Ask AI: ring for the butler. A service bell, with a sparkle for the "ding".
ICONS["ic_task"] = [S("M4.4,18.6A7.6,7.6 0 0 1 19.6,18.6M3,18.6H21"), F(circle(12, 9.6, 1.25)),
                    S(sparkle(19, 4.9, 3.1, .5), 1.35)]

# --- Objects ---------------------------------------------------------------------------------
ICONS["ic_bubble"] = [S("M6.5,4.5H17.5A3,3 0 0 1 20.5,7.5V13.8A3,3 0 0 1 17.5,16.8H11.6L7.2,20.2V16.8H6.5"
                        "A3,3 0 0 1 3.5,13.8V7.5A3,3 0 0 1 6.5,4.5Z"),
                      F(circle(8.3, 10.65, STUD) + circle(12, 10.65, STUD) + circle(15.7, 10.65, STUD))]
# Notebook: soft cover, stitched spine, a ribbon marker.
ICONS["ic_note"] = [S(rrect(5, 3, 14, 18, 2.2) + "M8.6,3.4V20.6M13.4,3.4V10.2L15.2,8.6L17,10.2V3.4")]
# Checklist rows with the app's square ledger ticks.
ICONS["ic_list"] = [S("M3.6,6.4L5.2,8L8.2,4.6M3.6,12.2L5.2,13.8L8.2,10.4"), S(rrect(3.8, 15.6, 4.4, 4.4, 1.2), 1.45),
                    S("M11.4,6.4H20.4M11.4,12.2H20.4M11.4,17.8H17.6")]
ICONS["ic_calculator"] = [S(rrect(5, 2.8, 14, 18.4, 2.2) + rrect(8, 5.8, 8, 3.6, 1)),
                          F(circle(8.7, 13, 1.05) + circle(12, 13, 1.05) + circle(15.3, 13, 1.05) +
                            circle(8.7, 17, 1.05) + circle(12, 17, 1.05) + circle(15.3, 17, 1.05))]
ICONS["ic_flask"] = [S("M9,3.2H15M10.3,3.4V9L5,18.1A1.9,1.9 0 0 0 6.6,21H17.4A1.9,1.9 0 0 0 19,18.1L13.7,9V3.4M7.2,14.8H16.8"),
                     F(circle(10.8, 17.7, .95) + circle(13.9, 16.9, .7))]
ICONS["ic_folder"] = [S("M3.5,17.8V6A2,2 0 0 1 5.5,4H9.1L11.1,6.2H18.5A2,2 0 0 1 20.5,8.2V17.8A2,2 0 0 1 18.5,19.8H5.5"
                        "A2,2 0 0 1 3.5,17.8ZM3.5,9.4H20.5")]
# History: a pocket watch.
ICONS["ic_history"] = [S(circle(11, 14, 6.6) + "M11,7.4V6.2M11,14V10.6M11,14L13.6,15.5" + circle(11, 4.9, 1.3)),
                      S("M12.3,4.9C15.6,4.9 19.6,6.6 20.6,11.2", 1.3), F(circle(20.6, 12.4, 1.1))]
ICONS["ic_image"] = [S(rrect(3.5, 4.5, 17, 15, 2.4) + "M3.9,17.4L9,12.2L13.4,16.6L15.9,14.1L20.1,18.3"),
                     F(circle(15.6, 9, 1.55))]
# Search: a lens with a glint and a stud-tipped handle.
ICONS["ic_search"] = [S(circle(10.5, 10.5, 6.3) + "M15.2,15.2L19.6,19.6"), S("M7.4,9.7A3.4,3.4 0 0 1 9.7,7.4", 1.3),
                      F(circle(20.2, 20.2, 1.25))]

# Tag: a luggage tag on a string.
ICONS["ic_tag"] = [S("M4.6,11.2V6A1.4,1.4 0 0 1 6,4.6H11.2L20.2,13.6A1.5,1.5 0 0 1 20.2,15.7L15.7,20.2A1.5,1.5 0 0 1 13.6,20.2L4.6,11.2Z"
                     + circle(8.8, 8.8, 1.5)),
                   S("M7.7,7.7C5.4,5.4 3.4,6.2 2.6,4.6C2,3.4 3.2,2.2 4.4,2.8", 1.3)]
# Pin: a tilted push pin.
ICONS["ic_pin"] = [G(45, [S("M8.6,3.4H15.4M9.6,3.6V8.8L6.6,13.4H17.4L14.4,8.8V3.6M12,13.6V20.8")])]
# Use as AI context: clipped to Sir Knote's papers.
ICONS["ic_context"] = [S("M10.4,8.2V15.6A1.6,1.6 0 0 0 13.6,15.6V6.2A3.1,3.1 0 0 0 7.4,6.2V16.4A4.6,4.6 0 0 0 16.6,16.4V9.6")]
# Add section: the section mark.
ICONS["ic_divider"] = [S(section_mark())]
# Unused today, kept in the same hand: a fountain-pen nib and an empty ledger box.
ICONS["ic_edit"] = [G(45, [S("M12,21.2L7.6,14.2L8.6,9.4H15.4L16.4,14.2L12,21.2ZM12,21V16.6M8.8,9.4V6.6H15.2V9.4"),
                           F(circle(12, 15.2, 1))])]
ICONS["ic_uncheck"] = [S(rrect(5, 5, 14, 14, 2.6))]

COMMENTS = {
    "ic_undoall": "Undo: an anticlockwise swoop over the top, like a ledger correction.",
    "ic_task": "Ask AI: the butler's serving cloche, with a sparkle for the AI.",
    "ic_history": "Chat history: a pocket watch on its chain.",
    "ic_note": "Note: a soft-cover notebook with a stitched spine and ribbon marker.",
    "ic_list": "Checklist: two ticked rows and one open ledger box.",
    "ic_bubble": "Chat: speech bubble with three shirt studs, as in the chat launcher icon.",
    "ic_divider": "Add section: the section mark.",
    "ic_context": "Use as AI context: clipped to Sir Knote's papers.",
    "ic_tag": "Tag: a luggage tag on its string.",
    "ic_search": "Search: a lens with a glint and a stud-tipped handle.",
    "ic_calculator": "Calculator: display window and stud keys.",
    "ic_pin": "Pin: a tilted push pin.",
    "ic_edit": "Edit: a fountain-pen nib.",
}
