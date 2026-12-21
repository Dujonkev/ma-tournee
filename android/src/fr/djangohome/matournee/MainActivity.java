package fr.djangohome.matournee;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.provider.ContactsContract;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Ma tournée pour Android : pilote l'intégration Home Assistant « ma_tournee ».
 * Démarrer / terminer une tournée, ajouter un arrêt avec la position du téléphone
 * et des infos (nom, note, pourboire), consulter l'historique et l'exporter.
 */
public class MainActivity extends Activity {

    // Palette sombre proche de Home Assistant, accent orange « scooter ».
    private static final int BG = Color.parseColor("#0B0F14");
    private static final int CARD = Color.parseColor("#161B22");
    private static final int CARD_2 = Color.parseColor("#1F2630");
    private static final int TEXT = Color.parseColor("#E6EDF3");
    private static final int MUTED = Color.parseColor("#8B949E");
    private static final int PRIMARY = Color.parseColor("#FF9F43");
    private static final int ON_PRIMARY = Color.parseColor("#0B0F14");
    private static final int DANGER = Color.parseColor("#EF5350");
    private static final int WARNING = Color.parseColor("#E6A23C");
    private static final int ERROR = Color.parseColor("#EF5350");
    private static final int SUCCESS = Color.parseColor("#4CAF50");

    private static final String DEFAULT_URL = "";
    private static final String URL_HINT = "https://homeassistant.local:8123";
    private static final String DOMAIN = "ma_tournee";
    private static final int REQ_LOCATION = 42;
    private static final int REQ_BACKUP = 43;
    private static final int REQ_RESTORE = 44;
    private static final int REQ_EXPORT_CSV = 45;
    private static final long REFRESH_MS = 30_000;
    private static final int HISTORY_LIMIT = 500;
    private static final Locale FR = Locale.FRANCE;
    private static final String[] KINDS = {"Livraison", "Retrait", "Pause", "Autre"};

    private static final class HttpException extends Exception {
        final int code;

        HttpException(int code, String message) {
            super(message);
            this.code = code;
        }
    }

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private SharedPreferences prefs;
    private LinearLayout content;
    private TextView statusLine;
    private TextView tourTimer;
    private JSONObject data;          // réponse de ma_tournee.get_tours
    private String tab = "tour";      // "tour", "history" ou "clients"
    private ClientBook clients = new ClientBook();
    private String clientQuery = "";
    private String lastSignature = "";
    private String pendingCsvExport;
    private boolean busy = false;
    private boolean resumed = false;
    private Runnable pendingLocationAction;

    // Suivi de la demande de localisation en cours pour annulation propre dans onPause/onDestroy.
    private Runnable activeLocationFallback;
    private CancellationSignal activeLocationCancel;
    private LocationListener activeLocationListener;
    private LocationManager activeLocationManager;

    private ConnectivityManager connectivityManager;
    private ConnectivityManager.NetworkCallback networkCallback;

