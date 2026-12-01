"""On-device gkeepapi boundary. No credentials, account dumps or HTTP bodies are logged."""
import json
import logging
import threading
import time
import re
import keep_merge

import gkeepapi
import gpsoauth
import requests

# Both libraries use requests sessions. Bound network waits, including authentication.
_request = requests.sessions.Session.request
_diagnostics = threading.local()


class KeepRateLimited(requests.exceptions.HTTPError):
    def __init__(self, retry_after=60):
        super().__init__("Google Keep rate limit")
        self.retry_after = retry_after


def _bounded_request(self, *args, **kwargs):
    kwargs.setdefault("timeout", (15, 40))
    stats = getattr(_diagnostics, "stats", None)
    started = time.monotonic() if stats is not None else None
    response = None
    try:
        response = _request(self, *args, **kwargs)
    finally:
        if stats is not None:
            stats["calls"] += 1
            stats["duration_ms"] += round((time.monotonic() - started) * 1000)
            # Payload sizes only; never retain the body, URL, headers or exceptions.
            request = getattr(response, "request", None)
            body = getattr(request, "body", None)
            if isinstance(body, str):
                stats["sent"] += len(body.encode("utf-8"))
            elif isinstance(body, bytes):
                stats["sent"] += len(body)
            if response is not None and getattr(response, "_content_consumed", False):
                content = getattr(response, "_content", None)
                if isinstance(content, bytes):
                    stats["received"] += len(content)
    # gkeepapi otherwise retries rate limits indefinitely, leaving the phone busy.
    if response.status_code == 429:
        delay = response.headers.get("Retry-After", "60")
        delay = min(3600, max(15, int(delay))) if delay.isdigit() else 60
        response.close()
        raise KeepRateLimited(delay)
    return response


requests.sessions.Session.request = _bounded_request
logging.getLogger("gkeepapi").setLevel(logging.CRITICAL)
logging.getLogger("gpsoauth").setLevel(logging.CRITICAL)


def diagnostic_call(method, *args):
    """Measure all HTTP calls (including authentication/pages) within one bridge operation."""
    stats = {"calls": 0, "duration_ms": 0, "sent": 0, "received": 0}
    _diagnostics.stats = stats
    try:
        result = json.loads(globals()[method](*args))
        result["_diagnostics"] = stats
        return json.dumps(result)
    finally:
        del _diagnostics.stats


def reconcile(base, local, remote):
    """Only equal copies or a single changed side can be reconciled automatically."""
    if local == remote:
        return "equal"
    if local == base:
        return "pull"
    if remote == base:
        return "push"
    return "conflict"


def _content(note, preview=False):
    if isinstance(note, gkeepapi.node.List):
        rows = []
        for item in note.items:
            section = len(item.text) >= 6 and item.text.startswith("---") and item.text.endswith("---")
            rows.append({"id": item.id, "text": item.text[3:-3] if section else item.text,
                         "checked": False if section else item.checked, "section": section})
        # Section lists keep checked rows in place, matching the app's editor.
        if not any(row["section"] for row in rows):
            rows = [row for row in rows if not row["checked"]] + [row for row in rows if row["checked"]]
        return {"title": note.title, "body": "", "items": rows[:8] if preview else rows}
    return {"title": note.title, "body": note.text[:400] if preview else note.text}


def _text_note(keep, note_id):
    note = keep.get(note_id)
    if note is None or note.deleted or note.trashed:
        raise ValueError("missing")
    if not isinstance(note, (gkeepapi.node.Note, gkeepapi.node.List)):
        raise ValueError("unsupported")
    return note


class _ScopedKeep(gkeepapi.Keep):
    """The server's feed is account-wide; hydrate only the linked tree outside the picker."""
    def __init__(self, scope=None):
        self.scope = _scope(scope)
        super().__init__()

    def _parseNodes(self, raw):
        if self.scope is not None:
            allowed = set(_scope_ids(self.scope)) | set(self._nodes)
            while True:
                children = {node["id"] for node in raw if node.get("parentId") in allowed and node.get("parentId") != "root"}
                if children <= allowed:
                    break
                allowed |= children
            raw = [node for node in raw if node["id"] in allowed]
        super()._parseNodes(raw)


def _scope_ids(scope):
    return () if scope is None else (scope,) if isinstance(scope, str) else tuple(scope)


