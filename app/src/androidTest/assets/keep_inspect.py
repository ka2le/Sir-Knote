"""Read-only live comparison; reports counts and fixed codes, never note content."""
import json
import traceback
import keep_bridge as bridge
import keep_merge


def inspect(email, token, device, entries_json, state_json):
    entries = json.loads(entries_json)
    report = []
    try:
        keep = bridge._connect(email, token, device, [e['id'] for e in entries], json.loads(state_json))
        for entry in entries:
            result = {'kind': entry['kind'], 'pending_create': entry['create'],
                      'raw_duplicate_ids': entry['raw_duplicate_ids'], 'mapped_id_count': entry['mapped_id_count']}
            report.append(result)
            try:
                note = bridge._text_note(keep, entry['id'])
                base, local, remote = entry['base'], entry['local'], bridge._content(note)
                result.update(local_changed=local != base, remote_changed=remote != base, equal=local == remote,
                              base_rows=len(base.get('items', [])), local_rows=len(local.get('items', [])),
                              remote_rows=len(remote.get('items', [])), duplicate_local_ids=len({r['id'] for r in local.get('items', [])}) != len(local.get('items', [])))
                groups = {}
                for i, row in enumerate(local.get('items', [])):
                    groups.setdefault(row['id'], []).append(i)
                result['duplicate_groups'] = [dict(positions=indices, same_content=all(local['items'][i] == local['items'][indices[0]] for i in indices),
                                                  in_base=any(r['id'] == identity for r in base.get('items', [])))
                                              for identity, indices in groups.items() if len(indices) > 1]
                merged = keep_merge.content(base, local, remote)
                result.update(merge='ok', merged_rows=len(merged.get('items', [])), upload_needed=merged != remote)
                if 'items' in merged:
                    clone = bridge._ScopedKeep(entry['id'])
                    clone.restore(bridge._checkpoint(keep, entry['id']))
                    bridge._apply_list(clone.get(entry['id']), merged)
                    dirty = clone._findDirtyNodes()
                    for node in dirty:
                        node.save()
                    result.update(prepare='ok', dirty_nodes=len(dirty))
            except keep_merge.Conflict:
                result['merge'] = 'conflict'
            except Exception as error:
                result.update(code=bridge._error(error)['code'], exception=type(error).__name__,
                              frames=[{'file': f.filename.rsplit('/', 1)[-1], 'line': f.lineno, 'function': f.name}
                                      for f in traceback.extract_tb(error.__traceback__)])
        return json.dumps(report)
    finally:
        bridge.clear_session()
