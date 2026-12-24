import android.graphics.ImageFormat;
import android.media.*;
import android.os.*;
import java.nio.ByteBuffer;
import java.util.*;

/** run on the device with app_process: Android's own reader and player on a file, outside any app */
public class Check {
    static long t0; static StringBuilder PLACES;
    static String at() { return String.format(Locale.US, "%5.1f s", (SystemClock.elapsedRealtime() - t0) / 1000.0); }
    public static void main(String[] x) throws Exception {
        if (x[0].equals("read")) { read(x[1], false); read(x[1], true); } else play(x[1], Integer.parseInt(x[2]), x.length > 3 ? Integer.parseInt(x[3]) : -1);
        System.exit(0);
    }
    static void read(String f, boolean jump) throws Exception {
        MediaExtractor e = new MediaExtractor();
        e.setDataSource(f);
        int n = e.getTrackCount();
        ByteBuffer b = ByteBuffer.allocate(4 << 20);
        for (int i = 0; i < n; i++) {
            MediaFormat m = e.getTrackFormat(i);
            e.selectTrack(i);
            if (jump) e.seekTo(20_000_000, MediaExtractor.SEEK_TO_CLOSEST_SYNC);
            long begin = e.getSampleTime();
            int count = 0; long last = 0;
            while (e.readSampleData(b, 0) >= 0) { count++; last = Math.max(last, e.getSampleTime()); if (!e.advance()) break; }
            System.out.println("  reader" + (jump ? " after a jump to 20 s (it stands at " + begin / 1000 + " ms): " : ": ") + m.getString("mime") + " says " + (m.containsKey("durationUs") ? m.getLong("durationUs") / 1000 + " ms" : "no length") + ", gives " + count + " samples, the last at " + last / 1000 + " ms");
            e.unselectTrack(i);
        }
        e.release();
    }
    static void play(String f, int seconds, final int jump) throws Exception {
        Looper.prepareMainLooper();
        t0 = SystemClock.elapsedRealtime();
        final MediaPlayer p = new MediaPlayer();
        HandlerThread h = new HandlerThread("pictures"); h.start();
        final int[] pictures = new int[600];
        final ImageReader r = ImageReader.newInstance(640, 360, ImageFormat.PRIVATE, 3);
        r.setOnImageAvailableListener(y -> { Image i = y.acquireLatestImage(); if (i != null) { i.close(); pictures[(int) Math.min(599, (SystemClock.elapsedRealtime() - t0) / 1000)]++; } }, new Handler(h.getLooper()));
        p.setSurface(r.getSurface());
        p.setOnErrorListener((q, a, b) -> { System.out.println("  player: error " + a + " " + b); System.exit(1); return true; });
        p.setOnCompletionListener(q -> { System.out.println("  player: says the video is over after " + at() + " at " + q.getCurrentPosition() + " ms"); finish(p, pictures); });
        p.setOnInfoListener((q, a, b) -> { System.out.println("  player: " + (a == 701 ? "stops to load" : a == 702 ? "goes on" : a == 3 ? "first picture" : "info " + a) + " at " + q.getCurrentPosition() + " ms"); return true; });
        p.setDataSource(f);
        p.prepare();
        t0 = SystemClock.elapsedRealtime();
        p.start();
        final Handler m = new Handler(Looper.getMainLooper());
        final StringBuilder places = new StringBuilder("  it says it is at (every 2 s):");
        m.postDelayed(new Runnable() { public void run() { places.append(' ').append(p.getCurrentPosition() / 1000); m.postDelayed(this, 2000); } }, 2000);
        PLACES = places;
        if (jump >= 0) m.postDelayed(() -> { p.seekTo(jump * 1000); System.out.println("  player: jump to " + jump + " s after 4 s"); }, 4000);
        m.postDelayed(() -> { System.out.println("  player: after " + at() + " it is at " + p.getCurrentPosition() + " of " + p.getDuration() + " ms"); finish(p, pictures); }, seconds * 1000L);
        Looper.loop();
    }
    static void finish(MediaPlayer p, int[] n) {
        StringBuilder b = new StringBuilder("  pictures in each second:");
        for (int i = 0; i <= Math.min(598, (SystemClock.elapsedRealtime() - t0) / 1000); i++) b.append(' ').append(n[i]);
        System.out.println(PLACES); System.out.println(b); System.exit(0);
    }
}