def _scope(scope):
    if scope is None:
        return None
    identities = sorted(set(_scope_ids(scope)))
    return identities[0] if len(identities) == 1 else tuple(identities)


def _checkpoint(keep, note_id):
    state = keep.dump()
    allowed = set(_scope_ids(note_id))
    for node in state["nodes"]:
        if node.get("parentId") in allowed:
            allowed.add(node["id"])
    state["nodes"] = [node for node in state["nodes"] if node["id"] in allowed]
    label_ids = {label["labelId"] for node in state["nodes"] for label in node.get("labelIds", []) if isinstance(label, dict)}
    state["labels"] = [label for label in state["labels"] if label["mainId"] in label_ids]
    state["scope"] = note_id
    return state


class _KeepSession:
    def __init__(self):
        self.key = self.auth = self.keep = None
        self.clean_state = None
        self.catalog_state = None
        self.catalog_at = 0

    def remember_read(self, keep):
        # Initial sync can span many pages. Retain completed read pages on a rate limit.
        if keep._keep_version is not None:
            self.clean_state = _checkpoint(keep, keep.scope) if keep.scope is not None else {**keep.dump(), "scope": None}

    def discard(self, credentials=False):
        # A failed push may leave dirty nodes behind. Never replay them on the next read.
        self.keep = None
        if credentials:
            self.auth = self.key = None
            self.clean_state = None
            self.catalog_state = None

    def connect(self, email, token, device_id, scope=None, state=None):
        scope = _scope(scope)
        key = (email, token, device_id)
        if key != self.key:
            self.discard(credentials=True)
            self.key = key
        if self.auth is None:
            auth = gkeepapi.APIAuth(gkeepapi.Keep.OAUTH_SCOPES)
            auth.load(email, token, device_id)
            self.auth = auth
        if self.keep is not None and self.keep.scope != scope:
            if scope is None:
                state = self.catalog_state
            elif set(_scope_ids(scope)) <= set(_scope_ids(self.keep.scope)) or all(self.keep.get(identity) is not None for identity in _scope_ids(scope)):
                state = _checkpoint(self.keep, scope)
            elif self.catalog_state is not None:
                # Reuse the explicitly browsed catalog when selecting several entries.
                catalog = _ScopedKeep()
                catalog.restore(self.catalog_state)
                if all(catalog.get(identity) is not None for identity in _scope_ids(scope)):
                    state = _checkpoint(catalog, scope)
            self.discard()
            self.clean_state = state
        if self.keep is not None:
            try:
                self.keep.sync()
            except gkeepapi.exception.ResyncRequiredException:
                self.discard()
                self.clean_state = state = None
            except Exception:
                self.remember_read(self.keep)
                raise
            else:
                if scope is not None:
                    self.remember_read(self.keep)
                return self.keep
        keep = _ScopedKeep(scope)
        if self.clean_state is not None and _scope(self.clean_state.get("scope")) == scope:
            state = self.clean_state
        try:
            try:
                keep.load(self.auth, state=state if state and _scope(state.get("scope")) == scope else None)
            except gkeepapi.exception.ResyncRequiredException:
                self.clean_state = None
                keep = _ScopedKeep(scope)
                keep.load(self.auth)
        except Exception:
            self.remember_read(keep)
            raise
        self.keep = keep
        if scope is not None:
            self.remember_read(keep)
        return keep


_session = _KeepSession()
_session_lock = threading.RLock()


def _connect(email, token, device_id, scope=None, state=None):
    return _session.connect(email, token, device_id, scope, state)


def clear_session():
    with _session_lock:
        _session.discard(credentials=True)
    return "{}"


def clear_catalog(email, token, device_id):
    with _session_lock:
        _session.catalog_state = None
        if _session.keep is not None and _session.keep.scope is None:
            _session.keep = None
        if _session.clean_state is not None and _session.clean_state.get("scope") is None:
            _session.clean_state = None
    return "{}"


