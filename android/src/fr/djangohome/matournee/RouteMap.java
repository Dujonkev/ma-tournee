package fr.djangohome.matournee;

import android.annotation.SuppressLint;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.util.LruCache;
import android.view.View;

import org.json.JSONArray;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Plan d'un trajet : tracé GPS et repères, cadrés automatiquement.
 * Le fond vient d'OpenStreetMap et reste en cache 30 jours ; sans réseau, le tracé seul s'affiche.
 */
@SuppressLint("ViewConstructor")
final class RouteMap extends View {

    static final class Pin {
        final double lat, lon;
        final String label;

        Pin(double lat, double lon, String label) { this.lat = lat; this.lon = lon; this.label = label; }
    }

    static String tiles = "https://tile.openstreetmap.org";
    private static final long KEEP_MS = 30L * 24 * 3600 * 1000;
    private static final int MAX_FILES = 600;
    private static final ExecutorService LOADER = Executors.newFixedThreadPool(2);
    private static final LruCache<String, Bitmap> MEMORY = new LruCache<>(48);
    private static final Set<String> LOADING = new HashSet<>();

    private final Kit k;
    private final boolean background;
    private final List<double[]> track = new ArrayList<>();
    private final List<Pin> pins = new ArrayList<>();
    private final Set<String> failed = new HashSet<>();
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint tilePaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final int height;

    RouteMap(Kit k, JSONArray points, List<Pin> pins, int heightDp, boolean background) {
        super(k.a);
        this.k = k;
        this.background = background;
        this.height = heightDp;
        for (int i = 0; points != null && i < points.length(); i++) {
            JSONArray pt = points.optJSONArray(i);
            if (pt == null) continue;
            double lat = pt.optDouble(0), lon = pt.optDouble(1);
            if (valid(lat, lon)) track.add(new double[]{lat, lon});
        }
        for (Pin pin : pins) if (valid(pin.lat, pin.lon)) this.pins.add(pin);
        if (k.dark) {
            // Carte assombrie : couleurs inversées et adoucies.
            tilePaint.setColorFilter(new ColorMatrixColorFilter(new ColorMatrix(new float[]{
                    -0.25f, -0.45f, -0.10f, 0, 232, -0.25f, -0.45f, -0.10f, 0, 236, -0.25f, -0.45f, -0.10f, 0, 246, 0, 0, 0, 1, 0})));
        }
        setContentDescription("Plan du trajet, " + this.pins.size() + " repère(s)");
    }

    private static boolean valid(double lat, double lon) {
        return !Double.isNaN(lat) && !Double.isNaN(lon) && Math.abs(lat) <= 85 && Math.abs(lon) <= 180;
    }

    boolean isEmpty() { return track.isEmpty() && pins.isEmpty(); }

    @Override protected void onMeasure(int w, int h) {
        setMeasuredDimension(MeasureSpec.getSize(w), k.dp(height));
    }

    /** Position dans un monde carré de côté 1 (projection Mercator). */
    private static double worldX(double lon) { return (lon + 180) / 360; }

    private static double worldY(double lat) {
        double s = Math.sin(Math.toRadians(lat));
        return 0.5 - Math.log((1 + s) / (1 - s)) / (4 * Math.PI);
    }

    @Override protected void onDraw(Canvas c) {
        Path shape = new Path();
        shape.addRoundRect(0, 0, getWidth(), getHeight(), k.dp(18), k.dp(18), Path.Direction.CW);
        c.clipPath(shape);
        c.drawColor(k.surface2);
        if (isEmpty()) return;
        double x0 = 1, x1 = 0, y0 = 1, y1 = 0;
        List<double[]> all = new ArrayList<>(track);
        for (Pin pin : pins) all.add(new double[]{pin.lat, pin.lon});
        for (double[] pt : all) {
            double x = worldX(pt[1]), y = worldY(pt[0]);
            x0 = Math.min(x0, x); x1 = Math.max(x1, x);
            y0 = Math.min(y0, y); y1 = Math.max(y1, y);
        }
        float pad = k.dp(34);
        double tile = k.dp(256);
        double fit = Math.min((getWidth() - 2 * pad) / Math.max(x1 - x0, 1e-9), (getHeight() - 2 * pad) / Math.max(y1 - y0, 1e-9));
        double world = Math.min(fit, tile * Math.pow(2, 17));
        double ox = (x0 + x1) / 2 * world - getWidth() / 2.0, oy = (y0 + y1) / 2 * world - getHeight() / 2.0;

        if (background) drawTiles(c, world, ox, oy, tile);

        if (track.size() > 1) {
            Path path = new Path();
            for (int i = 0; i < track.size(); i++) {
                float x = (float) (worldX(track.get(i)[1]) * world - ox), y = (float) (worldY(track.get(i)[0]) * world - oy);
                if (i == 0) path.moveTo(x, y); else path.lineTo(x, y);
            }
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeJoin(Paint.Join.ROUND);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeWidth(k.dp(8));
            p.setColor(k.dark ? 0xCC000000 : 0xE6FFFFFF);
            c.drawPath(path, p);
            p.setStrokeWidth(k.dp(4.5f));
            p.setColor(k.accent);
            c.drawPath(path, p);
            p.setStyle(Paint.Style.FILL);
            dot(c, track.get(0), world, ox, oy, k.good);
            dot(c, track.get(track.size() - 1), world, ox, oy, k.bad);
        }
        p.setTextAlign(Paint.Align.CENTER);
        for (Pin pin : pins) {
            float x = (float) (worldX(pin.lon) * world - ox), y = (float) (worldY(pin.lat) * world - oy);
            p.setColor(k.accent);
            c.drawCircle(x, y, k.dp(14), p);
            p.setColor(k.surface);
            c.drawCircle(x, y, k.dp(12), p);
            p.setColor(k.text);
            p.setFakeBoldText(true);
            p.setTextSize(k.dp(13));
            c.drawText(pin.label, x, y - (p.ascent() + p.descent()) / 2, p);
            p.setFakeBoldText(false);
        }
        if (background) {
            String credit = "© OpenStreetMap";
            p.setTextSize(k.dp(10));
            p.setTextAlign(Paint.Align.RIGHT);
            float w = p.measureText(credit);
            p.setColor(Kit.alpha(k.surface, 0xCC));
            c.drawRect(getWidth() - w - k.dp(10), getHeight() - k.dp(17), getWidth(), getHeight(), p);
            p.setColor(k.muted);
            c.drawText(credit, getWidth() - k.dp(6), getHeight() - k.dp(5), p);
        }
    }

