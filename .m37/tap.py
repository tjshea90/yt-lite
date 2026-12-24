import re, sys
x = open(sys.argv[1]).read()
n = [(m.group(1) or m.group(2), m.group(3)) for m in re.finditer(r'<node [^>]*?text="([^"]*)"[^>]*?content-desc="([^"]*)"[^>]*?bounds="([^"]*)"', x) if m.group(1) or m.group(2)]
if len(sys.argv) < 3: print("  on the screen: " + " | ".join(t for t, _ in n)[:1500])
else:
    for t, b in n:
        if t == sys.argv[2]:
            a = list(map(int, re.findall(r"\d+", b))); print((a[0] + a[2]) // 2, (a[1] + a[3]) // 2); break
