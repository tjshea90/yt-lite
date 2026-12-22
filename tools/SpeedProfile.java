import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.InflaterInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Speed profile: tells Android to turn the WHOLE app into machine code when it is installed, instead of interpreting it until it has warmed
 * up. Plain Java, no libraries, run from the source file (Java 11 or newer). The same file is used in all of Tj's Android repositories.
 *
 *   java SpeedProfile.java make  OUTDIR [--rules FILE] classes.dex [classes2.dex ...]
 *       Writes two asset files made from the final dex files of the build:
 *         OUTDIR/art-profile/baseline.prof  format 015: Android 16 and newer read this very path in the APK at EVERY install (also a
 *                                           sideloaded one) and compile the app from it before the install ends.
 *         OUTDIR/speed/primary.prof         format 010: Android 9 to 11. SpeedUp.java (in the app) hands it to Android after an update, and
 *                                           an updater can hand it over with the APK.
 *       Every method with code is marked hot. FILE (the build's own expanded and renamed ART profile) only adds the "used at start" marks,
 *       which decide the order of the compiled code.
 *   java SpeedProfile.java check APP.apk
 *       The release gate: both files are in the APK, belong to exactly the dex files in it, and cover the whole app. Exit code 1 if not.
 *   java SpeedProfile.java dm    APP.apk OUT.dm
 *       The 010 file as a dex-metadata file, to install by hand on Android 9 to 11 (for tests).
 */
public final class SpeedProfile {
    static final String ASSET_S = "assets/art-profile/baseline.prof";
    static final String ASSET_P = "assets/speed/primary.prof";
    static final int HOT = 1;
    static final int STARTUP = 2;
    static final int POST = 4;
    static final byte[] MAGIC = {'p', 'r', 'o', 0};
    static final byte[] V_P = {'0', '1', '0', 0};
    static final byte[] V_S = {'0', '1', '5', 0};

    /** What one dex file contributes: its identity, its classes (type indexes) and its methods (index to marks). */
    static final class Dex {
        String key;
        long checksum;
        int typeIds;
        int methodIds;
        final TreeSet<Integer> classes = new TreeSet<>();
        final TreeMap<Integer, Integer> methods = new TreeMap<>();
        Map<String, Integer> byName; // "Lcls;->name(args)ret" to index, only when rules are given
    }

    public static void main(String[] a) throws Exception {
        if (a.length >= 3 && a[0].equals("make")) {
            make(a);
        } else if (a.length == 2 && a[0].equals("check")) {
            System.exit(check(a[1]) ? 0 : 1);
        } else if (a.length == 3 && a[0].equals("dm")) {
            dm(a[1], a[2]);
        } else {
            System.err.println("usage: make OUTDIR [--rules FILE] DEX... | check APK | dm APK OUT.dm");
            System.exit(2);
        }
    }

    static void make(String[] a) throws IOException {
        Path out = Paths.get(a[1]);
        Path rules = null;
        boolean noClasses = false; // for experiments
        List<Path> files = new ArrayList<>();
        for (int i = 2; i < a.length; i++) {
            if (a[i].equals("--rules")) {
                rules = Paths.get(a[++i]);
            } else if (a[i].equals("--no-classes")) {
                noClasses = true;
            } else {
                files.add(Paths.get(a[i]));
            }
        }
        files.sort((x, y) -> dexNumber(x.getFileName().toString()) - dexNumber(y.getFileName().toString()));
        List<Dex> dexes = new ArrayList<>();
        for (Path f : files) {
            dexes.add(readDex(Files.readAllBytes(f), dexes.isEmpty() ? "base.apk" : "base.apk!classes" + (dexes.size() + 1) + ".dex", rules != null));
        }
        if (noClasses) {
            dexes.forEach(d -> d.classes.clear());
        }
        int marked = rules == null ? 0 : applyRules(dexes, rules);
        byte[] s = writeS(dexes);
        byte[] p = writeP(dexes);
        same(dexes, readS(s));
        same(dexes, readP(p));
        write(out.resolve("art-profile/baseline.prof"), s);
        write(out.resolve("speed/primary.prof"), p);
        System.out.println("speed profile: " + count(dexes) + (rules == null ? "" : ", " + marked + " methods marked from the start-up rules") + "; "
                + s.length + " + " + p.length + " bytes");
    }

    static boolean check(String apk) throws IOException {
        List<Dex> dexes = new ArrayList<>();
        byte[] s;
        byte[] p;
        try (ZipFile z = new ZipFile(apk)) {
            for (int i = 1; ; i++) {
                ZipEntry e = z.getEntry(i == 1 ? "classes.dex" : "classes" + i + ".dex");
                if (e == null) {
                    break;
                }
                dexes.add(readDex(z.getInputStream(e).readAllBytes(), "", false));
            }
            s = entry(z, ASSET_S);
            p = entry(z, ASSET_P);
        }
        boolean ok = true;
        for (int n = 0; n < 2; n++) {
            String name = n == 0 ? ASSET_S : ASSET_P;
            byte[] b = n == 0 ? s : p;
            String bad = null;
            if (dexes.isEmpty()) {
                bad = "the APK has no classes.dex";
            } else if (b == null) {
                bad = "is not in the APK";
            } else {
                try {
                    same(dexes, n == 0 ? readS(b) : readP(b));
                } catch (IOException | RuntimeException e) {
                    bad = e.getMessage();
                }
            }
            if (bad != null) {
                System.out.println("  FAIL  speed profile " + name + ": " + bad);
                ok = false;
            }
        }
        if (ok) {
            System.out.println("  OK    speed profile covers the whole app: " + count(dexes));
        }
        return ok;
    }

    static void dm(String apk, String out) throws IOException {
        byte[] p;
        try (ZipFile z = new ZipFile(apk)) {
            p = entry(z, ASSET_P);
        }
        if (p == null) {
            throw new IOException(ASSET_P + " is not in " + apk);
        }
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        try (java.util.zip.ZipOutputStream z = new java.util.zip.ZipOutputStream(b)) {
            z.putNextEntry(new ZipEntry("primary.prof"));
            z.write(p);
            z.closeEntry();
        }
        Files.write(Paths.get(out), b.toByteArray());
    }

    static byte[] entry(ZipFile z, String name) throws IOException {
        ZipEntry e = z.getEntry(name);
        return e == null ? null : z.getInputStream(e).readAllBytes();
    }

    static void write(Path f, byte[] b) throws IOException {
        Files.createDirectories(f.getParent());
        Files.write(f, b);
    }

    static String count(List<Dex> dexes) {
        int m = 0;
        int c = 0;
        for (Dex d : dexes) {
            m += d.methods.size();
            c += d.classes.size();
        }
        return m + " methods in " + c + " classes, " + dexes.size() + " dex file" + (dexes.size() == 1 ? "" : "s");
    }

    /** The profile read back has every class and every method of the dex files as hot, and belongs to exactly these dex files. */
    static void same(List<Dex> want, List<Dex> got) throws IOException {
        if (want.size() != got.size()) {
            throw new IOException("is for " + got.size() + " dex files, the app has " + want.size());
        }
        for (int i = 0; i < want.size(); i++) {
            Dex w = want.get(i);
            Dex g = got.get(i);
            if (w.checksum != g.checksum || w.methodIds != g.methodIds || (g.typeIds != 0 && g.typeIds != w.typeIds)) {
                throw new IOException("was made for another build (dex file " + (i + 1) + " differs)");
            }
            if (!g.classes.containsAll(w.classes)) {
                throw new IOException("misses classes of dex file " + (i + 1));
            }
            for (int m : w.methods.keySet()) {
                if ((g.methods.getOrDefault(m, 0) & HOT) == 0) {
                    throw new IOException("does not mark every method of dex file " + (i + 1));
                }
            }
        }
    }

    // ------------------------------------------------------------------------------------------- the dex file

    static int dexNumber(String name) {
        String n = name.replaceAll("^classes(\\d*)\\.dex$", "$1");
        return n.isEmpty() ? 1 : Integer.parseInt(n);
    }

    static Dex readDex(byte[] b, String key, boolean names) throws IOException {
        if (b.length < 112 || b[0] != 'd' || b[1] != 'e' || b[2] != 'x') {
            throw new IOException("not a dex file");
        }
        ByteBuffer d = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
        Dex x = new Dex();
        x.key = key;
        CRC32 crc = new CRC32();
        crc.update(b);
        x.checksum = crc.getValue();
        x.typeIds = d.getInt(0x40);
        x.methodIds = d.getInt(0x58);
        int classDefs = d.getInt(0x60);
        int classOff = d.getInt(0x64);
        for (int i = 0; i < classDefs; i++) {
            int o = classOff + i * 32;
            x.classes.add(d.getInt(o));
            int data = d.getInt(o + 24);
            if (data == 0) {
                continue;
            }
            int[] pos = {data};
            int fields = uleb(b, pos);
            fields += uleb(b, pos);
            int direct = uleb(b, pos);
            int virtual = uleb(b, pos);
            for (int f = 0; f < fields; f++) {
                uleb(b, pos);
                uleb(b, pos);
            }
            for (int part = 0; part < 2; part++) {
                int idx = 0;
                int n = part == 0 ? direct : virtual;
                for (int m = 0; m < n; m++) {
                    idx += uleb(b, pos);
                    int access = uleb(b, pos);
                    int code = uleb(b, pos);
                    if (code != 0 || (access & 0x100) != 0) { // has code, or is native (its bridge is compiled too)
                        x.methods.put(idx, HOT);
                    }
                }
            }
        }
        if (names) {
            x.byName = new HashMap<>();
            for (int m : x.methods.keySet()) {
                x.byName.put(methodName(b, d, m), m);
            }
        }
        return x;
    }

    static int uleb(byte[] b, int[] pos) {
        int r = 0;
        int shift = 0;
        int v;
        do {
            v = b[pos[0]++] & 0xff;
            r |= (v & 0x7f) << shift;
            shift += 7;
        } while ((v & 0x80) != 0);
        return r;
    }

    static String string(byte[] b, ByteBuffer d, int idx) {
        int[] pos = {d.getInt(d.getInt(0x3c) + idx * 4)};
        uleb(b, pos);
        int end = pos[0];
        while (b[end] != 0) {
            end++;
        }
        return new String(b, pos[0], end - pos[0], StandardCharsets.UTF_8);
    }

    static String type(byte[] b, ByteBuffer d, int idx) {
        return string(b, d, d.getInt(d.getInt(0x44) + idx * 4));
    }

    static String methodName(byte[] b, ByteBuffer d, int idx) {
        int o = d.getInt(0x5c) + idx * 8;
        int proto = d.getInt(0x4c) + (d.getShort(o + 2) & 0xffff) * 12;
        StringBuilder s = new StringBuilder(type(b, d, d.getShort(o) & 0xffff)).append("->").append(string(b, d, d.getInt(o + 4))).append('(');
        int params = d.getInt(proto + 8);
        if (params != 0) {
            int n = d.getInt(params);
            for (int i = 0; i < n; i++) {
                s.append(type(b, d, d.getShort(params + 4 + i * 2) & 0xffff));
            }
        }
        return s.append(')').append(type(b, d, d.getInt(proto + 4))).toString();
    }

    /** Adds the start-up marks (S, P) of an expanded profile whose names are those of the final dex files. */
    static int applyRules(List<Dex> dexes, Path rules) throws IOException {
        int n = 0;
        for (String line : Files.readAllLines(rules)) {
            int cls = line.indexOf('L');
            int arrow = line.indexOf("->");
            if (cls <= 0 || arrow < cls || line.indexOf('*') >= 0) {
                continue;
            }
            String marks = line.substring(0, cls);
            if (!marks.matches("[HSP]+")) {
                continue;
            }
            int add = (marks.indexOf('S') >= 0 ? STARTUP : 0) | (marks.indexOf('P') >= 0 ? POST : 0);
            if (add == 0) {
                continue;
            }
            String name = line.substring(cls).trim();
            int plus = name.indexOf('+'); // an inline cache after the name: not used here
            if (plus > 0) {
                name = name.substring(0, plus);
            }
            for (Dex d : dexes) {
                Integer m = d.byName.get(name);
                if (m != null) {
                    d.methods.merge(m, add, (x, y) -> x | y);
                    n++;
                }
            }
        }
        return n;
    }

    // ------------------------------------------------------------------------------------------- writing (little endian, as Android does)

    static final class Out extends ByteArrayOutputStream {
        void u16(int v) throws IOException {
            if (v < 0 || v > 0xffff) {
                throw new IOException("does not fit in 16 bits: " + v);
            }
            write(v);
            write(v >> 8);
        }

        void u32(long v) {
            write((int) v);
            write((int) (v >> 8));
            write((int) (v >> 16));
            write((int) (v >> 24));
        }
    }

    static byte[] zip(byte[] b) {
        Deflater z = new Deflater(Deflater.BEST_COMPRESSION);
        z.setInput(b);
        z.finish();
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        while (!z.finished()) {
            o.write(buf, 0, z.deflate(buf));
        }
        z.end();
        return o.toByteArray();
    }

    static byte[] hot(Dex d) throws IOException {
        Out o = new Out();
        int last = 0;
        for (Map.Entry<Integer, Integer> e : d.methods.entrySet()) {
            if ((e.getValue() & HOT) != 0) {
                o.u16(e.getKey() - last);
                o.u16(0); // no inline cache
                last = e.getKey();
            }
        }
        return o.toByteArray();
    }

    static byte[] classes(Dex d) throws IOException {
        Out o = new Out();
        int last = 0;
        for (int c : d.classes) {
            o.u16(c - last);
            last = c;
        }
        return o.toByteArray();
    }

    /** One bit per method and mark: first all methods' first mark, then all methods' second one. */
    static byte[] bits(Dex d, int... marks) {
        byte[] b = new byte[(marks.length * d.methodIds + 7) / 8];
        for (int k = 0; k < marks.length; k++) {
            for (Map.Entry<Integer, Integer> e : d.methods.entrySet()) {
                if ((e.getValue() & marks[k]) != 0) {
                    int bit = k * d.methodIds + e.getKey();
                    b[bit / 8] |= (byte) (1 << (bit % 8));
                }
            }
        }
        return b;
    }

    static byte[] writeP(List<Dex> dexes) throws IOException {
        Out body = new Out();
        for (Dex d : dexes) {
            byte[] key = d.key.getBytes(StandardCharsets.UTF_8);
            body.u16(key.length);
            body.u16(d.classes.size());
            body.u32(hot(d).length);
            body.u32(d.checksum);
            body.u32(d.methodIds);
            body.write(key);
        }
        for (Dex d : dexes) {
            body.write(hot(d));
            body.write(classes(d));
            body.write(bits(d, STARTUP, POST));
        }
        byte[] z = zip(body.toByteArray());
        Out o = new Out();
        o.write(MAGIC);
        o.write(V_P);
        o.write(dexes.size());
        o.u32(body.size());
        o.u32(z.length);
        o.write(z);
        return o.toByteArray();
    }

    static byte[] writeS(List<Dex> dexes) throws IOException {
        Out files = new Out();
        Out classes = new Out();
        Out methods = new Out();
        files.u16(dexes.size());
        for (int i = 0; i < dexes.size(); i++) {
            Dex d = dexes.get(i);
            byte[] key = d.key.getBytes(StandardCharsets.UTF_8);
            files.u32(d.checksum);
            files.u32(d.typeIds);
            files.u32(d.methodIds);
            files.u16(key.length);
            files.write(key);
            classes.u16(i);
            classes.u16(d.classes.size());
            classes.write(classes(d));
            int flags = 0;
            for (int f : d.methods.values()) {
                flags |= f;
            }
            int[] marks = (flags & (STARTUP | POST)) == (STARTUP | POST) ? new int[] {STARTUP, POST}
                    : (flags & STARTUP) != 0 ? new int[] {STARTUP} : (flags & POST) != 0 ? new int[] {POST} : new int[0];
            byte[] bits = bits(d, marks);
            byte[] hot = hot(d);
            methods.u16(i);
            methods.u32(2 + bits.length + hot.length);
            methods.u16(flags);
            methods.write(bits);
            methods.write(hot);
        }
        byte[][] raw = {files.toByteArray(), classes.toByteArray(), methods.toByteArray()};
        int[] kind = {0, 2, 3}; // dex files, classes, methods
        Out o = new Out();
        o.write(MAGIC);
        o.write(V_S);
        o.u32(raw.length);
        long offset = 8 + 4 + 16L * raw.length;
        byte[][] stored = new byte[raw.length][];
        for (int i = 0; i < raw.length; i++) {
            stored[i] = i == 0 ? raw[i] : zip(raw[i]); // the list of dex files is stored as it is
            o.u32(kind[i]);
            o.u32(offset);
            o.u32(stored[i].length);
            o.u32(i == 0 ? 0 : raw[i].length);
            offset += stored[i].length;
        }
        for (byte[] b : stored) {
            o.write(b);
        }
        return o.toByteArray();
    }

    // ------------------------------------------------------------------------------------------- reading back

    static byte[] unzip(byte[] b, int off, int len) throws IOException {
        try (InputStream i = new InflaterInputStream(new ByteArrayInputStream(b, off, len))) {
            return i.readAllBytes();
        }
    }

    static ByteBuffer open(byte[] b, byte[] version) throws IOException {
        if (b.length < 12 || !Arrays.equals(Arrays.copyOf(b, 4), MAGIC) || !Arrays.equals(Arrays.copyOfRange(b, 4, 8), version)) {
            throw new IOException("is not a profile of format " + new String(version, 0, 3, StandardCharsets.US_ASCII));
        }
        return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
    }

    static void readHot(ByteBuffer d, int end, Dex x) throws IOException {
        int last = 0;
        while (d.position() < end) {
            last += d.getShort() & 0xffff;
            x.methods.merge(last, HOT, (p, q) -> p | q);
            int caches = d.getShort() & 0xffff;
            for (int c = 0; c < caches; c++) {
                d.getShort(); // the call's address
                int n = d.get() & 0xff;
                if (n != 6 && n != 7) { // 6: a missing type, 7: too many types
                    for (int k = 0; k < n; k++) {
                        d.get();
                        int t = d.get() & 0xff;
                        d.position(d.position() + t * 2);
                    }
                }
            }
        }
        if (d.position() != end) {
            throw new IOException("has a broken list of methods");
        }
    }

    static void readClasses(ByteBuffer d, int n, Dex x) {
        int last = 0;
        for (int i = 0; i < n; i++) {
            last += d.getShort() & 0xffff;
            x.classes.add(last);
        }
    }

    static List<Dex> readP(byte[] b) throws IOException {
        ByteBuffer d = open(b, V_P);
        int n = b[8] & 0xff;
        byte[] raw = unzip(b, 17, d.getInt(13));
        if (raw.length != d.getInt(9)) {
            throw new IOException("has the wrong length");
        }
        ByteBuffer r = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        List<Dex> out = new ArrayList<>();
        int[] classes = new int[n];
        int[] region = new int[n];
        for (int i = 0; i < n; i++) {
            Dex x = new Dex();
            int key = r.getShort() & 0xffff;
            classes[i] = r.getShort() & 0xffff;
            region[i] = r.getInt();
            x.checksum = r.getInt() & 0xffffffffL;
            x.methodIds = r.getInt();
            byte[] k = new byte[key];
            r.get(k);
            x.key = new String(k, StandardCharsets.UTF_8);
            out.add(x);
        }
        for (int i = 0; i < n; i++) {
            Dex x = out.get(i);
            readHot(r, r.position() + region[i], x);
            readClasses(r, classes[i], x);
            readBits(r, x, STARTUP, POST);
        }
        if (r.hasRemaining()) {
            throw new IOException("has bytes left over");
        }
        return out;
    }

    static void readBits(ByteBuffer r, Dex x, int... marks) {
        byte[] bits = new byte[(marks.length * x.methodIds + 7) / 8];
        r.get(bits);
        for (int k = 0; k < marks.length; k++) {
            for (int m = 0; m < x.methodIds; m++) {
                int bit = k * x.methodIds + m;
                if ((bits[bit / 8] >> (bit % 8) & 1) != 0) {
                    x.methods.merge(m, marks[k], (p, q) -> p | q);
                }
            }
        }
    }

    static List<Dex> readS(byte[] b) throws IOException {
        ByteBuffer d = open(b, V_S);
        int sections = d.getInt(8);
        Map<Integer, byte[]> raw = new HashMap<>();
        for (int i = 0; i < sections; i++) {
            int o = 12 + i * 16;
            int off = d.getInt(o + 4);
            int len = d.getInt(o + 8);
            int full = d.getInt(o + 12);
            byte[] r = full == 0 ? Arrays.copyOfRange(b, off, off + len) : unzip(b, off, len);
            if (full != 0 && r.length != full) {
                throw new IOException("has the wrong length");
            }
            raw.put(d.getInt(o), r);
        }
        List<Dex> out = new ArrayList<>();
        ByteBuffer f = ByteBuffer.wrap(raw.get(0)).order(ByteOrder.LITTLE_ENDIAN);
        int n = f.getShort() & 0xffff;
        for (int i = 0; i < n; i++) {
            Dex x = new Dex();
            x.checksum = f.getInt() & 0xffffffffL;
            x.typeIds = f.getInt();
            x.methodIds = f.getInt();
            byte[] k = new byte[f.getShort() & 0xffff];
            f.get(k);
            x.key = new String(k, StandardCharsets.UTF_8);
            out.add(x);
        }
        ByteBuffer c = ByteBuffer.wrap(raw.getOrDefault(2, new byte[0])).order(ByteOrder.LITTLE_ENDIAN);
        while (c.hasRemaining()) {
            Dex x = out.get(c.getShort() & 0xffff);
            readClasses(c, c.getShort() & 0xffff, x);
        }
        ByteBuffer m = ByteBuffer.wrap(raw.getOrDefault(3, new byte[0])).order(ByteOrder.LITTLE_ENDIAN);
        while (m.hasRemaining()) {
            Dex x = out.get(m.getShort() & 0xffff);
            int end = m.getInt();
            end += m.position();
            int flags = m.getShort() & 0xffff;
            List<Integer> marks = new ArrayList<>();
            for (int bit = 2; bit <= flags; bit <<= 1) {
                if ((flags & bit) != 0) {
                    marks.add(bit);
                }
            }
            readBits(m, x, marks.stream().mapToInt(Integer::intValue).toArray());
            readHot(m, end, x);
        }
        return out;
    }
}
