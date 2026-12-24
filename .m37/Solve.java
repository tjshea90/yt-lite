import android.content.*;
import android.os.*;
import java.io.*;
import java.lang.reflect.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** run on the device with app_process as root: the app's own QuickSolver with the real QuickJS, on a preprocessed player made by hand */
public class Solve {
    static ClassLoader cl;
    static int bad;
    static void check(String what, Object want, Object got) { boolean ok = Objects.equals(want, got); if (!ok) bad++; System.out.println((ok ? "  ok   " : "  WRONG ") + what + ": " + (String.valueOf(got).length() > 200 ? "..." : got) + (ok ? "" : ", wanted " + want)); }
    /** calls a suspend function and waits for it */
    static Object run(Object o, String name, Object... x) throws Exception {
        Class<?> f2 = cl.loadClass("kotlin.jvm.functions.Function2");
        Object block = Proxy.newProxyInstance(cl, new Class<?>[]{f2}, (p, m, a) -> {
            if (!m.getName().equals("invoke")) return m.getName().equals("hashCode") ? (Object) System.identityHashCode(p) : m.getName().equals("equals") ? (Object) (p == a[0]) : "block";
            Object[] all = Arrays.copyOf(x, x.length + 1); all[x.length] = a[1];
            for (Method q : o.getClass().getMethods()) if (q.getName().equals(name) && q.getParameterTypes().length == all.length) { q.setAccessible(true); try { return q.invoke(o, all); } catch (InvocationTargetException e) { throw e.getCause(); } }
            throw new NoSuchMethodException(name);
        });
        Object empty = cl.loadClass("kotlin.coroutines.EmptyCoroutineContext").getField("INSTANCE").get(null);
        for (Method q : cl.loadClass("kotlinx.coroutines.BuildersKt").getMethods()) if (q.getName().equals("runBlocking") && q.getParameterTypes().length == 2) return q.invoke(null, empty, block);
        throw new NoSuchMethodException("runBlocking");
    }
    static void write(File f, String s) throws Exception { f.getParentFile().mkdirs(); try (FileOutputStream o = new FileOutputStream(f)) { o.write(s.getBytes(StandardCharsets.UTF_8)); } }
    static String sha(String s) throws Exception { StringBuilder b = new StringBuilder(); for (byte y : java.security.MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8))) b.append(String.format("%02x", y)); return b.substring(0, 32); }

    public static void main(String[] x) throws Exception {
        Looper.prepareMainLooper();
        Class<?> at = Class.forName("android.app.ActivityThread");
        Object t = at.getMethod("systemMain").invoke(null);
        Context sys = (Context) at.getMethod("getSystemContext").invoke(t);
        Context app = sys.createPackageContext(x[0], Context.CONTEXT_INCLUDE_CODE | Context.CONTEXT_IGNORE_SECURITY);
        cl = app.getClassLoader();
        final File cache = new File("/data/local/tmp/solver");
        Context c = new ContextWrapper(app) { @Override public File getCacheDir() { return cache; } };
        File dir = new File(cache, "ejs");
        for (File f : dir.listFiles() == null ? new File[0] : dir.listFiles()) f.delete();
        Constructor<?> make = cl.loadClass("app.ytlite.android.QuickSolver").getConstructor(Context.class);
        Constructor<?> player = cl.loadClass("app.ytlite.engine.KeptPlayer").getConstructor(String.class, int.class, long.class);
        // as big as YouTube's
        StringBuilder pad = new StringBuilder();
        for (int i = 0; pad.length() < 2_000_000; i++) pad.append("function f").append(i).append("(a,b){var c=a*").append(i).append("+b;for(var d=0;d<c;d++){c-=d}return c}\n");
        String pre = pad + "_result.n=function(a){return a.split('').reverse().join('')};_result.sig=function(a){return a.toUpperCase()};\n//th-end";
        String js = "(function(){var a={signatureTimestamp:20400}})()";
        write(new File(dir, "player-" + sha(js) + ".js"), pre);      // (as 1.20.2 left it: no note)

        Object one = make.newInstance(c);
        check("nothing noted yet", null, run(one, "kept"));
        check("no kept player to load", false, run(one, "loadKept"));
        long t0 = SystemClock.elapsedRealtime();
        check("the script's own copy is found", true, run(one, "load", js));
        System.out.println("  " + one.getClass().getMethod("getDetail").invoke(one) + " (" + (SystemClock.elapsedRealtime() - t0) + " ms)");
        Object p = player.newInstance("aaaaaaaa", 20400, 1766000000L);
        run(one, "remember", p);
        check("it is noted", p, run(one, "kept"));

        Object two = make.newInstance(c);
        check("after a restart", p, run(two, "kept"));
        check("nothing held before", false, two.getClass().getMethod("holdsPlayer").invoke(two));
        t0 = SystemClock.elapsedRealtime();
        check("the kept player loads without the script", true, run(two, "loadKept"));
        System.out.println("  " + two.getClass().getMethod("getDetail").invoke(two) + " (" + (SystemClock.elapsedRealtime() - t0) + " ms)");
        check("and is held", true, two.getClass().getMethod("holdsPlayer").invoke(two));
        t0 = SystemClock.elapsedRealtime();
        check("it answers", "{n:abc=cba, sig:xyz=XYZ}", String.valueOf(new TreeMap<>((Map<?, ?>) run(two, "solve", Arrays.asList("abc"), Arrays.asList("xyz")))));
        System.out.println("  an answer took " + (SystemClock.elapsedRealtime() - t0) + " ms");

        // a newer script the solver cannot make anything of: false, and the kept one comes back
        check("rubbish is not a player", false, run(two, "load", "(function(){var a={signatureTimestamp:20500}})()"));
        check("the note is still the old one's", p, run(two, "kept"));
        check("which loads again", true, run(two, "loadKept"));
        check("and answers", "{n:abc=cba}", String.valueOf(run(two, "solve", Arrays.asList("abc"), new ArrayList<String>())));

        write(new File(dir, "player-" + sha(js) + ".js"), pre.substring(0, 100_000) + "\n//th-end");
        Object three = make.newInstance(c);
        check("a broken copy does not load", false, run(three, "loadKept"));
        check("and is forgotten", null, run(three, "kept"));
        System.out.println(bad == 0 ? "SOLVER fine" : "SOLVER " + bad + " WRONG");
        System.exit(0);
    }
}
