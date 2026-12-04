#!/usr/bin/env python3
"""List the strings of an APK's (or a .dex file's) string table that contain any of the given fragments; exit 1 if a fragment is not found anywhere.

    python3 tools/dexstrings.py android/build/outputs/apk/release/android-release.apk "Even picture timing" "Faster decoder for 60 fps videos"

Why it exists: R8 removes code it can prove is dead, and a Settings row whose condition folds to `false` (1.9.0: `SwitchPlayer` did not forward `canHalfRate`)
leaves NO trace in the release build except the missing strings. A unit test of the pure logic cannot see that; looking for the row's label in the dex can.
(For the code around a string: `/opt/android-sdk/build-tools/36.0.0/dexdump -d classes.dex`.)
"""
import struct, sys, zipfile


def dex_strings(d):
    n, off = struct.unpack_from('<II', d, 0x38)
    out = []
    for i in range(n):
        o = struct.unpack_from('<I', d, off + 4 * i)[0]
        while d[o] & 0x80:  # uleb128 length (in UTF-16 units; the bytes end with NUL)
            o += 1
        o += 1
        out.append(d[o:d.index(b'\0', o)].decode('utf-8', 'replace'))
    return out


def all_strings(path):
    if path.endswith('.dex'):
        return dex_strings(open(path, 'rb').read())
    out = []
    with zipfile.ZipFile(path) as z:
        for name in z.namelist():
            if name.startswith('classes') and name.endswith('.dex'):
                out += dex_strings(z.read(name))
    return out


if __name__ == '__main__':
    if len(sys.argv) < 3:
        sys.exit(__doc__)
    ss = all_strings(sys.argv[1])
    missing = 0
    for frag in sys.argv[2:]:
        hits = [s for s in ss if frag in s]
        print(f"{'ok     ' if hits else 'MISSING'} {frag!r}: {len(hits)} string(s)" + (f", e.g. {hits[0][:90]!r}" if hits else ''))
        missing += not hits
    sys.exit(1 if missing else 0)
