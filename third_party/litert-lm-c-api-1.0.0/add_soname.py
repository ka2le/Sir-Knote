"""Add DT_SONAME in place to the official Android v0.19.1 binaries.

Replace the redundant $ORIGIN DT_RUNPATH entry, referencing the library name
already present in .dynstr. All dependencies are Android system libraries.
No code, segment, section, string table or alignment changes are made.
"""
import hashlib
import json
import pathlib
import struct

directory = pathlib.Path(__file__).resolve().parent
project = directory.parents[1]
source = json.loads((directory / 'source.json').read_text())
packaged = {}
for abi in source['binaries']:
    path = project / 'app/src/main/jniLibs' / abi / 'liblitert-lm.so'
    original = path.read_bytes()
    data = bytearray(original)
    assert data[:6] == b'\x7fELF\x02\x01'
    phoff = struct.unpack_from('<Q', data, 32)[0]
    phsize, phnum = struct.unpack_from('<HH', data, 54)
    headers = [struct.unpack_from('<IIQQQQQQ', data, phoff + i * phsize) for i in range(phnum)]
    dynamic = next(h for h in headers if h[0] == 2)
    entries = [(offset, *struct.unpack_from('<qQ', data, offset))
               for offset in range(dynamic[2], dynamic[2] + dynamic[5], 16)]
    if not any(tag == 14 for _, tag, _ in entries):
        assert hashlib.sha256(original).hexdigest() == source['binaries'][abi]
        straddr = next(value for _, tag, value in entries if tag == 5)
        strsize = next(value for _, tag, value in entries if tag == 10)
        segment = next(h for h in headers if h[0] == 1 and h[3] <= straddr < h[3] + h[5])
        start = segment[2] + straddr - segment[3]
        strings = bytes(data[start:start + strsize])
        name = strings.index(b'liblitert-lm.so\x00')
        offset, _, old = next(entry for entry in entries if entry[1] == 29)
        assert strings[old:strings.index(b'\x00', old)] == b'$ORIGIN'
        struct.pack_into('<qQ', data, offset, 14, name)
        assert data[:offset] == original[:offset] and data[offset + 16:] == original[offset + 16:]
        path.write_bytes(data)
    packaged[abi] = hashlib.sha256(path.read_bytes()).hexdigest()
source['packaging_fix'] = 'Replaced redundant Android $ORIGIN DT_RUNPATH with DT_SONAME=liblitert-lm.so in place; only one 16-byte dynamic entry changed'
source['packaged_binaries'] = packaged
(directory / 'source.json').write_text(json.dumps(source, indent=2) + '\n')
print(json.dumps(packaged, indent=2))