def _error(error):
    if isinstance(error, KeepRateLimited):
        return {"error": "Google is limiting Keep requests. Automatic sync will wait before retrying.",
                "code": "rate_limited", "retry_after": error.retry_after}
    if isinstance(error, gkeepapi.exception.LoginException):
        reason = error.args[0] if error.args and isinstance(error.args[0], str) else ""
        if reason in {"NeedsBrowser", "CaptchaRequired"}:
            return {"error": "Google needs another browser sign-in. Reconnect in Credentials with a fresh sign-in cookie.", "code": "authentication"}
        if reason in {"UNKNOWN_ERR", "RateLimitExceeded", "ServiceUnavailable"}:
            return {"error": "Google's token refresh is temporarily unavailable. Automatic sync will wait before retrying.",
                    "code": "auth_temporary", "retry_after": 120}
        detail = " (BadAuthentication)" if reason == "BadAuthentication" else ""
        return {"error": "Google rejected the saved master token" + detail + ". Reconnect in Credentials. Your linked note is kept.",
                "code": "authentication"}
    if isinstance(error, requests.exceptions.Timeout):
        return {"error": "Google Keep timed out. Your local edits are kept; automatic sync will retry later.", "code": "timeout"}
    if isinstance(error, requests.exceptions.SSLError):
        return {"error": "Could not establish a secure connection to Google Keep. Check your phone's date, network and VPN.", "code": "tls"}
    if isinstance(error, requests.exceptions.RequestException):
        return {"error": "Could not reach Google Keep. Check your connection and try again.", "code": "network"}
    if isinstance(error, gkeepapi.exception.APIException):
        status = error.code
        if status == 429:
            return _error(KeepRateLimited())
        if status in (401, 403):
            return {"error": "Google Keep refused access (HTTP " + str(status) + "). Reconnect in Credentials.", "code": "authentication"}
        detail = " (HTTP " + str(status) + ")" if isinstance(status, int) and 400 <= status <= 599 else ""
        return {"error": "Google Keep returned a service error" + detail + ". Your local note is kept.", "code": "api"}
    if isinstance(error, gkeepapi.exception.ParseException):
        return {"error": "gkeepapi could not read Google's note format. Your local note is kept.", "code": "parse"}
    if isinstance(error, gkeepapi.exception.UpgradeRecommendedException):
        return {"error": "Google requires a newer Keep client. The gkeepapi integration needs an update.", "code": "upgrade"}
    if isinstance(error, gkeepapi.exception.SyncException):
        return {"error": "Google requested a fresh sync. Automatic sync will retry.", "code": "sync"}
    if isinstance(error, gkeepapi.exception.MergeException):
        return {"error": "This entry changed during upload. Automatic sync will merge the latest edits.", "code": "merge"}
    if isinstance(error, ValueError):
        messages = {
            "missing": "This entry was deleted or moved to trash in Google Keep.",
            "unsupported": "This Keep entry is not a supported note or list.",
            "changed_type": "This entry changed between text and a list. Deselect it and select it again.",
            "exchange_failed": "Google did not accept this sign-in cookie. Sign in again and paste a fresh oauth_token value.",
        }
        return {"error": messages.get(str(error), "Google Keep returned an unexpected response. Try again."), "code": "response"}
    return {"error": "Google Keep could not finish syncing. Your local note is kept. Try again.", "code": "unexpected"}


def _run(operation, invalidate=True):
    with _session_lock:
        try:
            return json.dumps(operation(), ensure_ascii=False)
        except Exception as error:
            if invalidate:
                _session.discard(credentials=isinstance(error, gkeepapi.exception.LoginException))
            # Only fixed messages/codes leave Python, never raw exception/response data.
            result = _error(error)
            if invalidate and _session.clean_state is not None and _session.clean_state.get("scope") is not None:
                result["state"] = _session.clean_state
            return json.dumps(result)


def exchange_token(email, cookie, device_id):
    """Exchange a transient sign-in cookie; only the returned master token is saved by Android."""
    def operation():
        if not email.strip() or not cookie.strip():
            raise ValueError("exchange_failed")
        response = gpsoauth.exchange_token(email.strip(), cookie.strip(), device_id)
        token = response.get("Token")
        if not isinstance(token, str) or not token.strip():
            raise ValueError("exchange_failed")
        return {"token": token.strip()}
    return _run(operation, invalidate=False)


def list_notes(email, token, device_id):
    def operation():
        keep = _connect(email, token, device_id)
        _session.catalog_state = {**keep.dump(), "scope": None}
        _session.catalog_at = time.monotonic()
        return {"notes": [
            {"id": note.id, **_content(note, preview=True)}
            for note in keep.all()
            if isinstance(note, (gkeepapi.node.Note, gkeepapi.node.List)) and not note.deleted and not note.trashed
        ]}
    return _run(operation)


