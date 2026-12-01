"""Three-way content merges. Row identity, rather than text, distinguishes repeated items."""
from difflib import SequenceMatcher


class Conflict(Exception):
    pass


def value(base, local, remote):
    if local == remote or remote == base:
        return local
    if local == base:
        return remote
    raise Conflict()


def text(base, local, remote, prefer=None):
    try:
        return value(base, local, remote)
    except Conflict:
        pass
    try:
        return _sequence(base.splitlines(keepends=True), local.splitlines(keepends=True), remote.splitlines(keepends=True))
    except Conflict:
        try:
            if len(base) + len(local) + len(remote) > 12000:
                raise Conflict()
            return _sequence(list(base), list(local), list(remote))
        except Conflict:
            if prefer == "local": return local
            if prefer == "remote": return remote
            raise


def _sequence(original, local, remote):
    edits = []
    for side, changed in enumerate((local, remote)):
        lines = changed
        for operation, start, end, a, b in SequenceMatcher(None, original, lines, autojunk=False).get_opcodes():
            if operation != "equal":
                edit = (start, end, lines[a:b])
                if edit not in edits:
                    edits.append(edit)
    edits.sort(key=lambda item: (item[0], item[1]))
    result, cursor = [], 0
    previous = None
    for start, end, replacement in edits:
        if start < cursor or (previous is not None and start == previous[0] and (end != start or previous[1] != start)):
            raise Conflict()
        result.extend(original[cursor:start])
        result.extend(replacement)
        cursor = end
        previous = (start, end)
    result.extend(original[cursor:])
    return "".join(result)


def content(base, local, remote, prefer=None):
    if ("items" in local) != ("items" in remote):
        raise Conflict()
    merged = {"title": text(base["title"], local["title"], remote["title"], prefer), "body": ""}
    if "items" not in local:
        merged["body"] = text(base["body"], local["body"], remote["body"], prefer)
        return merged
    before = {row["id"]: row for row in base.get("items", [])}
    ours = {row["id"]: row for row in local["items"]}
    theirs = {row["id"]: row for row in remote["items"]}
    if len(ours) != len(local["items"]) or len(theirs) != len(remote["items"]):
        raise Conflict()
    rows = {}
    for identity in ours.keys() | theirs.keys():
        old, left, right = before.get(identity), ours.get(identity), theirs.get(identity)
        if old is None:
            if left is not None and right is not None:
                try: rows[identity] = value(None, left, right)
                except Conflict:
                    if prefer == "local": rows[identity] = left
                    elif prefer == "remote": rows[identity] = right
                    else: raise
            else:
                rows[identity] = left if left is not None else right
        elif left is None:
            if right is not None and right != old:
                rows[identity] = right  # Preserve an edit concurrent with deletion.
        elif right is None:
            if left != old:
                rows[identity] = left
        else:
            section = value(old.get("section", False), left.get("section", False), right.get("section", False))
            rows[identity] = {"id": identity, "text": text(old["text"], left["text"], right["text"], prefer),
                              "checked": False if section else value(old["checked"], left["checked"], right["checked"]),
                              "section": section}
    # App order wins. New unsectioned Keep rows sit above app sections rather
    # than silently becoming part of the final section. Known Keep section IDs
    # let additions stay with their section, even if the app reordered it.
    order = [row["id"] for row in local["items"] if row["id"] in rows]
    seen = set(order)
    section_ids = {identity for identity in order if rows[identity].get("section")}
    additions = {}
    additional_order = []
    section = None
    for row in remote["items"]:
        if row.get("section"):
            section = row["id"] if row["id"] in section_ids else None
        if row["id"] in rows and row["id"] not in seen:
            # Resurrected old rows retain the previous append behavior.
            target = section if row["id"] not in before else "__end__"
            additions.setdefault(target, []).append(row["id"])
            additional_order.append(row["id"])
            seen.add(row["id"])
    if section_ids:
        grouped = list(additions.pop(None, []))
        section = None
        for identity in order:
            if identity in section_ids:
                grouped.extend(additions.pop(section, []))
                section = identity
            grouped.append(identity)
        grouped.extend(additions.pop(section, []))
        grouped.extend(additions.pop("__end__", []))
        order = grouped
    else:
        order.extend(additional_order)
    result = [rows[identity] for identity in order]
    if not any(row.get("section") for row in result):
        result = [row for row in result if not row["checked"]] + [row for row in result if row["checked"]]
    merged["items"] = result
    return merged
