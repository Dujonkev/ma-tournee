package fr.djangohome.matournee;

import android.annotation.SuppressLint;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;

/** Graphiques dessinés à la main, sans bibliothèque. */
final class Charts {

    interface Format { String of(double value); }

    private Charts() { }

    /** Barres : toucher une barre affiche sa valeur. */
    @SuppressLint("ViewConstructor")
    static final class Bars extends View {
        private final Kit k;
        private final double[] values;
        private final String[] labels;
        private final String[] names;
        private final Format format;
        private final int color;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private int selected;
        private double max;

        /** labels : texte sous la barre (vide = rien) ; names : texte complet de la barre choisie. */
        Bars(Kit k, double[] values, String[] labels, String[] names, int color, Format format) {
            super(k.a);
            this.k = k;
            this.values = values;
            this.labels = labels;
            this.names = names;
            this.color = color;
            this.format = format;
            selected = values.length - 1;
            for (double v : values) max = Math.max(max, v);
            // Sans valeur le dernier jour, on montre la dernière barre remplie.
            for (int i = values.length - 1; i >= 0 && max > 0; i--) if (values[i] > 0) { selected = i; break; }
            describe();
        }

        private void describe() {
            setContentDescription(values.length == 0 ? "Graphique vide" : names[selected] + " : " + format.of(values[selected]));
        }

        @Override protected void onMeasure(int w, int h) {
            setMeasuredDimension(MeasureSpec.getSize(w), k.dp(190));
        }

        @Override protected void onDraw(Canvas c) {
            int n = values.length;
            if (n == 0) return;
            float top = k.dp(44), bottom = getHeight() - k.dp(24), step = getWidth() / (float) n;
            p.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            p.setTextAlign(Paint.Align.LEFT);
            p.setColor(k.text);
            p.setTextSize(k.dp(20));
            String value = format.of(values[selected]);
            c.drawText(value, 0, k.dp(18), p);
            float after = p.measureText(value) + k.dp(8);
            p.setTypeface(Typeface.DEFAULT);
            p.setColor(k.muted);
            p.setTextSize(k.dp(13));
            c.drawText(names[selected], after, k.dp(18), p);

            p.setColor(k.line);
            c.drawRect(0, bottom, getWidth(), bottom + Math.max(1, k.dp(1)), p);
            float bar = Math.min(k.dp(30), step * 0.68f), radius = Math.min(k.dp(7), bar / 2);
            p.setTextAlign(Paint.Align.CENTER);
            p.setTextSize(k.dp(11));
            for (int i = 0; i < n; i++) {
                float cx = step * i + step / 2;
                float h = max <= 0 ? 0 : (float) (values[i] / max) * (bottom - top);
                if (values[i] > 0) {
                    h = Math.max(h, k.dp(4));
                    r.set(cx - bar / 2, bottom - h, cx + bar / 2, bottom);
                    p.setColor(i == selected ? color : Kit.alpha(color, 0x70));
                    c.drawRoundRect(r, radius, radius, p);
                }
                if (!labels[i].isEmpty()) {
                    p.setColor(i == selected ? k.text : k.muted);
                    c.drawText(labels[i], cx, getHeight() - k.dp(6), p);
                }
            }
        }

        @SuppressLint("ClickableViewAccessibility")
        @Override public boolean onTouchEvent(MotionEvent e) {
            if (values.length == 0) return false;
            if (e.getAction() == MotionEvent.ACTION_DOWN || e.getAction() == MotionEvent.ACTION_MOVE) {
                int i = (int) (e.getX() / (getWidth() / (float) values.length));
                i = Math.max(0, Math.min(values.length - 1, i));
                if (i != selected) { selected = i; describe(); invalidate(); }
            }
            return true;
        }
    }

    /** Courbe avec dégradé : points répartis selon leur date. */
    @SuppressLint("ViewConstructor")
    static final class Line extends View {
        private final Kit k;
        private final long[] times;
        private final double[] values;
        private final String first, last;
        private final Format format;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        Line(Kit k, long[] times, double[] values, String first, String last, Format format) {
            super(k.a);
            this.k = k;
            this.times = times;
            this.values = values;
            this.first = first;
            this.last = last;
            this.format = format;
            setContentDescription("Courbe du " + first + " au " + last);
        }

        @Override protected void onMeasure(int w, int h) {
            setMeasuredDimension(MeasureSpec.getSize(w), k.dp(170));
        }

        @Override protected void onDraw(Canvas c) {
            int n = values.length;
            if (n < 2) return;
            double min = values[0], max = values[0];
            for (double v : values) { min = Math.min(min, v); max = Math.max(max, v); }
            p.setTextSize(k.dp(11));
            p.setTypeface(Typeface.DEFAULT);
            float left = Math.max(p.measureText(format.of(max)), p.measureText(format.of(min))) + k.dp(10);
            float right = getWidth() - k.dp(8), top = k.dp(12), bottom = getHeight() - k.dp(30);
            double range = Math.max(max - min, 0.001);
            long span = Math.max(1, times[n - 1] - times[0]);

            p.setColor(k.muted);
            c.drawText(format.of(max), 0, top + k.dp(4), p);
            if (max > min) c.drawText(format.of(min), 0, bottom + k.dp(4), p);
            p.setColor(k.line);
            c.drawRect(left, top, right, top + 1, p);
            c.drawRect(left, bottom, right, bottom + 1, p);

            Path line = new Path();
            float x = 0, y = 0;
            for (int i = 0; i < n; i++) {
                x = left + (right - left) * (times[i] - times[0]) / (float) span;
                y = max > min ? bottom - (float) ((values[i] - min) / range) * (bottom - top) : (top + bottom) / 2;
                if (i == 0) line.moveTo(x, y); else line.lineTo(x, y);
            }
            Path area = new Path(line);
            area.lineTo(x, bottom);
            area.lineTo(left, bottom);
            area.close();
            p.setShader(new LinearGradient(0, top, 0, bottom, Kit.alpha(k.accent, 0x55), Kit.alpha(k.accent, 0), Shader.TileMode.CLAMP));
            c.drawPath(area, p);
            p.setShader(null);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(k.dp(3));
            p.setStrokeJoin(Paint.Join.ROUND);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setColor(k.accent);
            c.drawPath(line, p);
            p.setStyle(Paint.Style.FILL);
            c.drawCircle(x, y, k.dp(6), p);
            p.setColor(k.surface);
            c.drawCircle(x, y, k.dp(3), p);

            p.setColor(k.muted);
            c.drawText(first, left, getHeight() - k.dp(8), p);
            p.setTextAlign(Paint.Align.RIGHT);
            c.drawText(last, right, getHeight() - k.dp(8), p);
            p.setTextAlign(Paint.Align.LEFT);
        }
    }
}