def read_note(email, token, device_id, note_id, linked_json="[]"):
    def operation():
        scope = _scope([note_id] + json.loads(linked_json))
        keep = _connect(email, token, device_id, scope)
        return {"content": _content(_text_note(keep, note_id)), "state": _checkpoint(keep, scope)}
    return _run(operation)


def _apply_list(note, content):
    existing = {item.id: item for item in note.children if isinstance(item, gkeepapi.node.ListItem)}
    desired = content["items"]
    ids = [row["id"] for row in desired]
    if len(ids) != len(set(ids)):
        raise ValueError("duplicate list item ids")
    for item in list(existing.values()):
        if item.id not in ids:
            for child in list(item.subitems):
                item.dedent(child)
            item.delete()
    id_map = {}
    for index, row in enumerate(desired):
        text = "---" + row["text"] + "---" if row.get("section") else row["text"]
        checked = False if row.get("section") else row["checked"]
        item = existing.get(row["id"])
        if item is None:
            if re.fullmatch(r"[0-9a-f]{10,16}\.[0-9a-f]{16}", row["id"]):
                item = gkeepapi.node.ListItem(id_=row["id"], parent_id=note.id, parent_server_id=note.server_id)
                item.text, item.checked = text, checked
                note.append(item)
                note.touch(True)
            else:
                item = note.add(text, checked)
                id_map[row["id"]] = item.id
        else:
            if item.deleted:
                item.undelete()
            if item.text != text:
                item.text = text
            if item.checked != checked:
                item.checked = checked
        position = (len(desired) - index) * gkeepapi.node.List.SORT_DELTA
        if item.sort != position:
            item.sort = position
    note.title = content["title"]
    return id_map


def sync_note(email, token, device_id, note_id, base_json, local_json,
              resolution="", expected_remote_json="null", state_json="null"):
    def operation():
        keep = _connect(email, token, device_id, note_id, json.loads(state_json))
        note = _text_note(keep, note_id)
        remote = _content(note)
        base, local = json.loads(base_json), json.loads(local_json)
        if ("items" in remote) != ("items" in local):
            raise ValueError("changed_type")
        decision = reconcile(base, local, remote)
        if decision == "conflict" and resolution:
            # A conflict choice applies only to the remote version the person saw.
            if remote == json.loads(expected_remote_json):
                decision = "push" if resolution == "local" else "pull"
        if decision == "conflict":
            return {"conflict": remote, "state": _checkpoint(keep, note_id)}
        if decision == "push":
            id_map = _apply_list(note, local) if "items" in local else {}
            if "items" not in local:
                note.title, note.text = local["title"], local["body"]
            keep.sync()
            return {"content": _content(_text_note(keep, note_id)), "direction": "push", "id_map": id_map,
                    "state": _checkpoint(keep, note_id)}
        return {"content": remote, "direction": decision, "state": _checkpoint(keep, note_id)}
    return _run(operation)


def merge_snapshots(email, token, device_id, base_json, local_json, remote_json, prefer=""):
    try:
        return json.dumps({"content": keep_merge.content(json.loads(base_json), json.loads(local_json), json.loads(remote_json), prefer)}, ensure_ascii=False)
    except keep_merge.Conflict:
        return json.dumps({"conflict": True})


