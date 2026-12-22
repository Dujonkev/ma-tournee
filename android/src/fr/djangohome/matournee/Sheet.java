package fr.djangohome.matournee;

import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Fiche qui remonte du bas de l'écran : titre, contenu qui défile et boutons toujours visibles. */
final class Sheet {

    final Dialog dialog;
    final LinearLayout body;
    private final Kit k;
    private final LinearLayout footer;

    Sheet(Kit k, String title) { this(k, title, true); }

    Sheet(Kit k, String title, boolean cancelable) {
        this.k = k;
        dialog = new Dialog(k.a, k.dark ? android.R.style.Theme_Material_NoActionBar : android.R.style.Theme_Material_Light_NoActionBar);
        dialog.setCancelable(cancelable);

        FrameLayout root = new FrameLayout(k.a);
        if (cancelable) root.setOnClickListener(v -> dialog.dismiss());

        LinearLayout panel = k.vertical();
        GradientDrawable back = new GradientDrawable();
        back.setColor(k.surface);
        float r = k.dp(28);
        back.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        panel.setBackground(back);
        panel.setClickable(true);

        View handle = new View(k.a);
        handle.setBackground(k.round(k.line, 3));
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(k.dp(40), k.dp(5));
        hp.gravity = Gravity.CENTER_HORIZONTAL;
        hp.topMargin = k.dp(10);
        panel.addView(handle, hp);

        LinearLayout head = k.horizontal();
        head.setPadding(k.dp(20), k.dp(8), k.dp(10), k.dp(4));
        TextView t = k.text(title, 20, k.text, true);
        head.addView(t, Kit.weight());
        if (cancelable) head.addView(k.iconButton(R.drawable.ic_close, "Fermer", k.muted, dialog::dismiss));
        else head.setMinimumHeight(k.dp(52));
        panel.addView(head, Kit.fill());

        ScrollView scroll = new ScrollView(k.a);
        scroll.setVerticalScrollBarEnabled(false);
        body = k.vertical();
        body.setPadding(k.dp(20), 0, k.dp(20), k.dp(12));
        scroll.addView(body);
        // Hauteur naturelle, réduite (avec défilement) quand la fiche dépasse l'écran.
        panel.addView(scroll, new LinearLayout.LayoutParams(Kit.FILL, Kit.WRAP, 1));

        footer = k.horizontal();
        footer.setPadding(k.dp(20), k.dp(6), k.dp(20), k.dp(16));
        footer.setVisibility(View.GONE);
        panel.addView(footer, Kit.fill());

        FrameLayout.LayoutParams pp = new FrameLayout.LayoutParams(Kit.FILL, Kit.WRAP, Gravity.BOTTOM);
        pp.topMargin = k.dp(24);
        root.addView(panel, pp);
        dialog.setContentView(root);

        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(0.55f);
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            w.setWindowAnimations(android.R.style.Animation_InputMethod);
            k.edgeToEdge(w, root);
        }
        // Le panneau descend jusqu'au bord : la marge de la barre système prend sa couleur.
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            root.setOnApplyWindowInsetsListener((v, insets) -> {
                android.graphics.Insets b = insets.getInsets(android.view.WindowInsets.Type.systemBars()
                        | android.view.WindowInsets.Type.displayCutout() | android.view.WindowInsets.Type.ime());
                v.setPadding(b.left, b.top, b.right, 0);
                panel.setPadding(0, 0, 0, b.bottom);
                return android.view.WindowInsets.CONSUMED;
            });
        }
    }

    Sheet footer(View... buttons) {
        footer.removeAllViews();
        footer.setVisibility(View.VISIBLE);
        footer.addView(k.row(buttons), Kit.fill());
        return this;
    }

    /** Ligne d'action : icône, libellé et explication facultative. */
    Sheet option(int icon, String label, String hint, int color, Runnable action) {
        LinearLayout row = k.horizontal();
        row.setPadding(k.dp(6), k.dp(10), k.dp(6), k.dp(10));
        row.setBackground(k.ripple(null, 16, k.text));
        row.addView(k.badge(icon, color));
        LinearLayout col = k.vertical();
        col.setPadding(k.dp(14), 0, 0, 0);
        col.addView(k.text(label, 16, color == k.bad ? k.bad : k.text, true));
        if (hint != null) col.addView(k.text(hint, 13, k.muted, false));
        row.addView(col, Kit.weight());
        k.tap(row, label, () -> { dialog.dismiss(); action.run(); });
        body.addView(row, Kit.fill());
        return this;
    }

    void show() {
        if (!k.a.isFinishing() && !k.a.isDestroyed()) dialog.show();
    }

    static void confirm(Kit k, String title, String message, String action, boolean danger, Runnable then) {
        Sheet s = new Sheet(k, title);
        s.body.addView(k.text(message, 15, k.muted, false));
        s.footer(k.button(0, "Annuler", Kit.TONAL, s.dialog::dismiss),
                k.button(0, action, danger ? Kit.DANGER : Kit.PRIMARY, () -> { s.dialog.dismiss(); then.run(); }));
        s.show();
    }

    static final int TEXT = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES;
    static final int LONG_TEXT = TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE;
    static final int NUMBER = InputType.TYPE_CLASS_NUMBER;
    static final int DECIMAL = InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL;
}