    // ------------------------------------------------------------------ cycle de vie

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("ma_tournee", MODE_PRIVATE);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);

        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(BG);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout page = vertical();
        page.setPadding(dp(16), dp(20), dp(16), dp(32));
        scroll.addView(page);
        frame.addView(scroll);
        setContentView(frame);

        LinearLayout header = horizontal();
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(text("🛵 Ma tournée", 22, TEXT, true), weight());
        header.addView(iconButton("⟳", v -> {
            flushOfflineQueue(false);
            refresh(true);
        }));
        header.addView(iconButton("⚙", v -> showSettings(false)));
        page.addView(header);

        statusLine = text("", 13, MUTED, false);
        statusLine.setPadding(0, dp(6), 0, dp(6));
        page.addView(statusLine);

        content = vertical();
        page.addView(content);

        loadClients();
        render(true);
        if (url().isEmpty() || token().isEmpty()) showSettings(true);
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        registerNetworkCallback();
        if (!url().isEmpty() && !token().isEmpty()) {
            flushOfflineQueue(false);
            refresh(false);
        }
        ui.postDelayed(autoRefresh, REFRESH_MS);
        ui.post(ticker);
    }

    @Override
    protected void onPause() {
        super.onPause();
        resumed = false;
        ui.removeCallbacks(autoRefresh);
        ui.removeCallbacks(ticker);
        cancelLocationRequest();
        unregisterNetworkCallback();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        cancelLocationRequest();
        unregisterNetworkCallback();
        io.shutdownNow();
    }

    private boolean canShowUi() {
        return !isFinishing() && !isDestroyed();
    }

    private void safeShow(AlertDialog dialog) {
        if (canShowUi()) dialog.show();
    }

    private void registerNetworkCallback() {
        try {
            connectivityManager = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            if (connectivityManager == null || networkCallback != null) return;
            networkCallback = new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(Network network) {
                    ui.post(() -> {
                        if (resumed && !url().isEmpty() && !token().isEmpty() && OfflineQueue.size(prefs) > 0) {
                            flushOfflineQueue(true);
                        }
                    });
                }
            };
            connectivityManager.registerDefaultNetworkCallback(networkCallback);
        } catch (Exception ignored) { }
    }

    private void unregisterNetworkCallback() {
        if (connectivityManager != null && networkCallback != null) {
            try {
                connectivityManager.unregisterNetworkCallback(networkCallback);
            } catch (Exception ignored) { }
            networkCallback = null;
        }
    }

    private final Runnable autoRefresh = new Runnable() {
        @Override public void run() {
            if (!resumed) return;
            if (!busy && !url().isEmpty() && !token().isEmpty()) {
                if (OfflineQueue.size(prefs) > 0) flushOfflineQueue(false);
                refresh(false);
            }
            ui.postDelayed(this, REFRESH_MS);
        }
    };

    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            if (!resumed) return;
            JSONObject cur = current();
            if (tourTimer != null && cur != null) tourTimer.setText(elapsed(cur.optString("start")));
            ui.postDelayed(this, 1000);
        }
    };

    // ------------------------------------------------------------------ réseau

    private String url() {
        String u = prefs.getString("url", DEFAULT_URL).trim();
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        return u;
    }

    private String token() { return SecureStore.getString(prefs, "token").trim(); }

    private String entryId() { return prefs.getString("entry_id", "").trim(); }

    private String http(String method, String path, JSONObject body) throws Exception {
        String baseUrl = url();
        if (baseUrl.isEmpty()) {
            throw new HttpException(0, "Adresse de Home Assistant non configurée.");
        }
        HttpURLConnection c = (HttpURLConnection) new URL(baseUrl + path).openConnection();
        c.setRequestMethod(method);
        c.setConnectTimeout(10_000);
        c.setReadTimeout(30_000);
        c.setRequestProperty("Authorization", "Bearer " + token());
        c.setRequestProperty("Content-Type", "application/json");
        if (body != null) {
            c.setDoOutput(true);
            try (OutputStream os = c.getOutputStream()) {
                os.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }
        }
        int code = c.getResponseCode();
        InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
        String response = read(in);
        c.disconnect();
        if (code == 401) throw new HttpException(code, "Jeton refusé par Home Assistant. Vérifie-le dans les réglages.");
        if (code == 400 && response.contains("not found")) {
            throw new HttpException(code, "Action introuvable : mets à jour l'intégration Ma tournée (1.3.0 ou plus).");
        }
        if (code >= 400) {
            String message = response;
            try { message = new JSONObject(response).optString("message", response); } catch (Exception ignored) { }
            throw new HttpException(code, message.isEmpty() ? "Erreur HTTP " + code : message);
        }
        return response;
    }

    private static String read(InputStream in) throws Exception {
        if (in == null) return "";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        in.close();
        return out.toString("UTF-8");
    }

    /** Appelle une action ma_tournee et renvoie sa réponse (service_response). */
    private JSONObject action(String service, JSONObject body, boolean withResponse) throws Exception {
        JSONObject payload = body == null ? new JSONObject() : new JSONObject(body.toString());
        if (!entryId().isEmpty()) payload.put("config_entry_id", entryId());
        String path = "/api/services/" + DOMAIN + "/" + service + (withResponse ? "?return_response" : "");
        String raw = http("POST", path, payload);
        if (!withResponse) return null;
        JSONObject r = new JSONObject(raw);
        return r.optJSONObject("service_response");
    }

    private static boolean isTransientFailure(Exception e) {
        if (e instanceof HttpException) {
            int code = ((HttpException) e).code;
            return code >= 500;
        }
        return true;
    }

    private void flushOfflineQueue(boolean refreshAfter) {
        if (url().isEmpty() || token().isEmpty()) return;
        io.execute(() -> {
            int sentCount = 0;
            while (true) {
                JSONObject item = OfflineQueue.peek(prefs);
                if (item == null) break;
                String service = item.optString("service");
                JSONObject body = item.optJSONObject("body");
                try {
                    action(service, body, false);
                    OfflineQueue.pop(prefs);
                    sentCount++;
                } catch (Exception e) {
                    if (!isTransientFailure(e) && (!(e instanceof HttpException) || ((HttpException) e).code != 401)) {
                        // Action définitivement invalide : on l'écarte pour ne pas bloquer la file.
                        OfflineQueue.pop(prefs);
                        continue;
                    }
                    break;
                }
            }
            if (sentCount > 0) {
                final int synced = sentCount;
                ui.post(() -> {
                    if (!canShowUi()) return;
                    toast(synced + " action(s) hors ligne synchronisée(s)");
                    if (refreshAfter) refresh(false);
                });
            }
        });
    }

    private void refresh(boolean manual) {
        if (url().isEmpty() || token().isEmpty()) return;
        if (manual) setStatus("Actualisation…", MUTED);
        io.execute(() -> {
            try {
                JSONObject body = new JSONObject().put("limit", HISTORY_LIMIT);
                JSONObject got = action("get_tours", body, true);
                int pending = OfflineQueue.size(prefs);
                ui.post(() -> {
                    if (!canShowUi()) return;
                    data = got;
                    String status = "À jour · " + ZonedDateTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss"));
                    if (pending > 0) {
                        setStatus(status + " · " + pending + " en attente", WARNING);
                    } else {
                        setStatus(status, MUTED);
                    }
                    render(manual);
                });
            } catch (Exception e) {
                int pending = OfflineQueue.size(prefs);
                ui.post(() -> {
                    if (!canShowUi()) return;
                    String extra = pending > 0 ? " (" + pending + " action(s) en attente)" : "";
                    setStatus("Connexion impossible : " + e.getMessage() + extra, pending > 0 ? WARNING : ERROR);
                });
            }
        });
    }

    private void send(String service, JSONObject body, String success) {
        send(service, body, success, null);
    }

    private void send(String service, JSONObject body, String success, Runnable onSuccess) {
        busy = true;
        setStatus("Envoi…", MUTED);
        io.execute(() -> {
            try {
                action(service, body, false);
                ui.post(() -> {
                    busy = false;
                    if (!canShowUi()) return;
                    if (onSuccess != null) onSuccess.run();
                    toast(success);
                    refresh(false);
                });
            } catch (Exception e) {
                if (OfflineQueue.isQueueable(service) && isTransientFailure(e)) {
                    int queued = OfflineQueue.enqueue(prefs, service, body);
                    ui.post(() -> {
                        busy = false;
                        if (!canShowUi()) return;
                        if (onSuccess != null) onSuccess.run();
                        setStatus("Hors ligne · " + queued + " action(s) en file d'attente", WARNING);
                        toast("Hors ligne : action mise en file d'attente (" + queued + ")");
                    });
                } else {
                    ui.post(() -> {
                        busy = false;
                        if (!canShowUi()) return;
                        setStatus(e.getMessage(), ERROR);
                        toast(e.getMessage());
                    });
                }
            }
        });
    }

    // ------------------------------------------------------------------ commandes

    private void startTour() {
        withLocation(loc -> {
            try {
                JSONObject body = new JSONObject();
                if (loc != null) body.put("latitude", loc.getLatitude()).put("longitude", loc.getLongitude());
                send("start_tour", body, "▶ Tournée démarrée");
            } catch (Exception e) { toast(e.getMessage()); }
        });
    }

    private void endTour() {
        JSONObject cur = current();
        String summary = cur == null ? "" : "\n\n" + km(cur.optDouble("distance_km")) + " · "
                + cur.optInt("stops") + " arrêt(s) · " + elapsed(cur.optString("start"));
        safeShow(new AlertDialog.Builder(this)
                .setTitle("Terminer la tournée ?")
                .setMessage("Elle sera rangée dans l'historique." + summary)
                .setPositiveButton("Terminer", (d, w) -> send("end_tour", new JSONObject(), "■ Tournée terminée"))
                .setNegativeButton("Annuler", null)
                .create());
    }

    private void addStop() {
        withLocation(this::stopDialog);
    }

    private void stopDialog(Location loc) {
        if (!canShowUi()) return;
        LinearLayout box = vertical();
        box.setPadding(dp(20), dp(8), dp(20), 0);

        TextView where = text(loc != null
                ? String.format(FR, "📍 Position du téléphone (± %d m)", Math.round(loc.getAccuracy()))
                : "📍 Téléphone non localisé : la position du traceur sera utilisée", 13, MUTED, false);
        where.setPadding(0, 0, 0, dp(8));
        box.addView(where);

        String[] kind = {KINDS[0]};
        LinearLayout kinds = horizontal();
        Button[] kindButtons = new Button[KINDS.length];
        for (int i = 0; i < KINDS.length; i++) {
            final String k = KINDS[i];
            Button b = pill(k, i == 0);
            kindButtons[i] = b;
            b.setOnClickListener(v -> {
                kind[0] = k;
                for (Button other : kindButtons) {
                    boolean sel = other.getText().toString().equals(k);
                    other.setTextColor(sel ? ON_PRIMARY : TEXT);
                    other.setBackground(round(sel ? PRIMARY : CARD_2, 22));
                }
            });
            LinearLayout.LayoutParams lp = wrap();
            lp.setMargins(0, 0, dp(6), dp(6));
            kinds.addView(b, lp);
        }
        android.widget.HorizontalScrollView kindScroll = new android.widget.HorizontalScrollView(this);
        kindScroll.addView(kinds);
        box.addView(kindScroll);

        EditText name = input("Nom, client ou n° de commande");
        name.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        // Client du carnet (facultatif) : son pourboire s'ajoute à son historique sur le téléphone.
        String[] clientId = {null};
        TextView clientInfo = text("", 13, PRIMARY, false);
        clientInfo.setVisibility(View.GONE);
        Button pick = bigButton("👤  Choisir un client", CARD_2, TEXT);
        pick.setOnClickListener(v -> pickClient(c -> {
            clientId[0] = c.optString("id");
            name.setText(c.optString("name"));
            pick.setText("👤  " + c.optString("name"));
            String info = clientInfo(c);
            clientInfo.setText(info);
            clientInfo.setVisibility(info.isEmpty() ? View.GONE : View.VISIBLE);
        }));
        box.addView(pick, matchWrap());
        box.addView(clientInfo);
        EditText note = input("Note : remarque, commande…");
        note.setSingleLine(false);
        note.setMinLines(2);
        note.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        EditText tip = input("Pourboire");
        tip.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        box.addView(name);
        box.addView(note);
        box.addView(tip);

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Ajouter un arrêt")
                .setView(box)
                .setPositiveButton("Enregistrer", null)
                .setNegativeButton("Annuler", null)
                .create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            try {
                JSONObject body = new JSONObject();
                if (loc != null) {
                    body.put("latitude", loc.getLatitude())
                        .put("longitude", loc.getLongitude())
                        .put("gps_accuracy", Math.round(loc.getAccuracy()));
                }
                body.put("kind", kind[0]);
                String n = name.getText().toString().trim();
                String t = note.getText().toString().trim();
                String p = tip.getText().toString().trim().replace(',', '.');
                if (!n.isEmpty()) body.put("name", n);
                if (!t.isEmpty()) body.put("note", t);
                double given = 0;
                if (!p.isEmpty()) {
                    double value;
                    try { value = Double.parseDouble(p); } catch (NumberFormatException e) { tip.setError("Nombre invalide"); return; }
                    if (value < 0) { tip.setError("Positif"); return; }
                    body.put("tip", value);
                    given = value;
                }
                dialog.dismiss();
                final double tipValue = given;
                final String when = OffsetDateTime.now().toString();
                send("add_stop", body, "＋ Arrêt enregistré", clientId[0] == null ? null : () -> {
                    try { clients.addVisit(clientId[0], when, tipValue); } catch (Exception e) { toast(e.getMessage()); }
                    saveClients();
                });
            } catch (Exception e) { toast(e.getMessage()); }
        }));
        safeShow(dialog);
    }

    // ------------------------------------------------------------------ affichage

    private JSONObject current() {
        return data == null ? null : data.optJSONObject("current");
    }

    private String signature() {
        return tab + "|" + (data == null ? "" : data.toString().hashCode()) + "|" + LocalDate.now();
    }

    private void render(boolean force) {
        String sig = signature();
        // L'onglet Clients ne dépend pas de Home Assistant : ne pas couper une recherche en cours.
        if (!force && (sig.equals(lastSignature) || "clients".equals(tab))) return;
        lastSignature = sig;
        content.removeAllViews();
        tourTimer = null;

        LinearLayout tabs = horizontal();
        Button t1 = pill("Tournée", "tour".equals(tab));
        Button t2 = pill("Historique" + (data == null ? "" : " (" + data.optInt("history_total") + ")"), "history".equals(tab));
        Button t3 = pill("Clients (" + clients.size() + ")", "clients".equals(tab));
        t3.setOnClickListener(v -> { tab = "clients"; render(true); });
        t1.setOnClickListener(v -> { tab = "tour"; render(true); });
        t2.setOnClickListener(v -> { tab = "history"; render(true); });
        LinearLayout.LayoutParams lp = wrap();
        lp.setMargins(0, 0, dp(8), 0);
        tabs.addView(t1, lp);
        tabs.addView(t2, lp);
        tabs.addView(t3, wrap());
        android.widget.HorizontalScrollView tabScroll = new android.widget.HorizontalScrollView(this);
        tabScroll.setHorizontalScrollBarEnabled(false);
        tabScroll.addView(tabs);
        content.addView(tabScroll);
        space(12);

        if ("clients".equals(tab)) renderClients();
        else if (data == null) content.addView(text("En attente de Home Assistant…", 14, MUTED, false));
        else if ("history".equals(tab)) renderHistory();
        else renderTour();
    }

    private void renderTour() {
        JSONObject cur = current();
        LinearLayout card = card();
        if (cur != null) {
            LinearLayout top = horizontal();
            top.setGravity(Gravity.CENTER_VERTICAL);
            top.addView(text(data.optBoolean("manual") ? "🟠 Tournée en cours" : "🟠 Tournée en cours (GPS)", 16, TEXT, true), weight());
            tourTimer = text(elapsed(cur.optString("start")), 22, PRIMARY, true);
            top.addView(tourTimer);
            card.addView(top);
            card.addView(text("Depuis " + time(cur.optString("start")), 13, MUTED, false));
            space(card, 10);
            LinearLayout row = horizontal();
            row.addView(stat(km(cur.optDouble("distance_km")), "parcourus"), weight());
            row.addView(gap());
            row.addView(stat(String.valueOf(cur.optInt("stops")), "arrêts"), weight());
            row.addView(gap());
            row.addView(stat(euros(cur.optDouble("tips")), "pourboires"), weight());
            card.addView(row);
            space(card, 12);
            Button add = bigButton("＋  Ajouter un arrêt", PRIMARY, ON_PRIMARY);
            add.setOnClickListener(v -> addStop());
            card.addView(add, matchWrap());
            space(card, 8);
            Button end = bigButton("■  Terminer la tournée", CARD_2, DANGER);
            end.setOnClickListener(v -> endTour());
            card.addView(end, matchWrap());
        } else {
            card.addView(text("Pas de tournée en cours", 16, TEXT, true));
            card.addView(text("Démarre-la ici, ou laisse le GPS du scooter la détecter.", 13, MUTED, false));
            space(card, 12);
            Button start = bigButton("▶  Démarrer une tournée", PRIMARY, ON_PRIMARY);
            start.setOnClickListener(v -> startTour());
            card.addView(start, matchWrap());
            space(card, 8);
            Button add = bigButton("＋  Ajouter un arrêt (démarre la tournée)", CARD_2, TEXT);
            add.setOnClickListener(v -> addStop());
            card.addView(add, matchWrap());
        }
        content.addView(card);

        if (cur != null) {
            JSONArray stops = cur.optJSONArray("deliveries");
            if (stops != null && stops.length() > 0) {
                space(16);
                content.addView(sectionTitle("Arrêts de la tournée"));
                LinearLayout list = card();
                for (int i = stops.length() - 1; i >= 0; i--) {
                    list.addView(stopRow(stops.optJSONObject(i), i > 0));
                }
                content.addView(list);
            }
        }

        space(16);
        content.addView(sectionTitle("Aujourd'hui"));
        content.addView(totalsRow(data.optJSONObject("today"), false));
        space(16);
        content.addView(sectionTitle("Cette semaine"));
        content.addView(totalsRow(data.optJSONObject("week"), true));
        JSONObject month = data.optJSONObject("month");  // Ma tournée 1.5.0 ou plus
        if (month != null) {
            space(16);
            content.addView(sectionTitle("Ce mois-ci"));
            content.addView(totalsRow(month, true));
            space(8);
            LinearLayout tips = horizontal();
            tips.addView(stat(euros(month.optDouble("tips")), "pourboires du mois"), weight());
            content.addView(tips);
        }
    }

    private View totalsRow(JSONObject t, boolean hours) {
        if (t == null) t = new JSONObject();
        LinearLayout row = horizontal();
        row.addView(stat(km(t.optDouble("distance_km")), "en tournée"), weight());
        row.addView(gap());
        double minutes = t.optDouble("minutes", 0);
        row.addView(stat(hours ? String.format(FR, "%.1f h", minutes / 60) : duration((long) (minutes * 60)), "dehors"), weight());
        row.addView(gap());
        row.addView(stat(String.valueOf(t.optInt("stops")), "arrêts"), weight());
        row.addView(gap());
        row.addView(stat(String.valueOf(t.optInt("tours")), "tournées"), weight());
        return row;
    }

    private void renderHistory() {
        JSONArray history = data.optJSONArray("history");
        if (history == null || history.length() == 0) {
            LinearLayout empty = card();
            empty.addView(text("Aucune tournée terminée pour l'instant.", 14, MUTED, false));
            content.addView(empty);
            return;
        }

        // Résumé de tout l'historique chargé.
        double totalKm = 0, totalTips = 0, totalMin = 0;
        int totalStops = 0;
        for (int i = 0; i < history.length(); i++) {
            JSONObject t = history.optJSONObject(i);
            totalKm += t.optDouble("distance_km", 0);
            totalTips += t.optDouble("tips", 0);
            totalMin += t.optDouble("duration_min", 0);
            totalStops += t.optInt("stops");
        }
        LinearLayout sum = horizontal();
        sum.addView(stat(km(totalKm), history.length() + " tournées"), weight());
        sum.addView(gap());
        sum.addView(stat(String.valueOf(totalStops), "arrêts"), weight());
        sum.addView(gap());
        sum.addView(stat(String.format(FR, "%.0f h", totalMin / 60), "dehors"), weight());
        sum.addView(gap());
        sum.addView(stat(euros(totalTips), "pourboires"), weight());
        content.addView(sum);
        space(10);
        Button export = bigButton("⇪  Exporter toutes les données (CSV)", CARD_2, TEXT);
        export.setOnClickListener(v -> exportCsv(history));
        content.addView(export, matchWrap());
        space(16);

        LocalDate day = null;
        LinearLayout group = null;
        for (int i = 0; i < history.length(); i++) {
            JSONObject t = history.optJSONObject(i);
            LocalDate d = localDate(t.optString("start"));
            if (group == null || d == null || !d.equals(day)) {
                day = d;
                content.addView(sectionTitle(d == null ? "?" : capitalize(d.format(DateTimeFormatter.ofPattern("EEEE d MMMM yyyy", FR)))));
                group = card();
                content.addView(group);
                space(12);
            } else {
                group.addView(divider());
            }
            group.addView(tourRow(t));
        }
    }

    private View tourRow(JSONObject t) {
        LinearLayout row = vertical();
        row.setPadding(0, dp(8), 0, dp(8));
        LinearLayout top = horizontal();
        String hours = time(t.optString("start")) + " → " + (t.isNull("end") ? "…" : time(t.optString("end")));
        top.addView(text(hours, 15, TEXT, true), weight());
        top.addView(text(km(t.optDouble("distance_km")), 15, PRIMARY, true));
        row.addView(top);
        String line = duration((long) (t.optDouble("duration_min", 0) * 60)) + " · " + t.optInt("stops") + " arrêt(s)";
        if (t.optDouble("tips", 0) > 0) line += " · " + euros(t.optDouble("tips")) + " de pourboires";
        if (t.optBoolean("manual")) line += " · manuelle";
        row.addView(text(line, 13, MUTED, false));
        row.setClickable(true);
        row.setOnClickListener(v -> tourDetail(t));
        return row;
    }

    private void tourDetail(JSONObject t) {
        LinearLayout box = vertical();
        box.setPadding(dp(20), dp(8), dp(20), dp(8));
        box.addView(text(dateTime(t.optString("start")) + (t.isNull("end") ? "" : " → " + time(t.optString("end"))), 14, TEXT, true));
        space(box, 8);
        LinearLayout row = horizontal();
        row.addView(stat(km(t.optDouble("distance_km")), "parcourus"), weight());
        row.addView(gap());
        row.addView(stat(duration((long) (t.optDouble("duration_min", 0) * 60)), "durée"), weight());
        box.addView(row);
        space(box, 6);
        LinearLayout row2 = horizontal();
        row2.addView(stat(String.valueOf(t.optInt("stops")), "arrêts"), weight());
        row2.addView(gap());
        row2.addView(stat(euros(t.optDouble("tips")), "pourboires"), weight());
        box.addView(row2);

        JSONArray stops = t.optJSONArray("deliveries");
        space(box, 12);
        if (stops == null || stops.length() == 0) {
            box.addView(text(t.optInt("stops") > 0
                    ? "Arrêts détectés par le GPS (sans détail saisi)."
                    : "Aucun arrêt saisi.", 13, MUTED, false));
        } else {
            box.addView(text("Arrêts saisis", 15, TEXT, true));
            for (int i = 0; i < stops.length(); i++) box.addView(stopRow(stops.optJSONObject(i), i > 0));
            int auto = t.optInt("stops") - stops.length();
            if (auto > 0) box.addView(text("+ " + auto + " arrêt(s) détecté(s) par le GPS", 12, MUTED, false));
        }
        if (!t.isNull("start_lat") && !t.isNull("start_lon")) {
            space(box, 10);
            Button map = bigButton("🗺  Point de départ sur la carte", CARD_2, TEXT);
            map.setOnClickListener(v -> openMap(t.optDouble("start_lat"), t.optDouble("start_lon"), "Départ"));
            box.addView(map, matchWrap());
        }
        ScrollView scroll = new ScrollView(this);
        scroll.addView(box);
        safeShow(new AlertDialog.Builder(this).setTitle("Tournée").setView(scroll).setPositiveButton("Fermer", null).create());
    }

    private View stopRow(JSONObject s, boolean divider) {
        LinearLayout wrapper = vertical();
        if (divider) wrapper.addView(divider());
        LinearLayout row = horizontal();
        row.setPadding(0, dp(8), 0, dp(8));
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout left = vertical();
        String title = time(s.optString("time")) + "  " + kindIcon(s.optString("kind")) + " "
                + (s.optString("name").isEmpty() ? s.optString("kind", "Arrêt") : s.optString("name"));
        left.addView(text(title, 14, TEXT, true));
        if (!s.optString("note").isEmpty()) left.addView(text(s.optString("note"), 13, MUTED, false));
        if (s.optDouble("tip", 0) > 0) left.addView(text("Pourboire : " + euros(s.optDouble("tip")), 13, SUCCESS, false));
        row.addView(left, weight());
        if (!s.isNull("latitude") && s.has("latitude")) {
            TextView map = iconButton("🗺", v -> openMap(s.optDouble("latitude"), s.optDouble("longitude"),
                    s.optString("name", s.optString("kind", "Arrêt"))));
            row.addView(map);
        }
        wrapper.addView(row);
        return wrapper;
    }

    private void openMap(double lat, double lon, String label) {
        String q = String.format(Locale.ROOT, "%.6f,%.6f", lat, lon);
        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse("geo:" + q + "?q=" + q + "(" + Uri.encode(label) + ")"));
        try { startActivity(i); } catch (Exception e) {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.openstreetmap.org/?mlat=" + lat + "&mlon=" + lon + "#map=18/" + lat + "/" + lon)));
        }
    }

    private void exportCsv(JSONArray history) {
        final String snapshot = history.toString();
        io.execute(() -> {
            try {
                JSONArray copy = new JSONArray(snapshot);
                StringBuilder csv = new StringBuilder();
                csv.append("tournee;debut;fin;duree_min;distance_km;arrets;pourboires;manuelle;arret_heure;arret_type;arret_nom;arret_note;arret_pourboire;latitude;longitude\n");
                for (int i = copy.length() - 1; i >= 0; i--) {
                    JSONObject t = copy.optJSONObject(i);
                    String head = (copy.length() - i) + ";" + cell(t.optString("start")) + ";" + cell(t.optString("end")) + ";"
                            + t.optDouble("duration_min", 0) + ";" + t.optDouble("distance_km", 0) + ";" + t.optInt("stops") + ";"
                            + t.optDouble("tips", 0) + ";" + (t.optBoolean("manual") ? "oui" : "non");
                    JSONArray stops = t.optJSONArray("deliveries");
                    if (stops == null || stops.length() == 0) {
                        csv.append(head).append(";;;;;;;\n");
                        continue;
                    }
                    for (int j = 0; j < stops.length(); j++) {
                        JSONObject s = stops.optJSONObject(j);
                        csv.append(head).append(';').append(cell(s.optString("time"))).append(';').append(cell(s.optString("kind")))
                           .append(';').append(cell(s.optString("name"))).append(';').append(cell(s.optString("note")))
                           .append(';').append(s.has("tip") ? s.optDouble("tip") : "")
                           .append(';').append(s.isNull("latitude") ? "" : s.optString("latitude"))
                           .append(';').append(s.isNull("longitude") ? "" : s.optString("longitude")).append('\n');
                    }
                }
                final String built = csv.toString();
                ui.post(() -> {
                    if (!canShowUi()) return;
                    pendingCsvExport = built;
                    document(Intent.ACTION_CREATE_DOCUMENT, REQ_EXPORT_CSV);
                });
            } catch (Exception e) {
                ui.post(() -> {
                    if (canShowUi()) toast("Export CSV impossible : " + e.getMessage());
                });
            }
        });
    }

    private static String cell(String v) {
        if (v == null) return "";
        boolean formulaLead = !v.isEmpty() && ("=+-@\t\r".indexOf(v.charAt(0)) >= 0);
        String s = v.replace("\r", " ").replace("\n", " ");
        if (formulaLead || (!s.isEmpty() && "=+-@\t\r".indexOf(s.charAt(0)) >= 0)) {
            s = "'" + s;
        }
        return s.contains(";") || s.contains("\"") ? "\"" + s.replace("\"", "\"\"") + "\"" : s;
    }

    // ------------------------------------------------------------------ clients

    private interface ClientCallback { void done(JSONObject client); }

    private void loadClients() {
        String saved = SecureStore.getString(prefs, "clients");
        if (saved.isEmpty()) return;
        try { clients = ClientBook.parse(saved); } catch (Exception e) {
            // Ne jamais écraser un carnet illisible : on en garde une copie chiffrée.
            try { SecureStore.putString(prefs, "clients_illisible", saved); } catch (Exception ignored) { }
            toast("Carnet de clients illisible : une copie est conservée");
        }
    }

    private void saveClients() {
        try { SecureStore.putString(prefs, "clients", clients.toJson()); }
        catch (Exception e) { toast("Clients non enregistrés : " + e.getMessage()); }
        if ("clients".equals(tab)) render(true);
    }

    private static String clientInfo(JSONObject c) {
        StringBuilder sb = new StringBuilder();
        if (!c.optString("address").isEmpty()) sb.append("📍 ").append(c.optString("address"));
        if (!c.optString("codes").isEmpty()) sb.append(sb.length() > 0 ? "\n" : "").append("🔑 ").append(c.optString("codes"));
        if (!c.optString("note").isEmpty()) sb.append(sb.length() > 0 ? "\n" : "").append("📝 ").append(c.optString("note"));
        return sb.toString();
    }

    private void renderClients() {
        Button add = bigButton("＋  Nouveau client", PRIMARY, ON_PRIMARY);
        add.setOnClickListener(v -> editClient(null, null));
        content.addView(add, matchWrap());
        space(8);
        EditText search = input("Rechercher un nom, une adresse, un numéro…");
        search.setSingleLine(true);
        search.setText(clientQuery);
        content.addView(search);
        LinearLayout list = card();
        fillClients(list, c -> clientDetail(c.optString("id")));
        onTextChange(search, q -> {
            clientQuery = q;
            fillClients(list, c -> clientDetail(c.optString("id")));
        });
        content.addView(list);
        space(12);
        LinearLayout row = horizontal();
        Button backup = bigButton("⇪  Sauvegarder", CARD_2, TEXT);
        backup.setOnClickListener(v -> safeShow(new AlertDialog.Builder(this)
                .setTitle("Sauvegarder les clients ?")
                .setMessage("Le fichier exporté n'est pas chiffré : il contient les coordonnées et les codes d'immeuble. Range-le dans un endroit privé.")
                .setPositiveButton("Choisir où", (d, w) -> document(Intent.ACTION_CREATE_DOCUMENT, REQ_BACKUP))
                .setNegativeButton("Annuler", null).create()));
        Button restore = bigButton("⇩  Restaurer", CARD_2, TEXT);
        restore.setOnClickListener(v -> document(Intent.ACTION_OPEN_DOCUMENT, REQ_RESTORE));
        row.addView(backup, weight());
        row.addView(gap());
        row.addView(restore, weight());
        content.addView(row);
        space(8);
        content.addView(text("Le carnet reste chiffré sur ce téléphone. Il est effacé si tu désinstalles l'appli : pense à le sauvegarder.", 12, MUTED, false));
    }

    private void fillClients(LinearLayout list, ClientCallback onClick) {
        list.removeAllViews();
        List<JSONObject> found = clients.search(clientQuery);
        if (found.isEmpty()) {
            list.addView(text(clients.size() == 0 ? "Aucun client enregistré pour l'instant." : "Aucun client trouvé.", 14, MUTED, false));
            return;
        }
        for (int i = 0; i < found.size(); i++) {
            JSONObject c = found.get(i);
            if (i > 0) list.addView(divider());
            LinearLayout row = vertical();
            row.setPadding(0, dp(10), 0, dp(10));
            row.addView(text(c.optString("name"), 15, TEXT, true));
            if (!c.optString("address").isEmpty()) row.addView(text(c.optString("address"), 13, MUTED, false));
            int visits = c.optJSONArray("visits").length();
            if (visits > 0) row.addView(text(visits + " livraison(s) · " + euros(ClientBook.tips(c)) + " de pourboires", 13, SUCCESS, false));
            row.setClickable(true);
            row.setOnClickListener(v -> onClick.done(c));
            list.addView(row);
        }
    }

    private interface TextCallback { void done(String value); }

    private void onTextChange(EditText field, TextCallback cb) {
        field.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(Editable s) { cb.done(s.toString()); }
        });
    }

    /** Choix d'un client du carnet pour un arrêt, ou création d'un nouveau. */
    private void pickClient(ClientCallback cb) {
        clientQuery = "";
        LinearLayout box = vertical();
        box.setPadding(dp(20), dp(8), dp(20), 0);
        EditText search = input("Rechercher…");
        search.setSingleLine(true);
        LinearLayout list = vertical();
        box.addView(search);
        box.addView(list);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(box);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Choisir un client")
                .setView(scroll)
                .setPositiveButton("＋ Nouveau", (d, w) -> editClient(null, cb))
                .setNegativeButton("Annuler", null)
                .create();
        ClientCallback chosen = c -> { dialog.dismiss(); cb.done(c); };
        fillClients(list, chosen);
        onTextChange(search, q -> { clientQuery = q; fillClients(list, chosen); });
        dialog.setOnDismissListener(d -> clientQuery = "");
        safeShow(dialog);
    }

    private void editClient(JSONObject client, ClientCallback onSaved) {
        LinearLayout box = vertical();
        box.setPadding(dp(20), dp(8), dp(20), 0);
        int caps = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS;
        String[] hints = {"Nom", "Téléphone", "Adresse", "Codes : portail, immeuble, interphone, étage", "Note"};
        int[] types = {caps, InputType.TYPE_CLASS_PHONE, caps | InputType.TYPE_TEXT_VARIATION_POSTAL_ADDRESS,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES};
        EditText[] fields = new EditText[hints.length];
        for (int i = 0; i < hints.length; i++) {
            fields[i] = input(hints[i]);
            fields[i].setInputType(types[i]);
            if (client != null) fields[i].setText(client.optString(ClientBook.FIELDS[i]));
            box.addView(fields[i]);
        }
        box.addView(text("Ces infos restent chiffrées sur ce téléphone. Demande l'accord du client avant de les noter.", 12, MUTED, false));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(box);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(client == null ? "Nouveau client" : "Modifier le client")
                .setView(scroll)
                .setPositiveButton("Enregistrer", null)
                .setNegativeButton("Annuler", null)
                .create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (fields[0].getText().toString().trim().isEmpty()) { fields[0].setError("Obligatoire"); return; }
            try {
                JSONObject values = new JSONObject();
                if (client != null) values.put("id", client.optString("id"));
                for (int i = 0; i < fields.length; i++) values.put(ClientBook.FIELDS[i], fields[i].getText().toString());
                JSONObject saved = clients.save(values);
                saveClients();
                dialog.dismiss();
                if (onSaved != null) onSaved.done(saved);
                else clientDetail(saved.optString("id"));
            } catch (Exception e) { toast(e.getMessage()); }
        }));
        safeShow(dialog);
    }

    private void clientDetail(String id) {
        JSONObject c = clients.find(id);
        if (c == null) return;
        LinearLayout box = vertical();
        box.setPadding(dp(20), dp(8), dp(20), dp(8));
        if (!c.optString("phone").isEmpty()) box.addView(text("📞 " + c.optString("phone"), 15, TEXT, false));
        String info = clientInfo(c);
        if (!info.isEmpty()) box.addView(text(info, 15, TEXT, false));
        space(box, 10);

        LinearLayout actions = horizontal();
        if (!c.optString("phone").isEmpty()) {
            Button call = bigButton("📞 Appeler", CARD_2, TEXT);
            call.setOnClickListener(v -> open(new Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", c.optString("phone"), null)), "Aucune appli de téléphone"));
            actions.addView(call, weight());
        }
        if (!c.optString("address").isEmpty()) {
            if (actions.getChildCount() > 0) actions.addView(gap());
            Button go = bigButton("🗺 Itinéraire", CARD_2, TEXT);
            go.setOnClickListener(v -> open(new Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(c.optString("address")))), "Aucune appli de cartes"));
            actions.addView(go, weight());
        }
        box.addView(actions);
        space(box, 8);
        Button contact = bigButton("👤  Enregistrer dans mes contacts", PRIMARY, ON_PRIMARY);
        contact.setOnClickListener(v -> addToContacts(c));
        box.addView(contact, matchWrap());
        space(box, 12);

        JSONArray visits = c.optJSONArray("visits");
        LinearLayout row = horizontal();
        row.addView(stat(String.valueOf(visits.length()), "livraisons"), weight());
        row.addView(gap());
        row.addView(stat(euros(ClientBook.tips(c)), "pourboires"), weight());
        box.addView(row);
        for (int i = visits.length() - 1; i >= 0; i--) {
            JSONObject visit = visits.optJSONObject(i);
            double tip = visit.optDouble("tip", 0);
            box.addView(text(visitDate(visit) + "   " + (tip > 0 ? euros(tip) : "sans pourboire"), 14, tip > 0 ? SUCCESS : MUTED, false));
        }
        ScrollView scroll = new ScrollView(this);
        scroll.addView(box);
        safeShow(new AlertDialog.Builder(this).setTitle(c.optString("name")).setView(scroll)
                .setPositiveButton("Fermer", null)
                .setNeutralButton("Supprimer", (d, w) -> safeShow(new AlertDialog.Builder(this)
                        .setTitle("Supprimer " + c.optString("name") + " ?")
                        .setMessage("Ses infos et son historique seront effacés de l'appli. Un contact déjà enregistré dans le téléphone n'est pas touché.")
                        .setPositiveButton("Supprimer", (d2, w2) -> { clients.remove(id); saveClients(); })
                        .setNegativeButton("Annuler", null).create()))
                .setNegativeButton("Modifier", (d, w) -> editClient(c, null))
                .create());
    }

    private static String visitDate(JSONObject visit) {
        OffsetDateTime t = parseDateTime(visit.optString("time"));
        return t == null ? "—" : t.atZoneSameInstant(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm", FR));
    }

    /** Ouvre la fiche « nouveau contact » préremplie : aucune permission d'accès aux contacts. */
    private void addToContacts(JSONObject c) {
        LinearLayout box = vertical();
        box.setPadding(dp(20), dp(8), dp(20), 0);
        box.addView(text("Le nom, le téléphone et l'adresse seront préremplis. Il te restera à valider dans l'appli Contacts.", 14, TEXT, false));
        CheckBox extra = new CheckBox(this);
        extra.setText("Ajouter aussi les codes et les pourboires dans la note du contact");
        box.addView(extra);
        box.addView(text("Cette note peut être synchronisée avec ton compte Google ou Samsung et lue par les applis qui accèdent à tes contacts. Elle ne se met pas à jour toute seule.", 12, MUTED, false));
        safeShow(new AlertDialog.Builder(this).setTitle("Enregistrer le contact").setView(box)
                .setPositiveButton("Continuer", (d, w) -> {
                    Intent i = new Intent(Intent.ACTION_INSERT);
                    i.setType(ContactsContract.RawContacts.CONTENT_TYPE);
                    i.putExtra(ContactsContract.Intents.Insert.NAME, c.optString("name"));
                    i.putExtra(ContactsContract.Intents.Insert.PHONE, c.optString("phone"));
                    i.putExtra(ContactsContract.Intents.Insert.POSTAL, c.optString("address"));
                    if (extra.isChecked()) i.putExtra(ContactsContract.Intents.Insert.NOTES, contactNote(c));
                    i.putExtra("finishActivityOnSaveCompleted", true);
                    open(i, "Aucune appli de contacts");
                })
                .setNegativeButton("Annuler", null).create());
    }

    private static String contactNote(JSONObject c) {
        StringBuilder sb = new StringBuilder();
        if (!c.optString("codes").isEmpty()) sb.append("Codes : ").append(c.optString("codes")).append('\n');
        if (!c.optString("note").isEmpty()) sb.append(c.optString("note")).append('\n');
        JSONArray visits = c.optJSONArray("visits");
        if (visits.length() > 0) {
            sb.append("Pourboires : ").append(euros(ClientBook.tips(c))).append(" en ").append(visits.length()).append(" livraison(s)\n");
            // Les 20 dernières suffisent : la note d'un contact doit rester courte.
            for (int i = visits.length() - 1; i >= Math.max(0, visits.length() - 20); i--) {
                JSONObject visit = visits.optJSONObject(i);
                sb.append(visitDate(visit)).append(" : ").append(euros(visit.optDouble("tip", 0))).append('\n');
            }
        }
        return sb.toString().trim();
    }

    private void open(Intent i, String error) {
        try { startActivity(i); } catch (Exception e) { toast(error); }
    }

    private void document(String action, int request) {
        Intent i = new Intent(action);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        if (request == REQ_BACKUP) {
            i.setType("application/json");
            i.putExtra(Intent.EXTRA_TITLE, "ma-tournee-clients-" + LocalDate.now() + ".json");
        } else if (request == REQ_EXPORT_CSV) {
            i.setType("text/csv");
            i.putExtra(Intent.EXTRA_TITLE, "ma-tournee-export-" + LocalDate.now() + ".csv");
        } else {
            i.setType("*/*");
        }
        try { startActivityForResult(i, request); } catch (Exception e) { toast("Aucune appli de fichiers"); }
    }

    @Override
    protected void onActivityResult(int request, int result, Intent intent) {
        super.onActivityResult(request, result, intent);
        if (result != RESULT_OK || intent == null || intent.getData() == null) return;
        final Uri uri = intent.getData();

        if (request == REQ_BACKUP) {
            final String payload;
            final int count = clients.size();
            try { payload = clients.toJson(); }
            catch (Exception e) { toast("Sauvegarde impossible"); return; }
            io.execute(() -> {
                try (OutputStream os = getContentResolver().openOutputStream(uri, "wt")) {
                    if (os == null) throw new Exception("Flux introuvable");
                    os.write(payload.getBytes(StandardCharsets.UTF_8));
                    ui.post(() -> { if (canShowUi()) toast(count + " client(s) sauvegardé(s)"); });
                } catch (Exception e) {
                    ui.post(() -> { if (canShowUi()) toast("Sauvegarde impossible"); });
                }
            });
        } else if (request == REQ_RESTORE) {
            io.execute(() -> {
                try (InputStream is = getContentResolver().openInputStream(uri)) {
                    final ClientBook parsed = ClientBook.parse(read(is));
                    ui.post(() -> {
                        if (!canShowUi()) return;
                        int added = clients.merge(parsed);
                        saveClients();
                        toast(added + " client(s) ajouté(s)");
                    });
                } catch (Exception e) {
                    ui.post(() -> { if (canShowUi()) toast("Ce fichier n'est pas une sauvegarde de clients"); });
                }
            });
        } else if (request == REQ_EXPORT_CSV) {
            final String csv = pendingCsvExport;
            pendingCsvExport = null;
            if (csv == null) return;
            io.execute(() -> {
                try (OutputStream os = getContentResolver().openOutputStream(uri, "wt")) {
                    if (os == null) throw new Exception("Flux introuvable");
                    os.write(csv.getBytes(StandardCharsets.UTF_8));
                    ui.post(() -> { if (canShowUi()) toast("Export CSV enregistré"); });
                } catch (Exception e) {
                    ui.post(() -> { if (canShowUi()) toast("Export CSV impossible"); });
                }
            });
        }
    }

    // ------------------------------------------------------------------ réglages

    private void showSettings(boolean firstRun) {
        LinearLayout box = vertical();
        box.setPadding(dp(20), dp(8), dp(20), 0);
        TextView help = new TextView(this);
        help.setText("Adresse HTTPS de ton Home Assistant et jeton d'accès longue durée.\n\n"
                + "Pour créer le jeton : Home Assistant → ton profil (en bas à gauche) → onglet Sécurité → "
                + "Jetons d'accès longue durée → Créer un jeton, puis copie-le ici.\n\n"
                + "Identifiant d'entrée : seulement si tu as plusieurs « Ma tournée ».");
        help.setTextSize(13);
        EditText urlField = input(URL_HINT);
        urlField.setInputType(InputType.TYPE_TEXT_VARIATION_URI);
        urlField.setText(prefs.getString("url", DEFAULT_URL));
        EditText tokenField = input("Jeton d'accès longue durée");
        tokenField.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        tokenField.setText(token());
        EditText entryField = input("Identifiant d'entrée (facultatif)");
        entryField.setText(entryId());
        box.addView(help);
        box.addView(urlField);
        box.addView(tokenField);
        box.addView(entryField);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(firstRun ? "Bienvenue dans Ma tournée" : "Réglages")
                .setView(box)
                .setCancelable(!firstRun)
                .setPositiveButton("Enregistrer", null)
                .create();
        if (!firstRun) dialog.setButton(AlertDialog.BUTTON_NEGATIVE, "Annuler", (d, w) -> { });
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String u = urlField.getText().toString().trim();
            String t = tokenField.getText().toString().trim();
            if (!u.startsWith("https://")) { urlField.setError("Doit commencer par https://"); return; }
            if (t.isEmpty()) { tokenField.setError("Obligatoire"); return; }
            try {
                SecureStore.putString(prefs, "token", t);
                prefs.edit().putString("url", u)
                        .putString("entry_id", entryField.getText().toString().trim()).apply();
            } catch (Exception e) {
                toast("Enregistrement impossible : " + e.getMessage());
                return;
            }
            dialog.dismiss();
            lastSignature = "";
            flushOfflineQueue(false);
            refresh(true);
        }));
        safeShow(dialog);
    }

    // ------------------------------------------------------------------ localisation

    private interface LocationCallback { void done(Location location); }

    private void cancelLocationRequest() {
        boolean wasLocating = activeLocationFallback != null
                || activeLocationCancel != null
                || activeLocationListener != null;
        if (activeLocationFallback != null) {
            ui.removeCallbacks(activeLocationFallback);
            activeLocationFallback = null;
        }
        if (activeLocationCancel != null) {
            try { activeLocationCancel.cancel(); } catch (Exception ignored) { }
            activeLocationCancel = null;
        }
        if (activeLocationListener != null && activeLocationManager != null) {
            try { activeLocationManager.removeUpdates(activeLocationListener); } catch (Exception ignored) { }
            activeLocationListener = null;
        }
        activeLocationManager = null;
        if (wasLocating) busy = false;
    }

    private void withLocation(LocationCallback cb) {
        cancelLocationRequest();
        boolean fine = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
        boolean coarse = checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
        if (!fine && !coarse) {
            if (prefs.getBoolean("location_refused", false)) { cb.done(null); return; }
            pendingLocationAction = () -> withLocation(cb);
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION}, REQ_LOCATION);
            return;
        }
        LocationManager lm = (LocationManager) getSystemService(LOCATION_SERVICE);
        String provider = fine && lm.isProviderEnabled(LocationManager.GPS_PROVIDER) ? LocationManager.GPS_PROVIDER
                : lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) ? LocationManager.NETWORK_PROVIDER : null;
        if (provider == null) { toast("Localisation désactivée sur le téléphone"); cb.done(null); return; }

        busy = true;
        setStatus("📍 Localisation…", MUTED);
        AtomicBoolean delivered = new AtomicBoolean(false);
        CancellationSignal cancel = new CancellationSignal();
        LocationListener[] listener = new LocationListener[1];
        Runnable fallback = () -> {
            if (delivered.getAndSet(true)) return;
            cancelLocationRequest();
            if (!canShowUi()) return;
            setStatus("", MUTED);
            cb.done(lastKnown(lm));
        };
        activeLocationManager = lm;
        activeLocationCancel = cancel;
        activeLocationFallback = fallback;
        ui.postDelayed(fallback, 10_000);
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                lm.getCurrentLocation(provider, cancel, getMainExecutor(), loc -> {
                    if (delivered.getAndSet(true)) return;
                    cancelLocationRequest();
                    if (!canShowUi()) return;
                    setStatus("", MUTED);
                    cb.done(loc != null ? loc : lastKnown(lm));
                });
            } else {
                listener[0] = new LocationListener() {
                    @Override public void onLocationChanged(Location loc) {
                        if (delivered.getAndSet(true)) return;
                        cancelLocationRequest();
                        if (!canShowUi()) return;
                        setStatus("", MUTED);
                        cb.done(loc);
                    }
                    @Override public void onStatusChanged(String p, int s, Bundle b) { }
                    @Override public void onProviderEnabled(String p) { }
                    @Override public void onProviderDisabled(String p) { }
                };
                activeLocationListener = listener[0];
                lm.requestSingleUpdate(provider, listener[0], Looper.getMainLooper());
            }
        } catch (SecurityException e) {
            delivered.set(true);
            cancelLocationRequest();
            if (canShowUi()) cb.done(null);
        }
    }

    private Location lastKnown(LocationManager lm) {
        Location best = null;
        try {
            for (String p : lm.getProviders(true)) {
                Location l = lm.getLastKnownLocation(p);
                if (l != null && (best == null || l.getTime() > best.getTime())) best = l;
            }
        } catch (SecurityException ignored) { }
        // Une position de plus de 2 minutes n'est pas celle de l'arrêt.
        if (best != null && System.currentTimeMillis() - best.getTime() > 2 * 60_000) return null;
        return best;
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code != REQ_LOCATION) return;
        boolean granted = false;
        for (int r : results) granted |= r == PackageManager.PERMISSION_GRANTED;
        if (!granted) prefs.edit().putBoolean("location_refused", true).apply();
        Runnable action = pendingLocationAction;
        pendingLocationAction = null;
        if (action != null) action.run();
    }

    // ------------------------------------------------------------------ formats

    private static OffsetDateTime parseDateTime(String value) {
        try { return OffsetDateTime.parse(value); } catch (Exception e) { return null; }
    }

    private static LocalDate localDate(String value) {
        OffsetDateTime t = parseDateTime(value);
        return t == null ? null : t.atZoneSameInstant(ZoneId.systemDefault()).toLocalDate();
    }

    private static String dateTime(String value) {
        OffsetDateTime t = parseDateTime(value);
        if (t == null) return value;
        return t.atZoneSameInstant(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("EEE d MMM · HH:mm", FR));
    }

    private static String time(String value) {
        OffsetDateTime t = parseDateTime(value);
        return t == null ? "—" : t.atZoneSameInstant(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("HH:mm", FR));
    }

    private static String elapsed(String startedAt) {
        OffsetDateTime t = parseDateTime(startedAt);
        if (t == null) return "—";
        long s = Math.max(0, Duration.between(t.toInstant(), Instant.now()).getSeconds());
        return s >= 3600 ? String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60)
                : String.format(Locale.ROOT, "%02d:%02d", s / 60, s % 60);
    }

    private static String duration(long seconds) {
        if (seconds < 60) return seconds > 0 ? seconds + " s" : "< 1 min";
        long m = Math.round(seconds / 60.0);
        return m < 60 ? m + " min" : (m / 60) + " h " + String.format(Locale.ROOT, "%02d", m % 60);
    }

    private static String km(double v) {
        if (Double.isNaN(v)) v = 0;
        return String.format(FR, v < 10 ? "%.1f km" : "%.0f km", v);
    }

    private static String euros(double v) {
        if (Double.isNaN(v)) v = 0;
        return v == Math.rint(v) ? String.format(FR, "%.0f €", v) : String.format(FR, "%.2f €", v);
    }

    private static String capitalize(String s) {
        return s.isEmpty() ? s : s.substring(0, 1).toUpperCase(FR) + s.substring(1);
    }

    private static String kindIcon(String kind) {
        switch (kind) {
            case "Livraison": return "📦";
            case "Retrait": return "🍣";
            case "Pause": return "☕";
            default: return "📍";
        }
    }

    // ------------------------------------------------------------------ vues

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    private LinearLayout vertical() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private LinearLayout horizontal() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        return l;
    }

    private LinearLayout.LayoutParams weight() { return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1); }
    private LinearLayout.LayoutParams wrap() { return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT); }
    private LinearLayout.LayoutParams matchWrap() { return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT); }

    private View gap() {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(8), 1));
        return v;
    }

    private View divider() {
        View v = new View(this);
        v.setBackgroundColor(CARD_2);
        v.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));
        return v;
    }

    private void space(int height) { space(content, height); }

    private void space(LinearLayout parent, int height) {
        View v = new View(this);
        parent.addView(v, new LinearLayout.LayoutParams(1, dp(height)));
    }

    private GradientDrawable round(int color, int radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radius));
        return g;
    }

    private TextView text(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return t;
    }

    private TextView sectionTitle(String s) {
        TextView t = text(s, 16, TEXT, true);
        t.setPadding(dp(4), 0, 0, dp(8));
        return t;
    }

    private LinearLayout card() {
        LinearLayout c = vertical();
        c.setPadding(dp(16), dp(14), dp(16), dp(14));
        c.setBackground(round(CARD, 18));
        return c;
    }

    private View stat(String value, String label) {
        LinearLayout c = vertical();
        c.setPadding(dp(10), dp(10), dp(10), dp(10));
        c.setBackground(round(CARD_2, 14));
        c.addView(text(value, 18, TEXT, true));
        c.addView(text(label, 11, MUTED, false));
        return c;
    }

    private Button bigButton(String label, int background, int foreground) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        b.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        b.setTextColor(foreground);
        b.setBackground(round(background, 14));
        b.setMinHeight(dp(58));
        b.setStateListAnimator(null);
        return b;
    }

    private Button pill(String label, boolean selected) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        b.setTextColor(selected ? ON_PRIMARY : TEXT);
        b.setBackground(round(selected ? PRIMARY : CARD, 22));
        b.setPadding(dp(18), 0, dp(18), 0);
        b.setMinHeight(dp(44));
        b.setStateListAnimator(null);
        return b;
    }

    private TextView iconButton(String label, View.OnClickListener click) {
        TextView t = text(label, 22, TEXT, false);
        t.setPadding(dp(12), dp(4), dp(12), dp(4));
        t.setOnClickListener(click);
        return t;
    }

    private EditText input(String hint) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setSingleLine(true);
        return e;
    }

    private void setStatus(String message, int color) {
        statusLine.setText(message);
        statusLine.setTextColor(color);
        statusLine.setVisibility(TextUtils.isEmpty(message) ? View.GONE : View.VISIBLE);
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }
}