def sync_entries(email, token, device_id, entries_json, state_json="null"):
    def operation():
        entries, state = json.loads(entries_json), json.loads(state_json)
        identities = [entry["id"] for entry in entries]
        if not identities:
            return {"results": {}, "state": None}
        scope = _scope(identities)
        # A preassigned ID for a new export needs no historical account fetch.
        if state:
            previous = set(_scope_ids(state.get("scope")))
            added = set(identities) - previous
            if added <= {entry["id"] for entry in entries if entry.get("create")} or not added:
                state = {**state, "scope": scope}
        keep = _connect(email, token, device_id, scope, state)
        results, uploads = {}, []
        for entry in entries:
            identity = entry["id"]
            try:
                note = keep.get(identity)
                if note is None and entry.get("create"):
                    node_type = gkeepapi.node.List if "items" in entry["local"] else gkeepapi.node.Note
                    note = node_type(id_=identity)
                    keep.add(note)
                    desired = entry["local"]
                else:
                    note = _text_note(keep, identity)
                    remote = _content(note)
                    if ("items" in remote) != ("items" in entry["local"]):
                        raise ValueError("changed_type")
                    try:
                        desired = keep_merge.content(entry["base"], entry["local"], remote)
                    except keep_merge.Conflict:
                        if entry.get("resolution") and remote == entry.get("expected_remote"):
                            desired = keep_merge.content(entry["base"], entry["local"], remote, entry["resolution"])
                        else:
                            results[identity] = {"conflict": remote}
                            continue
                    if desired == remote:
                        results[identity] = {"content": remote}
                        continue
                mapping = _apply_list(note, desired) if "items" in desired else {}
                if "items" not in desired:
                    note.title, note.text = desired["title"], desired["body"]
                uploads.append((identity, mapping))
            except ValueError as error:
                results[identity] = _error(error)
        if uploads:
            keep.sync()  # One upload batch for every linked entry.
        for identity, mapping in uploads:
            results[identity] = {"content": _content(_text_note(keep, identity)), "id_map": mapping}
        return {"results": results, "state": _checkpoint(keep, scope)}
    return _run(operation)


def runtime_check():
    """Used by Android verification without contacting Google."""
    note = gkeepapi.Keep().createNote("Phone runtime", "gkeepapi is running locally")
    import ssl
    ssl.create_default_context()
    gpsoauth.create_ssl_context()
    gpsoauth.build_exchange_token_data("fixture@example.com", "fixture-cookie", "0123456789abcdef")
    # Imports the native crypto extension used by gpsoauth.
    from Cryptodome.Hash import SHA256
    return json.dumps({"title": note.title, "body": note.text,
                       "crypto": SHA256.new(b"keep").hexdigest(), "version": gkeepapi.__version__})


def diagnose(email, token, device_id, note_id="", state_json="null"):
    """Read-only Google probe. Android strips the private 'state' payload before reporting codes/timings."""
    stage = "authentication"
    try:
        auth = gkeepapi.APIAuth(gkeepapi.Keep.OAUTH_SCOPES)
        auth.load(email, token, device_id)
        stage = "initial_read"
        _session.discard(credentials=True)
        _session.key, _session.auth = (email, token, device_id), auth
        scope = _scope(json.loads(note_id) if note_id.startswith("[") else note_id or None)
        started = time.monotonic()
        keep = _connect(email, token, device_id, scope, json.loads(state_json))
        initial_ms = round((time.monotonic() - started) * 1000)
        stage = "incremental_read"
        started = time.monotonic()
        keep.sync()
        return json.dumps({"ok": True, "stage": stage, "initial_ms": initial_ms,
                           "incremental_ms": round((time.monotonic() - started) * 1000),
                           "scoped": scope is not None, "state": _checkpoint(keep, scope) if scope is not None else None})
    except Exception as error:
        classes = (gkeepapi.exception.LoginException, gkeepapi.exception.APIException,
                   gkeepapi.exception.ParseException, gkeepapi.exception.ResyncRequiredException,
                   gkeepapi.exception.UpgradeRecommendedException, gkeepapi.exception.MergeException,
                   requests.exceptions.Timeout, requests.exceptions.SSLError,
                   requests.exceptions.ConnectionError, requests.exceptions.HTTPError, KeyError, ValueError)
        kind = next((cls.__name__ for cls in classes if isinstance(error, cls)), "UnexpectedError")
        result = {"ok": False, "stage": stage, "kind": kind}
        result["code"] = _error(error)["code"]
        if isinstance(error, KeepRateLimited):
            result["http_status"] = 429
            result["retry_after"] = error.retry_after
        if isinstance(error, gkeepapi.exception.LoginException) and error.args:
            known = {"BadAuthentication", "NeedsBrowser", "CaptchaRequired", "UNKNOWN_ERR", "ServiceDisabled",
                     "DeviceManagementRequiredOrSyncDisabled", "RateLimitExceeded"}
            if error.args[0] in known:
                result["google_code"] = error.args[0]
        if isinstance(error, gkeepapi.exception.APIException):
            result["http_status"] = error.code if isinstance(error.code, int) else 0
        return json.dumps(result)
