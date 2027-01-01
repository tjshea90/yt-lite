#!/usr/bin/env python3
"""API-29 compatibility scanner (we have no emulator, so find NoSuchMethodError bugs statically).

Lists every call in the built APK's dex to a java.*/android.* method (or class) that does NOT exist in the API-29
android.jar. Those crash on the Android 10 tablet with NoSuchMethodError / NoClassDefFoundError unless guarded by an
SDK_INT check or rewritten (see buildSrc ApiCompat + app/.../compat/Compat.kt).

  python3 tools/apicheck.py [APK]        (default: android/build/outputs/apk/debug/android-debug.apk; use the DEBUG apk: names intact)
Exit code 1 if unguarded-looking problems exist in third-party/extractor code.
"""
import re, struct, subprocess, sys, zipfile, tempfile, os, collections

SDK = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or "/opt/android-sdk"
ANDROID_JAR = f"{SDK}/platforms/android-29/android.jar"
import glob
DEXDUMP = sorted(glob.glob(f"{SDK}/build-tools/*/dexdump"))[-1]
apk = sys.argv[1] if len(sys.argv) > 1 else "android/build/outputs/apk/debug/android-debug.apk"

# ---- parse android.jar (API 29) class files: members + hierarchy -------------------------------------------------
def parse(data):
    p = 8
    n, = struct.unpack(">H", data[p:p+2]); p += 2
    cp = [None] * n
    i = 1
    while i < n:
        t = data[p]; p += 1
        if t == 1:
            l, = struct.unpack(">H", data[p:p+2]); cp[i] = data[p+2:p+2+l].decode("utf8", "replace"); p += 2 + l
        elif t in (3, 4, 9, 10, 11, 12, 17, 18): p += 4
        elif t in (5, 6): p += 8; i += 1
        elif t in (7, 8, 16, 19, 20): cp[i] = ("ref", struct.unpack(">H", data[p:p+2])[0]); p += 2
        elif t == 15: p += 3
        else: raise ValueError(t)
        i += 1
    access, this, sup, ic = struct.unpack(">HHHH", data[p:p+8]); p += 8
    ifs = [struct.unpack(">H", data[p+2*k:p+2*k+2])[0] for k in range(ic)]; p += 2 * ic
    cname = lambda idx: cp[cp[idx][1]]
    def members():
        nonlocal p
        cnt, = struct.unpack(">H", data[p:p+2]); p += 2
        out = set()
        for _ in range(cnt):
            acc, ni, di, ac = struct.unpack(">HHHH", data[p:p+8]); p += 8
            out.add((cp[ni], cp[di]))
            for _ in range(ac):
                _, ln = struct.unpack(">HI", data[p:p+6]); p += 6 + ln
        return out
    fields = members()
    methods = members()
    return dict(name=cname(this), super=cname(sup) if sup else None, ifs=[cname(x) for x in ifs],
                methods=methods, fields={f[0] for f in fields}, iface=bool(access & 0x200))

classes = {}
with zipfile.ZipFile(ANDROID_JAR) as z:
    for nme in z.namelist():
        if nme.endswith(".class"):
            c = parse(z.read(nme)); classes[c["name"]] = c

def has_method(cls, name, desc, seen=None):
    c = classes.get(cls)
    if c is None: return None   # unknown class
    if (name, desc) in c["methods"]: return True
    for parent in ([c["super"]] if c["super"] else []) + c["ifs"]:
        r = has_method(parent, name, desc)
        if r: return True
    if c["iface"] and (name, desc) in classes["java/lang/Object"]["methods"]: return True
    return False

def has_field(cls, name):
    c = classes.get(cls)
    if c is None: return None
    if name in c["fields"]: return True
    for parent in ([c["super"]] if c["super"] else []) + c["ifs"]:
        if has_field(parent, name): return True
    return False

