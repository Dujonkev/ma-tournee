package fr.djangohome.matournee;

import android.app.Activity;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Icon;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Couleurs du thème (clair / sombre) et composants visuels communs à tous les écrans. */
final class Kit {

    interface Pick { void at(int index); }

    static final int PRIMARY = 0, TONAL = 1, GHOST = 2, DANGER = 3, HERO = 4, HERO_TONAL = 5;

    static final int FILL = ViewGroup.LayoutParams.MATCH_PARENT;
    static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;

    final Activity a;
    final boolean dark;
    final int bg, surface, surface2, line, text, muted, accent, onAccent, accentSoft, good, warn, bad, heroA, heroB, onHero;

    Kit(Activity a, boolean dark) {
        this.a = a;
        this.dark = dark;
        String[] p = dark ? Palette.DARK : Palette.LIGHT;
        int i = 0;
        bg = Color.parseColor(p[i++]);
        surface = Color.parseColor(p[i++]);
        surface2 = Color.parseColor(p[i++]);
        line = Color.parseColor(p[i++]);
        text = Color.parseColor(p[i++]);
        muted = Color.parseColor(p[i++]);
        accent = Color.parseColor(p[i++]);
        onAccent = Color.parseColor(p[i++]);
        accentSoft = Color.parseColor(p[i++]);
        good = Color.parseColor(p[i++]);
        warn = Color.parseColor(p[i++]);
        bad = Color.parseColor(p[i++]);
        heroA = Color.parseColor(p[i++]);
        heroB = Color.parseColor(p[i++]);
        onHero = Color.parseColor(p[i]);
    }

