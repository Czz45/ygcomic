import hashlib
import json
import pathlib
import struct
import sys
import zipfile

apk, original, allowlist = map(pathlib.Path, sys.argv[1:4])
expected = json.loads(allowlist.read_text(encoding='utf-8-sig'))
assert len(expected) == 7

def verify_elf(payload):
    assert payload[:6] == b'\x7fELF\x02\x01' and struct.unpack_from('<H', payload, 18)[0] == 183
    offset = struct.unpack_from('<Q', payload, 32)[0]
    ent_size, count = struct.unpack_from('<HH', payload, 54)
    load_count = 0
    for index in range(count):
        kind, _, start, virtual, _, _, _, align = struct.unpack_from('<IIQQQQQQ', payload, offset + index * ent_size)
        if kind == 1:
            assert align >= 16384 and (start - virtual) % 16384 == 0, 'ELF page alignment differs'
            load_count += 1
    assert load_count > 0, 'No ELF load segments'

with zipfile.ZipFile(apk) as new, zipfile.ZipFile(original) as old:
    for z in (new, old):
        names = z.namelist()
        assert len(set(names)) == len(names), 'Duplicate zip entry'
        internal = {p for p in names if p in expected or (p.startswith('assets/mihon_builtin/') and not p.endswith('/'))}
        assert internal == set(expected), 'Private resource inventory differs'
        for p, digest in expected.items():
            assert hashlib.sha256(z.read(p)).hexdigest() == digest.lower(), 'Private resource hash differs'
    libs = sorted(p for p in new.namelist() if p.startswith('lib/') and p.endswith('.so'))
    assert libs and libs == sorted(p for p in old.namelist() if p.startswith('lib/') and p.endswith('.so')), 'Native library inventory differs'
    engine = next(p for p in libs if p.endswith('/libyg_anime_engine.so'))
    assert new.read(engine) == old.read(engine), 'Rust engine changed'
    for p in libs:
        assert p.split('/')[1] == 'arm64-v8a', 'Unexpected native ABI'
        verify_elf(new.read(p))
print(f'Private payload SHA-256: 7/7 unchanged; ARM64 ELF segments aligned to 16 KiB: {len(libs)} libraries; Rust engine identical')