    private void dot(Canvas c, double[] pt, double world, double ox, double oy, int color) {
        float x = (float) (worldX(pt[1]) * world - ox), y = (float) (worldY(pt[0]) * world - oy);
        p.setColor(k.surface);
        c.drawCircle(x, y, k.dp(8), p);
        p.setColor(color);
        c.drawCircle(x, y, k.dp(5.5f), p);
    }

    private void drawTiles(Canvas c, double world, double ox, double oy, double tile) {
        // Un niveau de plus que l'échelle : image nette sur les écrans denses.
        int z = (int) Math.max(2, Math.min(18, Math.round(Math.log(world / tile) / Math.log(2)) + 1));
        int count = 1 << z;
        double size = world / count;
        RectF dst = new RectF();
        for (int ty = (int) Math.max(0, Math.floor(oy / size)); ty < count && ty * size - oy < getHeight(); ty++) {
            for (int tx = (int) Math.max(0, Math.floor(ox / size)); tx < count && tx * size - ox < getWidth(); tx++) {
                String key = z + "/" + tx + "/" + ty;
                Bitmap b = MEMORY.get(key);
                if (b == null) { load(key); continue; }
                float left = (float) (tx * size - ox), top = (float) (ty * size - oy);
                dst.set(left, top, left + (float) size + 1, top + (float) size + 1);
                c.drawBitmap(b, null, dst, tilePaint);
            }
        }
    }

    private void load(String key) {
        if (failed.contains(key)) return;
        synchronized (LOADING) {
            if (!LOADING.add(key)) { postInvalidateDelayed(400); return; }
        }
        File dir = new File(k.a.getCacheDir(), "tiles");
        String agent = k.a.getPackageName() + " (+https://github.com/Dujonkev)";
        LOADER.execute(() -> {
            Bitmap b = null;
            try { b = fetch(dir, key, agent); } catch (Exception ignored) { }
            final Bitmap got = b;
            synchronized (LOADING) { LOADING.remove(key); }
            if (got != null) MEMORY.put(key, got);
            post(() -> {
                if (got == null) failed.add(key);
                invalidate();
            });
        });
    }

    private static Bitmap fetch(File dir, String key, String agent) throws Exception {
        File file = new File(dir, key.replace('/', '_') + ".png");
        boolean fresh = file.exists() && System.currentTimeMillis() - file.lastModified() < KEEP_MS;
        byte[] bytes = null;
        if (!fresh) {
            HttpURLConnection c = (HttpURLConnection) new URL(tiles + "/" + key + ".png").openConnection();
            try {
                c.setConnectTimeout(8_000);
                c.setReadTimeout(10_000);
                c.setRequestProperty("User-Agent", agent);
                if (c.getResponseCode() == 200) bytes = readAll(c.getInputStream());
            } catch (java.io.IOException e) {
                bytes = null;
            } finally { c.disconnect(); }
            if (bytes != null) {
                //noinspection ResultOfMethodCallIgnored
                dir.mkdirs();
                trim(dir);
                try (FileOutputStream out = new FileOutputStream(file)) { out.write(bytes); }
            }
        }
        if (bytes == null) {
            if (!file.exists()) return null;
            bytes = readAll(new FileInputStream(file));
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
    }

    private static synchronized void trim(File dir) {
        File[] files = dir.listFiles();
        if (files == null || files.length < MAX_FILES) return;
        java.util.Arrays.sort(files, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
        //noinspection ResultOfMethodCallIgnored
        for (int i = 0; i < files.length / 3; i++) files[i].delete();
    }

    private static byte[] readAll(InputStream in) throws java.io.IOException {
        try (InputStream i = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = i.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }
}