# Known-benign findings (reviewed): guarded by SDK checks or never executed on Android. Prefix match on the key.
ALLOW = (
    "[MISSING CLASS] java/beans/",            # Rhino JavaToJSONConverters (only for JSON.stringify of Java beans)
    "[MISSING CLASS] javax/script/",          # Rhino's JSR-223 wrapper; the extractor uses org.mozilla.javascript.Context
    "[MISSING CLASS] java/lang/ClassValue",   # kotlinx.coroutines JVM-only cache
    "[MISSING CLASS] java/lang/instrument/",  # kotlinx.coroutines debug agent (JVM only)
    "android/net/ssl/SSLSockets.",            # OkHttp Android17SocketAdapter, SDK-gated
    # YT Lite's own calls to newer APIs, each behind an SDK_INT check or a @RequiresApi helper (lint's NewApi, which sees the guards, passes with 0 errors):
    "android/app/PictureInPictureParams$Builder.setAutoEnterEnabled",       # MainActivity.pipParams, SDK_INT >= 31
    "android/app/PictureInPictureParams$Builder.setSeamlessResizeEnabled",  # same
    "android/os/Environment.isExternalStorageManager",                      # MainActivity folder picker, SDK_INT >= 30
    "android/os/VibrationEffect.startComposition",                          # Haptics.composed (@RequiresApi 30)
    "android/os/Vibrator.areAllPrimitivesSupported",                        # same
    "android/os/Vibrator.vibrate(Landroid/os/VibrationEffect;Landroid/os/VibrationAttributes;)",   # Haptics.play, SDK_INT >= 33
    "android/security/NetworkSecurityPolicy.getDomainEncryptionMode",   # OkHttp AndroidDns, SDK-gated
    "[MISSING CLASS] android/os/VibratorManager",                           # Haptics.vibrator, SDK_INT >= 31
    "[MISSING CLASS] android/os/VibrationEffect$Composition",               # Haptics.composed (@RequiresApi 30)
    "[MISSING CLASS] android/os/VibrationAttributes",                       # Haptics.play, SDK_INT >= 33
    "[MISSING CLASS] android/util/CloseGuard",                              # OkHttp Android10Platform, SDK_INT >= 30 in both methods
)

# ---- scan dex ----------------------------------------------------------------------------------------------------
ref = re.compile(r"invoke-\w+(?:/range)?\s+\{[^}]*\},\s+L((?:java|javax|android|org/json|org/xml|org/w3c|dalvik)/[^;]*);\.([^:]+):(\([^)]*\)\S+)")
fref = re.compile(r"[is](?:get|put)(?:-\w+)?\s+\w+,(?:\s+\w+,)?\s+L((?:java|javax|android|org/json|org/xml|org/w3c|dalvik)/[^;]*);\.([^:]+):")
hdr = re.compile(r"\|\[[0-9a-f]+\] (\S+)")
problems = collections.defaultdict(set)
with tempfile.TemporaryDirectory() as td:
    with zipfile.ZipFile(apk) as z:
        dexes = [n for n in z.namelist() if re.fullmatch(r"classes\d*\.dex", n)]
        z.extractall(td, dexes)
    for d in dexes:
        out = subprocess.run([DEXDUMP, "-d", os.path.join(td, d)], capture_output=True).stdout.decode("utf8", "replace")
        caller = "?"
        for line in out.splitlines():
            h = hdr.search(line)
            if h and ":(" in h.group(1): caller = h.group(1); continue
            fm = fref.search(line)
            if fm:
                fcls, fname = fm.groups()
                if has_field(fcls, fname) is False:
                    problems[f"[FIELD] {fcls}.{fname}"].add(caller.split(":")[0])
                continue
            m = ref.search(line)
            if not m: continue
            cls, name, desc = m.groups()
            if name == "<init>":
                ok = has_method(cls, name, desc)
            else:
                ok = has_method(cls, name, desc)
            if ok is False:
                problems[f"{cls}.{name}{desc}"].add(caller.split(":")[0])
            elif ok is None and cls.startswith(("java/", "javax/", "android/")):
                problems[f"[MISSING CLASS] {cls}"].add(caller.split(":")[0])

def area(c):  # which library does the caller belong to
    for pre in ("org.schabi", "org.jsoup", "org.mozilla", "com.google.protobuf", "com.grack", "okhttp3", "okio", "coil3",
                "kotlin", "androidx.media3", "androidx.compose", "androidx", "app.ytlite", "com.google"):
        if c.startswith(pre): return pre
    return "other"

mine = 0
for k in sorted(problems):
    callers = sorted(problems[k]); areas = collections.Counter(area(c) for c in callers)
    if k.startswith(ALLOW): continue
    risky = [a for a in areas if a in ("org.schabi", "org.jsoup", "org.mozilla", "com.grack", "okhttp3", "okio", "coil3", "kotlin", "app.ytlite", "com.google.protobuf")]
    flag = "RISK " if risky else "guard?"
    mine += bool(risky)
    print(f"{flag} {k}\n        callers: {dict(areas)}  e.g. {callers[0]}")
print(f"\n{len(problems)} distinct missing API refs (androidx ones are version-gated by design); "
      f"{mine} UNREVIEWED from non-androidx code (likely real crashes on Android 10).")
sys.exit(1 if mine else 0)
