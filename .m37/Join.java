import java.io.*;
/** old.mp4: the two streams joined as 1.20.1 did (that code is still the app's way out for odd files); new.mp4: as M36 does */
public class Join {
    public static void main(String[] x) throws Exception {
        File v = new File(x[0]), a = new File(x[1]);
        for (String kind : new String[] {"mp4", "webm"}) {
            if (kind.equals("webm")) { if (x.length < 4) return; v = new File(x[2]); a = new File(x[3]); }
            File old = new File("old." + kind);
            var m = app.ytlite.ui.Mux.class.getDeclaredMethod(kind, File.class, File.class, OutputStream.class);
            m.setAccessible(true);
            try (var o = new BufferedOutputStream(new FileOutputStream(old))) { m.invoke(app.ytlite.ui.Mux.INSTANCE, v, a, o); }
            System.out.println("index of the old one: " + app.ytlite.ui.MuxIndex.INSTANCE.ensure(old));
            File out = new File("new." + kind);
            app.ytlite.ui.Mux.INSTANCE.join(v, a, out, kind.equals("webm"), () -> kotlin.Unit.INSTANCE);
            System.out.println(old.length() + " " + out.length() + " " + app.ytlite.ui.DownloadLog.INSTANCE.report());
            File mended = new File("mended." + kind);
            System.out.println("mended from the old one: " + app.ytlite.ui.Mux.INSTANCE.tryPlain(java.util.List.of(old), mended, kind.equals("webm")) + ", the same file: " + (java.nio.file.Files.mismatch(out.toPath(), mended.toPath()) == -1));
        }
    }
}
