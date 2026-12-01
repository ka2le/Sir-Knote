"""Explicit instrumentation-only smoke test. Creates and deletes only its own generated list."""
import json
import time
import copy
import gkeepapi
import keep_bridge as bridge


class _ReportedFailure(Exception):
    pass


def run(email, token, device, saved_state="null"):
    identity = gkeepapi.node.Node._generateId(time.time())
    section = gkeepapi.node.Node._generateId(time.time())
    first = gkeepapi.node.Node._generateId(time.time())
    second = gkeepapi.node.Node._generateId(time.time())
    title = "Sir Knote temporary sync verification"
    content = {"title": title, "body": "", "items": [
        {"id": section, "text": "Section", "checked": False, "section": True},
        {"id": first, "text": "First", "checked": False, "section": False},
        {"id": second, "text": "Second", "checked": False, "section": False},
    ]}
    state = json.loads(saved_state)
    if state:
        state = {**state, "scope": identity, "nodes": [], "labels": []}
    report = {"created": False, "merged": False, "deleted": False}
    phase = "create"
    try:
        response = json.loads(bridge.sync_entries(email, token, device, json.dumps([
            {"id": identity, "base": content, "local": content, "create": True}]), json.dumps(state)))
        if "error" in response:
            report["error_code"] = response.get("code", "unexpected")
            raise _ReportedFailure()
        state = response["state"]
        base = response["results"][identity]["content"]
        report["created"] = True
        phase = "remote_edit"
        keep = bridge._connect(email, token, device, identity, state)
        fixture = keep.get(identity)
        if fixture is None or fixture.title != title:
            raise ValueError("fixture missing")
        fixture.add("Added from Keep", False, gkeepapi.node.NewListItemPlacementValue.Bottom)
        keep.sync()
        local = copy.deepcopy(base)
        local["items"] = [local["items"][0], local["items"][2], local["items"][1]]
        local["items"][0]["text"] = "Renamed section"
        local["items"][2]["checked"] = True
        phase = "merge"
        response = json.loads(bridge.sync_entries(email, token, device, json.dumps([
            {"id": identity, "base": base, "local": local}]), json.dumps(state)))
        if "error" in response:
            report["error_code"] = response.get("code", "unexpected")
            raise _ReportedFailure()
        state = response["state"]
        merged = response["results"][identity]["content"]
        rows = merged["items"]
        report["merged"] = len(rows) == 4 and [row["id"] for row in rows[:3]] == [section, second, first] and rows[2]["checked"] and rows[3]["text"] == "Added from Keep"
        if not report["merged"]:
            report["error_code"] = "merge_assertion"
    except _ReportedFailure:
        pass
    except Exception as error:
        report["error_code"] = bridge._error(error)["code"]
        report["phase"] = phase
    finally:
        try:
            keep = bridge._connect(email, token, device, identity, state)
            fixture = keep.get(identity)
            if fixture is not None and not fixture.deleted:
                if fixture.id != identity or fixture.title != title:
                    raise ValueError("cleanup guard")
                fixture.delete()
                keep.sync()
            remaining = keep.get(identity)
            report["deleted"] = remaining is None or remaining.deleted
        except Exception as error:
            report["cleanup_error"] = bridge._error(error)["code"]
            report["fixture_id"] = identity
    return json.dumps(report)