    /** Thème choisi dans les réglages : « auto » (celui du téléphone), « dark » ou « light ». */
    static boolean isDark(Activity a, SharedPreferences prefs) {
        String t = prefs.getString("theme", "auto");
        if ("dark".equals(t)) return true;
        if ("light".equals(t)) return false;
        return (a.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    /** Dessine derrière les barres système et rend à la vue racine la place qu'elles occupent. */
    @SuppressWarnings("deprecation")
    void edgeToEdge(Window w, View root) {
        w.setStatusBarColor(Build.VERSION.SDK_INT >= 30 ? Color.TRANSPARENT : bg);
        w.setNavigationBarColor(Build.VERSION.SDK_INT >= 30 ? Color.TRANSPARENT : surface);
        if (Build.VERSION.SDK_INT >= 30) {
            w.setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((v, insets) -> {
                android.graphics.Insets b = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                v.setPadding(b.left, b.top, b.right, b.bottom);
                return WindowInsets.CONSUMED;
            });
            WindowInsetsController c = w.getDecorView().getWindowInsetsController();
            int light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            if (c != null) c.setSystemBarsAppearance(dark ? 0 : light, light);
        } else if (!dark) {
            w.getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                    | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        }
    }

    // ------------------------------------------------------------------ mesures et fonds

    int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, a.getResources().getDisplayMetrics()));
    }

    static int alpha(int color, int alpha) { return (color & 0x00FFFFFF) | (alpha << 24); }

    GradientDrawable round(int color, float radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radius));
        return g;
    }

    GradientDrawable outlined(int color, float radius, int stroke) {
        GradientDrawable g = round(color, radius);
        g.setStroke(Math.max(1, dp(1)), stroke);
        return g;
    }

    GradientDrawable hero(float radius) {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{heroA, heroB});
        g.setCornerRadius(dp(radius));
        return g;
    }

    Drawable ripple(Drawable content, float radius, int tint) {
        return new RippleDrawable(ColorStateList.valueOf(alpha(tint, 0x2E)), content, round(Color.WHITE, radius));
    }

    // ------------------------------------------------------------------ mise en page

    LinearLayout vertical() {
        LinearLayout l = new LinearLayout(a);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    LinearLayout horizontal() {
        LinearLayout l = new LinearLayout(a);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    static LinearLayout.LayoutParams fill() { return new LinearLayout.LayoutParams(FILL, WRAP); }
    static LinearLayout.LayoutParams wrap() { return new LinearLayout.LayoutParams(WRAP, WRAP); }
    static LinearLayout.LayoutParams weight() { return new LinearLayout.LayoutParams(0, WRAP, 1); }

    void space(LinearLayout parent, int height) {
        parent.addView(new View(a), new LinearLayout.LayoutParams(1, dp(height)));
    }

    /** Vues côte à côte, de même largeur et de même hauteur. */
    LinearLayout row(View... views) {
        LinearLayout l = horizontal();
        l.setBaselineAligned(false);
        for (int i = 0; i < views.length; i++) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, FILL, 1);
            if (i > 0) lp.leftMargin = dp(8);
            l.addView(views[i], lp);
        }
        return l;
    }

    View divider() {
        View v = new View(a);
        v.setBackgroundColor(line);
        v.setLayoutParams(new LinearLayout.LayoutParams(FILL, Math.max(1, dp(1))));
        return v;
    }

    // ------------------------------------------------------------------ textes et icônes

    TextView text(CharSequence s, float sp, int color, boolean strong) {
        TextView t = new TextView(a);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (strong) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        return t;
    }

    /** Chiffres de largeur fixe : un chrono qui avance ne fait pas bouger le texte. */
    TextView digits(CharSequence s, float sp, int color) {
        TextView t = text(s, sp, color, true);
        t.setFontFeatureSettings("tnum");
        return t;
    }

    ImageView icon(int res, float size, int color) {
        ImageView i = new ImageView(a);
        i.setImageResource(res);
        i.setImageTintList(ColorStateList.valueOf(color));
        i.setLayoutParams(new LinearLayout.LayoutParams(dp(size), dp(size)));
        i.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return i;
    }

    /** Icône de raccourci : Android refuse les icônes teintées, on la dessine donc en image. */
    Icon launcherIcon(int res, int color) {
        int size = dp(108), in = dp(33);
        Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(Color.WHITE);
        Drawable d = a.getDrawable(res);
        if (d != null) {
            d.setTint(color);
            d.setBounds(in, in, size - in, size - in);
            d.draw(c);
        }
        return Icon.createWithAdaptiveBitmap(b);
    }

    /** Icône dans une pastille ronde teintée. */
    View badge(int res, int color) {
        ImageView i = icon(res, 40, color);
        i.setPadding(dp(10), dp(10), dp(10), dp(10));
        i.setBackground(round(alpha(color, 0x26), 14));
        return i;
    }

    View section(String title, String action, Runnable onAction) {
        LinearLayout l = horizontal();
        l.setPadding(dp(4), dp(22), 0, dp(10));
        l.addView(text(title, 17, text, true), weight());
        if (action != null) {
            TextView t = text(action, 14, accent, true);
            t.setPadding(dp(10), dp(6), dp(10), dp(6));
            t.setBackground(ripple(null, 12, accent));
            tap(t, action, onAction);
            l.addView(t);
        }
        return l;
    }

    // ------------------------------------------------------------------ cartes et boutons

    LinearLayout card() {
        LinearLayout c = vertical();
        c.setPadding(dp(16), dp(16), dp(16), dp(16));
        c.setBackground(dark ? round(surface, 22) : outlined(surface, 22, line));
        return c;
    }

    LinearLayout heroCard() {
        LinearLayout c = vertical();
        c.setPadding(dp(18), dp(18), dp(18), dp(18));
        c.setBackground(hero(26));
        return c;
    }

    void tap(View v, String label, Runnable action) {
        v.setClickable(true);
        v.setFocusable(true);
        v.setContentDescription(label);
        v.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName(Button.class.getName());
            }
        });
        v.setOnClickListener(x -> {
            x.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            action.run();
        });
    }

    LinearLayout button(int icon, String label, int style, Runnable action) {
        int back, fore;
        switch (style) {
            case PRIMARY: back = accent; fore = onAccent; break;
            case DANGER: back = alpha(bad, 0x22); fore = bad; break;
            case GHOST: back = Color.TRANSPARENT; fore = accent; break;
            case HERO: back = onHero; fore = heroB; break;
            case HERO_TONAL: back = alpha(onHero, 0x2B); fore = onHero; break;
            default: back = surface2; fore = text;
        }
        LinearLayout b = horizontal();
        b.setGravity(Gravity.CENTER);
        b.setMinimumHeight(dp(54));
        b.setPadding(dp(12), dp(8), dp(12), dp(8));
        b.setBackground(ripple(round(back, 17), 17, fore));
        if (icon != 0) b.addView(icon(icon, 21, fore));
        TextView t = text(label, 15.5f, fore, true);
        t.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams lp = wrap();
        if (icon != 0) lp.leftMargin = dp(8);
        b.addView(t, lp);
        tap(b, label, action);
        return b;
    }

    /** Petit bouton arrondi, utilisé à droite d'une ligne. */
    TextView small(String label, int color, Runnable action) {
        TextView t = text(label, 13.5f, color, true);
        t.setGravity(Gravity.CENTER);
        t.setMinHeight(dp(40));
        t.setPadding(dp(14), 0, dp(14), 0);
        t.setBackground(ripple(round(alpha(color, 0x22), 13), 13, color));
        tap(t, label, action);
        return t;
    }

    ImageView iconButton(int res, String label, int color, Runnable action) {
        ImageView i = icon(res, 46, color);
        i.setPadding(dp(11), dp(11), dp(11), dp(11));
        i.setBackground(ripple(null, 23, color));
        i.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        tap(i, label, action);
        return i;
    }

    View stat(int icon, String value, String label, int color) {
        LinearLayout c = card();
        c.setPadding(dp(14), dp(14), dp(12), dp(14));
        c.addView(icon(icon, 20, color));
        TextView v = digits(value, 21, text);
        v.setPadding(0, dp(8), 0, 0);
        v.setSingleLine(true);
        v.setAutoSizeTextTypeUniformWithConfiguration(12, 21, 1, TypedValue.COMPLEX_UNIT_SP);
        c.addView(v, new LinearLayout.LayoutParams(FILL, dp(36)));
        c.addView(text(label, 12.5f, muted, false));
        return c;
    }

    /** Valeur + libellé, posés directement sur une carte colorée. */
    View figure(String value, String label, int color) {
        LinearLayout c = vertical();
        c.addView(digits(value, 20, color));
        c.addView(text(label, 12.5f, alpha(color, 0xD9), false));
        return c;
    }

    // ------------------------------------------------------------------ choix

    TextView chip(String label, boolean on, Runnable action) {
        TextView t = text(label, 14, on ? onAccent : text, on);
        t.setGravity(Gravity.CENTER);
        t.setMinHeight(dp(42));
        t.setPadding(dp(16), 0, dp(16), 0);
        t.setBackground(ripple(on ? round(accent, 21) : dark ? round(surface2, 21) : outlined(surface, 21, line), 21, text));
        tap(t, label, action);
        t.setSelected(on);
        return t;
    }

    /** Rangée de puces à choix unique, qui défile si elle déborde. */
    View chips(String[] labels, int selected, Pick pick) {
        HorizontalScrollView s = new HorizontalScrollView(a);
        s.setHorizontalScrollBarEnabled(false);
        s.setClipToPadding(false);
        LinearLayout l = horizontal();
        for (int i = 0; i < labels.length; i++) {
            final int index = i;
            LinearLayout.LayoutParams lp = wrap();
            lp.rightMargin = dp(8);
            l.addView(chip(labels[i], i == selected, () -> pick.at(index)), lp);
        }
        s.addView(l);
        if (selected > 0) s.post(() -> {
            View v = l.getChildAt(selected);
            if (v != null) s.scrollTo(Math.max(0, v.getLeft() - dp(40)), 0);
        });
        return s;
    }

    /** Puces à choix unique qui se redessinent seules (dans une fiche). */
    View liveChips(String[] labels, int selected, Pick pick) {
        LinearLayout holder = vertical();
        Pick[] self = new Pick[1];
        self[0] = i -> {
            holder.removeAllViews();
            holder.addView(chips(labels, i, n -> { self[0].at(n); pick.at(n); }));
        };
        self[0].at(selected);
        return holder;
    }

    View segmented(String[] labels, int selected, Pick pick) {
        LinearLayout l = horizontal();
        l.setPadding(dp(4), dp(4), dp(4), dp(4));
        l.setBackground(round(surface2, 16));
        for (int i = 0; i < labels.length; i++) {
            final int index = i;
            boolean on = i == selected;
            TextView t = text(labels[i], 14, on ? text : muted, on);
            t.setGravity(Gravity.CENTER);
            t.setMinHeight(dp(40));
            t.setBackground(ripple(on ? round(dark ? line : surface, 13) : null, 13, text));
            tap(t, labels[i], () -> pick.at(index));
            t.setSelected(on);
            l.addView(t, weight());
        }
        return l;
    }

    View liveSegmented(String[] labels, int selected, Pick pick) {
        LinearLayout holder = vertical();
        Pick[] self = new Pick[1];
        self[0] = i -> {
            holder.removeAllViews();
            holder.addView(segmented(labels, i, n -> { self[0].at(n); pick.at(n); }), fill());
        };
        self[0].at(selected);
        return holder;
    }

    /** Barre d'onglets du bas. */
    void nav(LinearLayout bar, int[] icons, String[] labels, int selected, Pick pick) {
        bar.removeAllViews();
        for (int i = 0; i < icons.length; i++) {
            final int index = i;
            boolean on = i == selected;
            LinearLayout item = vertical();
            item.setGravity(Gravity.CENTER);
            item.setPadding(0, dp(8), 0, dp(8));
            ImageView ic = icon(icons[i], 32, on ? accent : muted);
            ic.setPadding(dp(16), dp(4), dp(16), dp(4));
            ic.setBackground(round(on ? accentSoft : Color.TRANSPARENT, 16));
            item.addView(ic, new LinearLayout.LayoutParams(dp(60), dp(32)));
            TextView t = text(labels[i], 12, on ? text : muted, on);
            t.setPadding(0, dp(3), 0, 0);
            t.setSingleLine(true);
            item.addView(t, wrap());
            item.setBackground(ripple(null, 18, accent));
            tap(item, labels[i], () -> pick.at(index));
            item.setSelected(on);
            bar.addView(item, weight());
        }
    }

    /** Barre de progression, de 0 à 1. */
    View progress(double ratio, int color, int track) {
        float r = (float) Math.max(0, Math.min(1, Double.isNaN(ratio) ? 0 : ratio));
        LinearLayout l = horizontal();
        l.setBackground(round(track, 5));
        View done = new View(a);
        done.setBackground(round(color, 5));
        l.addView(done, new LinearLayout.LayoutParams(0, dp(10), r));
        l.addView(new View(a), new LinearLayout.LayoutParams(0, dp(10), 1 - r));
        return l;
    }

    // ------------------------------------------------------------------ saisie

    /** Ajoute un champ avec son libellé au-dessus et renvoie la zone de saisie. */
    EditText field(LinearLayout parent, String label, String value, int inputType) {
        TextView t = text(label, 13, muted, true);
        t.setPadding(dp(4), dp(12), 0, dp(6));
        parent.addView(t);
        EditText e = new EditText(a);
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        e.setTextColor(text);
        e.setHintTextColor(muted);
        boolean multi = (inputType & InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0;
        e.setSingleLine(!multi);
        // Après setSingleLine, qui rendrait un mot de passe lisible.
        e.setInputType(inputType);
        if (multi) e.setMaxLines(5);
        if (value != null) e.setText(value);
        e.setBackground(outlined(surface2, 15, line));
        e.setPadding(dp(14), dp(13), dp(14), dp(13));
        e.setMinHeight(dp(52));
        e.setContentDescription(null);
        t.setLabelFor(e.getId() == View.NO_ID ? newId(e) : e.getId());
        parent.addView(e, fill());
        return e;
    }

    private static int newId(View v) {
        v.setId(View.generateViewId());
        return v.getId();
    }

    View empty(int icon, String title, String message) {
        LinearLayout c = card();
        c.setGravity(Gravity.CENTER_HORIZONTAL);
        c.setPadding(dp(20), dp(30), dp(20), dp(30));
        c.addView(badge(icon, accent));
        TextView t = text(title, 17, text, true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(12), 0, dp(4));
        c.addView(t);
        TextView m = text(message, 14, muted, false);
        m.setGravity(Gravity.CENTER);
        c.addView(m);
        return c;
    }
}
