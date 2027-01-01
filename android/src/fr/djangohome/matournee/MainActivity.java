package fr.djangohome.matournee;

import android.Manifest;
import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.content.Context;
import android.content.Intent;
import android.content.ComponentName;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.content.res.ColorStateList;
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
import android.view.Gravity;
import android.view.View;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Ma tournée pour Android : pilote l'intégration Home Assistant « ma_tournee ».
 * Quatre onglets : tournée en cours, historique, statistiques et carnet de clients.
 */
public class MainActivity extends Activity {

    private static final String DEFAULT_URL = "";
    private static final String URL_HINT = "https://homeassistant.local:8123";
    private static final String DOMAIN = "ma_tournee";
    private static final int REQ_LOCATION = 42;
    private static final int REQ_BACKUP = 43;
    private static final int REQ_RESTORE = 44;
    private static final int REQ_EXPORT_CSV = 45;
    private static final int REQ_NOTIFICATIONS = 46;
    private static final int REQ_EXPORT_GPX = 47;
    private static final int REQ_CONTACTS = 48;
    private static final long CONTACTS_MS = 10 * 60_000;  // synchro automatique des contacts
    private static final long REFRESH_MS = 30_000;
    private static final int HISTORY_LIMIT = 500;  // premier chargement, puis après chaque saisie
    private static final int RECENT_LIMIT = 3;     // actualisation automatique
    private static final int CACHED_TOURS = 60;    // gardées pour l'ouverture hors ligne
    private static final int CLIENT_PAGE = 60;
    private static final float NEARBY_M = 60;
    private static final Locale FR = Locale.FRANCE;
    private static final String[] KINDS = {"Livraison", "Retrait", "Pause", "Autre"};

    private static final int TOUR = 0, HISTORY = 1, STATS = 2, CLIENTS = 3;
    private static final String[] TABS = {"Tournée", "Historique", "Stats", "Clients"};
    private static final int[] TAB_ICONS = {R.drawable.ic_two_wheeler, R.drawable.ic_history, R.drawable.ic_bar_chart, R.drawable.ic_group};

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
    private Kit k;
    private ScrollView scroll;
    private LinearLayout content;
    private LinearLayout navBar;
    private TextView statusLine;
    private TextView tourTimer;
    private JSONObject data;          // réponse de ma_tournee.get_tours
    private int dataHash;             // calculé hors du fil principal : l'historique peut être long
    private boolean fromCache = false;
    private int tab = TOUR;
    private int period = 0;           // totaux : jour, semaine, mois
    private int statRange = 0;        // 7 jours, 30 jours, 12 mois
    private int statMetric = 0;       // pourboires, arrêts, km, heures
    private String month = "";        // mois affiché dans l'historique (« 2026-12 »)
    private int clientSort = 0;       // nom, récents, pourboires
    private int clientLimit = CLIENT_PAGE;
    private ClientBook clients = new ClientBook();
    private String clientQuery = "";
    private String lastSignature = "";
    private String pendingCsvExport;
    private String pendingGpx;
    private String pendingGpxName;
    private String pendingCommand;
    private boolean busy = false;
    private boolean resumed = false;
    private Runnable pendingLocationAction;
    private Runnable pendingContactsAction;
    private boolean syncingContacts = false;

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
        prefs = getSharedPreferences("ma_tournee", MODE_PRIVATE);
        boolean dark = Kit.isDark(this, prefs);
        setTheme(dark ? android.R.style.Theme_Material_NoActionBar : android.R.style.Theme_Material_Light_NoActionBar);
        super.onCreate(state);
        k = new Kit(this, dark);
        if (state != null) {
            tab = state.getInt("tab", TOUR);
            period = state.getInt("period", 0);
        }

        LinearLayout root = k.vertical();
        root.setBackgroundColor(k.bg);
        LinearLayout header = k.horizontal();
        header.setPadding(k.dp(20), k.dp(8), k.dp(8), k.dp(8));
        LinearLayout titles = k.vertical();
        titles.addView(k.text("Ma tournée", 23, k.text, true));
        statusLine = k.text("", 13, k.muted, false);
        statusLine.setMaxLines(2);
        titles.addView(statusLine);
        header.addView(titles, Kit.weight());
        header.addView(k.iconButton(R.drawable.ic_refresh, "Actualiser", k.text, () -> {
            flushOfflineQueue(false);
            refresh(true);
        }));
        header.addView(k.iconButton(R.drawable.ic_settings, "Réglages", k.text, () -> showSettings(false)));
        root.addView(header, Kit.fill());

        scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        content = k.vertical();
        content.setPadding(k.dp(16), k.dp(4), k.dp(16), k.dp(24));
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(Kit.FILL, 0, 1));

        navBar = k.horizontal();
        navBar.setPadding(k.dp(8), k.dp(2), k.dp(8), k.dp(2));
        root.addView(k.divider());
        root.addView(navBar, Kit.fill());
        setContentView(root);
        k.edgeToEdge(getWindow(), root);

        // Rouvrir l'appli depuis les applis récentes ne rejoue pas l'ancien ordre.
        if (state == null && (getIntent().getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0) readCommand(getIntent());
        loadClients();
        loadLastData();
        render(true);
        updateShortcuts();
        if (url().isEmpty() || token().isEmpty()) showSettings(true);
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("tab", tab);
        out.putInt("period", period);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        readCommand(intent);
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
        ui.post(this::runPendingCommand);
        autoSyncContacts(CONTACTS_MS);
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (tab != TOUR) selectTab(TOUR);
        else super.onBackPressed();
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

    // ------------------------------------------------------------------ raccourcis et notification

    /**
     * Ordre reçu d'un raccourci ou de la notification. La clé tirée au hasard à l'installation
     * empêche une autre appli de piloter la tournée à notre place.
     */
    private void readCommand(Intent intent) {
        if (intent == null || !commandKey().equals(intent.getStringExtra("key"))) return;
        pendingCommand = intent.getStringExtra("do");
        intent.removeExtra("key");
    }

    private String commandKey() { return commandKey(prefs); }

    private static String commandKey(SharedPreferences prefs) {
        String key = prefs.getString("command_key", "");
        if (key.isEmpty()) {
            key = UUID.randomUUID().toString();
            prefs.edit().putString("command_key", key).apply();
        }
        return key;
    }

    private Intent commandIntent(String what) { return commandIntent(this, what); }

    /** Ordre signé par la clé de l'installation : raccourcis, notification et widgets. */
    static Intent commandIntent(Context c, String what) {
        return new Intent(c, MainActivity.class).setAction("fr.djangohome.matournee." + what)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra("do", what).putExtra("key", commandKey(Widgets.prefs(c)));
    }

    private void runPendingCommand() {
        String what = pendingCommand;
        if (what == null || url().isEmpty() || token().isEmpty()) return;
        pendingCommand = null;
        selectTab("clients".equals(what) ? CLIENTS : TOUR);
        if ("quick".equals(what)) quickDelivery();
        else if ("stop".equals(what)) addStop();
        else if ("start".equals(what) || "end".equals(what)) toggleTour("start".equals(what));
    }

    /** Raccourcis de l'icône (appui long). */
    private void updateShortcuts() {
        ShortcutManager sm = getSystemService(ShortcutManager.class);
        if (sm == null || prefs.getInt("shortcuts", 0) == 1) return;
        String[][] all = {{"quick", "Livraison express"}, {"stop", "Ajouter un arrêt"}, {"clients", "Mes clients"}};
        int[] icons = {R.drawable.ic_bolt, R.drawable.ic_location_on, R.drawable.ic_group};
        List<ShortcutInfo> list = new ArrayList<>();
        for (int i = 0; i < all.length; i++) {
            list.add(new ShortcutInfo.Builder(this, all[i][0]).setShortLabel(all[i][1])
                    .setIcon(k.launcherIcon(icons[i], 0xFFC2410C)).setIntent(commandIntent(all[i][0])).setRank(i).build());
        }
        try {
            sm.setDynamicShortcuts(list);
            prefs.edit().putInt("shortcuts", 1).apply();
        } catch (Exception ignored) { }
    }

    /** Notification pendant une tournée : chrono et ajout d'un arrêt sans chercher l'appli. */
    private void updateNotification() {
        updateWidgets();
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm == null) return;
        JSONObject cur = current();
        OffsetDateTime start = cur == null ? null : parseDateTime(cur.optString("start"));
        if (start == null) { nm.cancel(1); return; }
        nm.createNotificationChannel(new NotificationChannel("tour", "Tournée en cours", NotificationManager.IMPORTANCE_LOW));
        nm.notify(1, new Notification.Builder(this, "tour")
                .setSmallIcon(R.drawable.ic_two_wheeler)
                .setColor(0xFFC2410C)
                .setContentTitle("Tournée en cours")
                .setContentText(plural(cur.optInt("stops"), "arrêt") + " · " + euros(cur.optDouble("tips")) + " de pourboires")
                .setWhen(start.toInstant().toEpochMilli()).setShowWhen(true).setUsesChronometer(true)
                .setOngoing(true).setOnlyAlertOnce(true).setTimeoutAfter(10 * 3600_000L)
                .setContentIntent(command(0, "open"))
                .addAction(new Notification.Action.Builder(null, "⚡ Express", command(1, "quick")).build())
                .addAction(new Notification.Action.Builder(null, "＋ Arrêt", command(2, "stop")).build())
                .build());
    }

    private void updateWidgets() {
        if (data == null || io.isShutdown() || !Widgets.needsData(this)) return;
        JSONObject snapshot = Widgets.snapshot(data);
        Context app = getApplicationContext();
        io.execute(() -> Widgets.save(app, snapshot));
    }

    /** Propose de poser un widget sur l'écran d'accueil, sans passer par le menu du téléphone. */
    private void pinWidget(int index) {
        AppWidgetManager m = getSystemService(AppWidgetManager.class);
        if (m == null || !m.requestPinAppWidget(new ComponentName(this, Widgets.ALL[index]), null, null))
            toast("Appuie longuement sur l'écran d'accueil, puis choisis Widgets");
    }

    private PendingIntent command(int code, String what) {
        return PendingIntent.getActivity(this, code, commandIntent(what), PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private void askNotifications() {
        if (Build.VERSION.SDK_INT < 33 || prefs.getBoolean("notif_asked", false)
                || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return;
        prefs.edit().putBoolean("notif_asked", true).apply();
        requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIFICATIONS);
    }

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
        try {
            c.setRequestMethod(method);
            c.setConnectTimeout(10_000);
            c.setReadTimeout(30_000);
            // Le jeton ne suit jamais une redirection vers un autre site.
            c.setInstanceFollowRedirects(false);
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
            if (code == 401) throw new HttpException(code, "Jeton refusé par Home Assistant. Vérifie-le dans les réglages.");
            if (code == 400 && response.contains("not found")) {
                throw new HttpException(code, "Action introuvable : mets à jour l'intégration Ma tournée (1.3.0 ou plus).");
            }
            if (code >= 300) {
                String message = response;
                try { message = new JSONObject(response).optString("message", response); } catch (Exception ignored) { }
                throw new HttpException(code, message.isEmpty() ? "Erreur HTTP " + code : message);
            }
            return response;
        } finally {
            c.disconnect();
        }
    }

    private static String read(InputStream in) throws Exception {
        if (in == null) return "";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (InputStream s = in) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = s.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > 8_000_000) throw new IOException("Réponse trop longue de Home Assistant.");
            }
        }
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
                    toast(synced > 1 ? synced + " actions hors ligne envoyées" : "Action hors ligne envoyée");
                    if (refreshAfter) refresh(false, true);
                });
            }
        });
    }

    // ------------------------------------------------------------------ dernières données, pour l'ouverture hors ligne

    private void saveLastData(JSONObject got) {
        try {
            JSONObject copy = new JSONObject();
            JSONArray names = got.names();
            for (int i = 0; names != null && i < names.length(); i++) {
                String n = names.getString(i);
                if (!"history".equals(n)) copy.put(n, got.get(n));
            }
            JSONArray history = got.optJSONArray("history"), kept = new JSONArray();
            for (int i = 0; history != null && i < Math.min(CACHED_TOURS, history.length()); i++) {
                JSONObject t = new JSONObject(history.getJSONObject(i).toString());
                if (i > 4) t.remove("track");
                kept.put(t);
            }
            SecureStore.putString(prefs, "last_data", copy.put("history", kept).toString());
        } catch (Exception ignored) { }
    }

    private void loadLastData() {
        String saved = SecureStore.getString(prefs, "last_data");
        if (saved.isEmpty()) return;
        try {
            data = new JSONObject(saved);
            fromCache = true;
        } catch (Exception ignored) { }
    }

    /** Remplace les tournées récentes dans l'historique déjà chargé ; null s'il faut tout relire. */
    private static JSONObject merge(JSONObject got, JSONObject known) {
        JSONArray fresh = got.optJSONArray("history"), old = known.optJSONArray("history");
        if (fresh == null || old == null || got.optInt("history_total") != known.optInt("history_total")) return null;
        if (old.length() < fresh.length()) return null;
        try {
            JSONArray all = new JSONArray(fresh.toString());
            for (int i = fresh.length(); i < old.length(); i++) all.put(old.get(i));
            return got.put("history", all);
        } catch (Exception e) { return null; }
    }

    private void refresh(boolean manual) { refresh(manual, manual); }

    private void refresh(boolean manual, boolean full) {
        if (url().isEmpty() || token().isEmpty() || io.isShutdown()) return;
        if (manual) setStatus("Actualisation…", k.muted);
        JSONObject known = full || fromCache ? null : data;
        io.execute(() -> {
            try {
                JSONObject got = known == null ? null
                        : merge(action("get_tours", new JSONObject().put("limit", RECENT_LIMIT), true), known);
                if (got == null) got = action("get_tours", new JSONObject().put("limit", HISTORY_LIMIT), true);
                if (got == null) throw new HttpException(0, "Réponse vide : mets à jour l'intégration Ma tournée.");
                boolean changed = known == null || !String.valueOf(got.opt("current")).equals(String.valueOf(known.opt("current")));
                if (changed) saveLastData(got);
                JSONObject result = got;
                int hash = got.toString().hashCode();
                int pending = OfflineQueue.size(prefs);
                ui.post(() -> {
                    if (!canShowUi()) return;
                    data = result;
                    dataHash = hash;
                    fromCache = false;
                    String status = "À jour · " + ZonedDateTime.now().format(DateTimeFormatter.ofPattern("HH:mm"));
                    setStatus(pending > 0 ? status + " · " + pending + " en attente" : status, pending > 0 ? k.warn : k.muted);
                    render(manual);
                    updateNotification();
                });
            } catch (Exception e) {
                int pending = OfflineQueue.size(prefs);
                ui.post(() -> {
                    if (!canShowUi()) return;
                    if (e instanceof java.io.IOException) {
                        setStatus("Hors ligne" + (pending > 0 ? " · " + pending + waiting(pending) : " · dernières données connues"), k.warn);
                    } else setStatus(e.getMessage(), k.bad);
                });
            }
        });
    }

    private void send(String service, JSONObject body, String success) {
        send(service, body, success, null);
    }

    private void send(String service, JSONObject body, String success, Runnable onSuccess) {
        busy = true;
        setStatus("Envoi…", k.muted);
        io.execute(() -> {
            try {
                action(service, body, false);
                ui.post(() -> {
                    busy = false;
                    if (!canShowUi()) return;
                    if (onSuccess != null) onSuccess.run();
                    toast(success);
                    refresh(false, true);
                });
            } catch (Exception e) {
                if (OfflineQueue.isQueueable(service) && isTransientFailure(e)) {
                    int queued = OfflineQueue.enqueue(prefs, service, body);
                    ui.post(() -> {
                        busy = false;
                        if (!canShowUi()) return;
                        if (onSuccess != null) onSuccess.run();
                        applyOffline(service, body);
                        if (data != null) saveLastData(data);
                        setStatus("Hors ligne · " + queued + waiting(queued), k.warn);
                        toast("Hors ligne : action gardée pour plus tard");
                        render(true);
                        updateNotification();
                    });
                } else failed(e);
            }
        });
    }

    private void failed(Exception e) {
        ui.post(() -> {
            busy = false;
            if (!canShowUi()) return;
            String message = e instanceof java.io.IOException ? "Pas de réseau : rien n'a été enregistré" : String.valueOf(e.getMessage());
            setStatus(message, k.bad);
            toast(message);
        });
    }

    /** Montre tout de suite l'effet d'une action gardée hors ligne. */
    private void applyOffline(String service, JSONObject body) {
        try {
            if (data == null) data = new JSONObject();
            JSONObject cur = current();
            if ("end_tour".equals(service)) { data.put("current", JSONObject.NULL); return; }
            String now = OffsetDateTime.now().toString();
            if (cur == null) {
                cur = new JSONObject().put("start", now).put("distance_km", 0).put("stops", 0).put("tips", 0).put("deliveries", new JSONArray());
                data.put("current", cur).put("manual", true);
            }
            if ("add_stop".equals(service)) {
                JSONObject stop = new JSONObject(body.toString()).put("time", now).put("waiting", true);
                if (cur.optJSONArray("deliveries") == null) cur.put("deliveries", new JSONArray());
                cur.getJSONArray("deliveries").put(stop);
                cur.put("stops", cur.optInt("stops") + 1).put("tips", cur.optDouble("tips", 0) + body.optDouble("tip", 0));
            }
        } catch (Exception ignored) { }
    }

    /**
     * Modifie une tournée de l'historique. Home Assistant la désigne par son rang : on relit
     * l'historique juste avant pour ne jamais toucher une autre tournée si une nouvelle s'est terminée.
     */
    private void changeTour(JSONObject tour, int stopIndex, String service, JSONObject body, String success) {
        busy = true;
        setStatus("Envoi…", k.muted);
        io.execute(() -> {
            try {
                JSONObject fresh = action("get_tours", new JSONObject().put("limit", HISTORY_LIMIT), true);
                JSONObject target = null;
                int index = -1;
                JSONObject cur = fresh.optJSONObject("current");
                if (cur != null && cur.optString("start").equals(tour.optString("start"))) target = cur;
                JSONArray history = fresh.optJSONArray("history");
                for (int i = 0; target == null && history != null && i < history.length(); i++) {
                    if (history.getJSONObject(i).optString("start").equals(tour.optString("start"))) {
                        target = history.getJSONObject(i);
                        index = i;
                    }
                }
                if (target == null) throw new HttpException(0, "Cette tournée n'existe plus dans Home Assistant.");
                if (stopIndex >= 0) {
                    String time = tour.getJSONArray("deliveries").getJSONObject(stopIndex).optString("time");
                    JSONArray stops = target.optJSONArray("deliveries");
                    int at = -1;
                    for (int i = 0; stops != null && i < stops.length(); i++) if (stops.getJSONObject(i).optString("time").equals(time)) at = i;
                    if (at < 0) throw new HttpException(0, "Cet arrêt n'existe plus dans Home Assistant.");
                    body.put("stop_index", at);
                }
                if (index >= 0) {
                    if ("reclassify_last_tour".equals(service)) {
                        if (index != 0) throw new HttpException(0, "Seule la dernière tournée peut devenir un trajet.");
                    } else body.put("tour_index", index);
                }
                action(service, body, false);
                ui.post(() -> {
                    busy = false;
                    if (!canShowUi()) return;
                    toast(success);
                    refresh(false, true);
                });
            } catch (Exception e) { failed(e); }
        });
    }

    // ------------------------------------------------------------------ commandes

    private void startTour() {
        askNotifications();
        withLocation(loc -> {
            try {
                JSONObject body = new JSONObject();
                if (loc != null) body.put("latitude", loc.getLatitude()).put("longitude", loc.getLongitude());
                send("start_tour", body, "Tournée démarrée");
            } catch (Exception e) { toast(e.getMessage()); }
        });
    }

    /** Bouton d'un widget, peut-être en retard sur la réalité : on relit la tournée avant d'agir. */
    private void toggleTour(boolean start) {
        if (busy) return;
        busy = true;
        setStatus("Vérification…", k.muted);
        io.execute(() -> {
            JSONObject got = null;
            try {
                got = action("get_tours", new JSONObject().put("limit", HISTORY_LIMIT), true);
            } catch (Exception ignored) { }  // hors ligne : on se fie aux dernières données
            JSONObject fresh = got;
            ui.post(() -> {
                busy = false;
                if (!canShowUi()) return;
                if (fresh != null) {
                    data = fresh;
                    fromCache = false;
                    dataHash = fresh.toString().hashCode();
                    render(true);
                    updateNotification();
                }
                setStatus(fresh != null ? "À jour" : "Hors ligne · dernières données connues", fresh != null ? k.muted : k.warn);
                if (start && current() != null) toast("Une tournée est déjà en cours");
                else if (!start && current() == null) toast("Aucune tournée en cours");
                else if (start) startTour();
                else endTour();
            });
        });
    }

    private void endTour() {
        JSONObject cur = current();
        String summary = cur == null ? "" : elapsed(cur.optString("start")) + " · " + km(cur.optDouble("distance_km")) + " · "
                + plural(cur.optInt("stops"), "arrêt") + " · " + euros(cur.optDouble("tips")) + " de pourboires\n\n";
        Sheet.confirm(k, "Terminer la tournée ?", summary + "Elle sera rangée dans l'historique.", "Terminer", false,
                () -> send("end_tour", new JSONObject(), "Tournée terminée"));
    }

    private void addStop() {
        if (!busy) withLocation(loc -> stopSheet(loc, null, -1));
    }

    /** Un appui = une livraison avec la position ; le reste se complète plus tard dans la liste. */
    private void quickDelivery() {
        if (busy) return;
        askNotifications();
        withLocation(loc -> {
            try {
                JSONObject body = new JSONObject().put("kind", KINDS[0]);
                if (loc != null) body.put("latitude", loc.getLatitude()).put("longitude", loc.getLongitude()).put("gps_accuracy", Math.round(loc.getAccuracy()));
                send("add_stop", body, "Livraison enregistrée" + (loc == null ? " (sans position du téléphone)" : ""));
            } catch (Exception e) { toast(e.getMessage()); }
        });
    }

    /** Ajout d'un arrêt, ou modification si tour n'est pas null. */
    private void stopSheet(Location loc, JSONObject tour, int index) {
        if (!canShowUi()) return;
        JSONObject old = tour == null ? null : tour.optJSONArray("deliveries").optJSONObject(index);
        Sheet s = new Sheet(k, old == null ? "Ajouter un arrêt" : "Modifier l'arrêt");
        if (old == null) s.body.addView(k.text(loc != null
                ? String.format(FR, "Position du téléphone, à %d m près", Math.round(loc.getAccuracy()))
                : "Téléphone non localisé : la position du traceur sera utilisée", 13.5f, k.muted, false));
        k.space(s.body, 10);
        String[] kind = {old == null ? KINDS[0] : old.optString("kind", KINDS[0])};
        int selected = KINDS.length - 1;
        for (int i = 0; i < KINDS.length; i++) if (KINDS[i].equalsIgnoreCase(kind[0])) selected = i;
        s.body.addView(k.liveChips(KINDS, selected, i -> kind[0] = KINDS[i]));

        // Client du carnet (facultatif) : son pourboire s'ajoute à son historique sur le téléphone.
        String[] clientId = {null};
        EditText[] nameField = {null};
        if (old == null) {
            TextView info = k.text("", 14, k.text, false);
            info.setPadding(k.dp(4), k.dp(8), 0, 0);
            info.setVisibility(View.GONE);
            ClientCallback chosen = c -> {
                clientId[0] = c.optString("id");
                nameField[0].setText(c.optString("name"));
                String text = clientInfo(c);
                info.setText(text);
                info.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
            };
            k.space(s.body, 12);
            List<JSONObject> near = loc == null ? new ArrayList<>() : clients.near(loc.getLatitude(), loc.getLongitude(), NEARBY_M);
            if (!near.isEmpty()) {
                TextView t = k.text(near.size() == 1 ? "Déjà livré ici" : "Déjà livrés ici", 13, k.muted, true);
                t.setPadding(k.dp(4), 0, 0, k.dp(6));
                s.body.addView(t);
                String[] names = new String[Math.min(4, near.size())];
                for (int i = 0; i < names.length; i++) names[i] = near.get(i).optString("name");
                s.body.addView(k.liveChips(names, -1, i -> chosen.done(near.get(i))));
                k.space(s.body, 8);
            }
            s.body.addView(k.button(R.drawable.ic_person, "Choisir dans mes clients", Kit.TONAL, () -> pickClient(chosen)), Kit.fill());
            s.body.addView(info);
        }
        EditText name = k.field(s.body, "Nom, client ou n° de commande", old == null ? null : old.optString("name"), Sheet.TEXT);
        nameField[0] = name;
        EditText tip = k.field(s.body, "Pourboire (€)", old != null && old.optDouble("tip", 0) > 0 ? plain(old.optDouble("tip")) : null, Sheet.DECIMAL);
        k.space(s.body, 8);
        String[] amounts = {"1 €", "2 €", "3 €", "5 €", "10 €"};
        s.body.addView(k.chips(amounts, -1, i -> {
            tip.setText(amounts[i].replace(" €", ""));
            tip.setSelection(tip.length());
        }));
        EditText note = k.field(s.body, "Note", old == null ? null : old.optString("note"), Sheet.LONG_TEXT);

        Runnable save = () -> {
            try {
                String n = name.getText().toString().trim(), t = note.getText().toString().trim();
                String p = tip.getText().toString().trim().replace(',', '.');
                double value = 0;
                if (!p.isEmpty()) {
                    try { value = Double.parseDouble(p); } catch (NumberFormatException e) { tip.setError("Nombre invalide"); return; }
                }
                JSONObject body = new JSONObject().put("kind", kind[0]);
                if (old != null) {
                    // Un champ vidé doit l'être aussi dans Home Assistant.
                    changeTour(tour, index, "edit_stop", body.put("name", n).put("note", t).put("tip", value), "Arrêt modifié");
                    s.dialog.dismiss();
                    return;
                }
                if (loc != null) body.put("latitude", loc.getLatitude()).put("longitude", loc.getLongitude()).put("gps_accuracy", Math.round(loc.getAccuracy()));
                if (!n.isEmpty()) body.put("name", n);
                if (!t.isEmpty()) body.put("note", t);
                if (value > 0) body.put("tip", value);
                s.dialog.dismiss();
                final double tipValue = value;
                final String when = OffsetDateTime.now().toString();
                send("add_stop", body, "Arrêt enregistré", clientId[0] == null ? null : () -> {
                    try {
                        clients.addVisit(clientId[0], when, tipValue);
                        if (loc != null && loc.getAccuracy() <= 50) clients.place(clientId[0], loc.getLatitude(), loc.getLongitude());
                    } catch (Exception e) { toast(e.getMessage()); }
                    saveClients();
                });
            } catch (Exception e) { toast(e.getMessage()); }
        };
        if (old == null) s.footer(k.button(R.drawable.ic_check, "Enregistrer l'arrêt", Kit.PRIMARY, save));
        else s.footer(k.button(R.drawable.ic_delete, "Supprimer", Kit.DANGER, () -> Sheet.confirm(k, "Supprimer cet arrêt ?",
                "Son pourboire sera aussi retiré des totaux.", "Supprimer", true, () -> {
                    s.dialog.dismiss();
                    changeTour(tour, index, "delete_stop", new JSONObject(), "Arrêt supprimé");
                })), k.button(R.drawable.ic_check, "Enregistrer", Kit.PRIMARY, save));
        s.show();
    }

    // ------------------------------------------------------------------ affichage

    private JSONObject current() {
        return data == null ? null : data.optJSONObject("current");
    }

    private JSONArray history() {
        JSONArray h = data == null ? null : data.optJSONArray("history");
        return h == null ? new JSONArray() : h;
    }

    private String signature() {
        return tab + "|" + dataHash + "|" + OfflineQueue.size(prefs) + "|" + LocalDate.now();
    }

    private void selectTab(int index) {
        tab = index;
        clientLimit = CLIENT_PAGE;
        scroll.scrollTo(0, 0);
        render(true);
    }

    private void render(boolean force) {
        String sig = signature();
        // L'onglet Clients ne dépend pas de Home Assistant : ne pas couper une recherche en cours.
        if (!force && (sig.equals(lastSignature) || tab == CLIENTS)) return;
        lastSignature = sig;
        int y = scroll.getScrollY();
        content.removeAllViews();
        tourTimer = null;
        k.nav(navBar, TAB_ICONS, TABS, tab, this::selectTab);

        int waiting = OfflineQueue.size(prefs);
        if (waiting > 0 && tab != CLIENTS) {
            LinearLayout banner = k.horizontal();
            banner.setPadding(k.dp(14), k.dp(10), k.dp(10), k.dp(10));
            banner.setBackground(k.round(Kit.alpha(k.warn, 0x26), 18));
            LinearLayout col = k.vertical();
            col.addView(k.text(waiting + waiting(waiting) + " de réseau", 14, k.text, true));
            col.addView(k.text("Home Assistant notera l'heure de l'envoi.", 12.5f, k.muted, false));
            banner.addView(col, Kit.weight());
            banner.addView(k.small("Envoyer", k.warn, () -> flushOfflineQueue(true)));
            content.addView(banner, Kit.fill());
            space(12);
        }

        if (tab == CLIENTS) renderClients();
        else if (data == null) {
            boolean ready = !url().isEmpty() && !token().isEmpty();
            content.addView(k.empty(R.drawable.ic_two_wheeler, ready ? "En attente de Home Assistant" : "Bienvenue",
                    ready ? "Les tournées s'afficheront dès que la connexion sera établie." : "Connecte l'appli à ton Home Assistant dans les réglages."), Kit.fill());
        } else if (tab == HISTORY) renderHistory();
        else if (tab == STATS) renderStats();
        else renderTour();
        scroll.post(() -> scroll.scrollTo(0, y));
    }

    // ------------------------------------------------------------------ onglet Tournée

    private void renderTour() {
        JSONObject cur = current();
        if (cur != null) {
            double hours = hoursSince(cur.optString("start"));
            LinearLayout c = k.heroCard();
            LinearLayout head = k.horizontal();
            head.addView(k.text(data.optBoolean("manual") ? "Tournée en cours" : "Tournée détectée par le GPS", 15, k.onHero, true), Kit.weight());
            head.addView(k.text("depuis " + time(cur.optString("start")), 13.5f, Kit.alpha(k.onHero, 0xD9), false));
            c.addView(head);
            if (data.has("auto_stops") && !data.optBoolean("auto_stops", true)) {
                c.addView(k.text("Arrêts automatiques GPS désactivés", 12.5f, Kit.alpha(k.onHero, 0xD9), false));
            }
            tourTimer = k.digits(elapsed(cur.optString("start")), 52, k.onHero);
            tourTimer.setPadding(0, k.dp(4), 0, k.dp(8));
            c.addView(tourTimer);
            c.addView(k.row(k.figure(km(cur.optDouble("distance_km")), "parcourus", k.onHero),
                    k.figure(String.valueOf(cur.optInt("stops")), "arrêts", k.onHero),
                    k.figure(euros(cur.optDouble("tips")), "pourboires", k.onHero)), Kit.fill());
            if (hours >= 0.25 && cur.optInt("stops") > 0) {
                TextView pace = k.text(String.format(FR, "%.1f arrêts/h · %s/h de pourboires", cur.optInt("stops") / hours, euros(round2(cur.optDouble("tips", 0) / hours))),
                        13.5f, Kit.alpha(k.onHero, 0xE6), false);
                pace.setPadding(0, k.dp(10), 0, 0);
                c.addView(pace);
            }
            k.space(c, 16);
            c.addView(k.button(R.drawable.ic_bolt, "Livraison express", Kit.HERO, this::quickDelivery), Kit.fill());
            k.space(c, 8);
            c.addView(k.row(k.button(R.drawable.ic_add, "Arrêt détaillé", Kit.HERO_TONAL, this::addStop),
                    k.button(R.drawable.ic_stop, "Terminer", Kit.HERO_TONAL, this::endTour)), Kit.fill());
            content.addView(c, Kit.fill());
        } else {
            LinearLayout c = k.card();
            LinearLayout head = k.horizontal();
            head.addView(k.badge(R.drawable.ic_two_wheeler, k.accent));
            LinearLayout col = k.vertical();
            col.setPadding(k.dp(14), 0, 0, 0);
            col.addView(k.text("Prêt à partir", 18, k.text, true));
            col.addView(k.text("Démarre ici, ou laisse le GPS du scooter détecter le départ.", 13.5f, k.muted, false));
            if (data.has("auto_stops") && !data.optBoolean("auto_stops", true)) {
                col.addView(k.text("Arrêts automatiques GPS désactivés", 12.5f, k.accent, false));
            }
            head.addView(col, Kit.weight());
            c.addView(head);
            k.space(c, 16);
            c.addView(k.button(R.drawable.ic_play_arrow, "Démarrer une tournée", Kit.PRIMARY, this::startTour), Kit.fill());
            k.space(c, 8);
            c.addView(k.row(k.button(R.drawable.ic_bolt, "Livraison", Kit.TONAL, this::quickDelivery),
                    k.button(R.drawable.ic_add, "Arrêt détaillé", Kit.TONAL, this::addStop)), Kit.fill());
            content.addView(c, Kit.fill());
        }

        JSONObject today = data.optJSONObject("today");
        double goalTips = number(prefs.getString("goal_tips", "")), goalStops = number(prefs.getString("goal_stops", ""));
        if (goalTips > 0 || goalStops > 0) {
            // Les totaux du jour de Home Assistant comptent déjà la tournée en cours.
            content.addView(k.section("Objectif du jour", "Modifier", () -> showSettings(false)));
            LinearLayout c = k.card();
            if (goalTips > 0) goal(c, "Pourboires", today == null ? 0 : today.optDouble("tips", 0), goalTips, true);
            if (goalStops > 0) {
                if (goalTips > 0) k.space(c, 16);
                goal(c, "Arrêts", today == null ? 0 : today.optInt("stops"), goalStops, false);
            }
            content.addView(c, Kit.fill());
        }

        if (cur != null) {
            RouteMap map = map(cur, 200);
            if (map != null) {
                content.addView(k.section("Trajet", null, null));
                content.addView(map, Kit.fill());
            }
            JSONArray stops = cur.optJSONArray("deliveries");
            if (stops != null && stops.length() > 0) {
                content.addView(k.section("Arrêts de la tournée", null, null));
                LinearLayout list = k.card();
                list.setPadding(k.dp(16), k.dp(8), k.dp(8), k.dp(8));
                for (int i = stops.length() - 1; i >= 0; i--) {
                    if (i < stops.length() - 1) list.addView(k.divider());
                    list.addView(stopRow(cur, i));
                }
                content.addView(list, Kit.fill());
            }
        }

        content.addView(k.section("Totaux", "Statistiques", () -> selectTab(STATS)));
        String[] keys = {"today", "week", "month"};
        content.addView(k.segmented(new String[]{"Aujourd'hui", "Semaine", "Mois"}, period, i -> { period = i; render(true); }), Kit.fill());
        space(10);
        JSONObject t = data.optJSONObject(keys[period]);
        if (t == null) {
            content.addView(k.text("Mets à jour l'intégration Ma tournée (1.5.0 ou plus) pour ce total.", 14, k.muted, false));
            return;
        }
        content.addView(k.row(k.stat(R.drawable.ic_euro, euros(t.optDouble("tips", 0)), "pourboires", k.good),
                k.stat(R.drawable.ic_location_on, String.valueOf(t.optInt("stops")), t.optInt("tours") > 1 ? "arrêts en " + t.optInt("tours") + " tournées" : "arrêts", k.accent)), Kit.fill());
        space(8);
        content.addView(k.row(k.stat(R.drawable.ic_route, km(t.optDouble("distance_km")), "en tournée", k.accent),
                k.stat(R.drawable.ic_schedule, duration((long) (t.optDouble("minutes", 0) * 60)), "dehors", k.warn)), Kit.fill());
        if (t.optDouble("commute_distance_km", 0) > 0) {
            space(8);
            content.addView(k.text("+ " + km(t.optDouble("commute_distance_km")) + " de trajets maison ↔ travail", 13.5f, k.muted, false));
        }
    }

    private void goal(LinearLayout parent, String label, double value, double goal, boolean money) {
        LinearLayout l = k.horizontal();
        l.addView(k.text(label, 15, k.text, true), Kit.weight());
        l.addView(k.digits((money ? euros(value) : plain(value)) + " / " + (money ? euros(goal) : plain(goal)), 15, value >= goal ? k.good : k.text));
        parent.addView(l);
        k.space(parent, 8);
        parent.addView(k.progress(value / goal, value >= goal ? k.good : k.accent, k.surface2), Kit.fill());
        if (value >= goal) {
            TextView t = k.text("Objectif atteint, bravo !", 13, k.good, true);
            t.setPadding(0, k.dp(6), 0, 0);
            parent.addView(t);
        }
    }

    /** Plan de la tournée, arrêts numérotés ; null s'il n'y a aucune position. */
    private RouteMap map(JSONObject t, int height) {
        List<RouteMap.Pin> pins = new ArrayList<>();
        JSONArray stops = t.optJSONArray("deliveries");
        for (int i = 0; stops != null && i < stops.length(); i++) {
            JSONObject s = stops.optJSONObject(i);
            if (s != null && !s.isNull("latitude") && !s.isNull("longitude"))
                pins.add(new RouteMap.Pin(s.optDouble("latitude"), s.optDouble("longitude"), String.valueOf(i + 1)));
        }
        JSONArray track = t.optJSONArray("track");
        if ((track == null || track.length() < 2) && pins.isEmpty()) return null;
        return new RouteMap(k, track, pins, height, prefs.getBoolean("map_tiles", true));
    }

    private View stopRow(JSONObject tour, int index) {
        JSONObject s = tour.optJSONArray("deliveries").optJSONObject(index);
        LinearLayout row = k.horizontal();
        row.setPadding(0, k.dp(8), 0, k.dp(8));
        String kind = s.optString("kind");
        row.addView(k.badge(kindIcon(kind), k.accent));
        LinearLayout col = k.vertical();
        col.setPadding(k.dp(12), 0, k.dp(6), 0);
        String title = s.optString("name").isEmpty() ? (kind.isEmpty() ? "Arrêt" : kind) : s.optString("name");
        col.addView(k.text(title, 15.5f, k.text, true));
        col.addView(k.text("N° " + (index + 1) + " · " + time(s.optString("time")) + (s.optBoolean("waiting") ? " · en attente d'envoi" : ""), 13, k.muted, false));
        if (!s.optString("note").isEmpty()) col.addView(k.text(s.optString("note"), 13.5f, k.muted, false));
        row.addView(col, Kit.weight());
        if (s.optDouble("tip", 0) > 0) row.addView(k.digits("+" + euros(s.optDouble("tip")), 15, k.good));
        if (!s.isNull("latitude") && s.has("latitude")) {
            row.addView(k.iconButton(R.drawable.ic_map, "Voir " + title + " sur la carte", k.muted,
                    () -> openMap(s.optDouble("latitude"), s.optDouble("longitude"), title)));
        }
        if (!s.optBoolean("waiting")) k.tap(col, "Modifier " + title, () -> stopSheet(null, tour, index));
        return row;
    }

    // ------------------------------------------------------------------ onglet Historique

    private void renderHistory() {
        JSONArray history = history();
        if (history.length() == 0) {
            content.addView(k.empty(R.drawable.ic_history, "Aucune tournée terminée", "Tes tournées apparaîtront ici avec leur plan, leurs arrêts et les pourboires."), Kit.fill());
            return;
        }
        List<String> months = new ArrayList<>();
        for (int i = 0; i < history.length(); i++) {
            LocalDate d = localDate(history.optJSONObject(i).optString("start"));
            String key = d == null ? "" : d.toString().substring(0, 7);
            if (!key.isEmpty() && !months.contains(key)) months.add(key);
        }
        if (!months.contains(month)) month = months.isEmpty() ? "" : months.get(0);
        String[] labels = new String[months.size()];
        for (int i = 0; i < labels.length; i++) labels[i] = capitalize(LocalDate.parse(months.get(i) + "-01").format(DateTimeFormatter.ofPattern("MMM yyyy", FR)));
        content.addView(k.chips(labels, months.indexOf(month), i -> { month = months.get(i); render(true); }));
        space(12);

        double km = 0, tips = 0, minutes = 0;
        int stops = 0, tours = 0;
        List<JSONObject> shown = new ArrayList<>();
        for (int i = 0; i < history.length(); i++) {
            JSONObject t = history.optJSONObject(i);
            LocalDate d = localDate(t.optString("start"));
            if (d == null || !d.toString().startsWith(month)) continue;
            shown.add(t);
            tours++;
            km += t.optDouble("distance_km", 0);
            tips += t.optDouble("tips", 0);
            minutes += t.optDouble("duration_min", 0);
            stops += t.optInt("stops");
        }
        LinearLayout sum = k.card();
        sum.addView(k.row(k.figure(String.valueOf(tours), tours > 1 ? "tournées" : "tournée", k.text), k.figure(euros(tips), "pourboires", k.text), k.figure(String.valueOf(stops), "arrêts", k.text)), Kit.fill());
        k.space(sum, 12);
        sum.addView(k.row(k.figure(km(km), "parcourus", k.text), k.figure(String.format(FR, "%.0f h", minutes / 60), "dehors", k.text), new View(this)), Kit.fill());
        content.addView(sum, Kit.fill());

        LocalDate day = null;
        LinearLayout group = null;
        for (JSONObject t : shown) {
            LocalDate d = localDate(t.optString("start"));
            if (group == null || !d.equals(day)) {
                day = d;
                content.addView(k.section(dayTitle(d), null, null));
                group = k.card();
                group.setPadding(k.dp(16), k.dp(6), k.dp(14), k.dp(6));
                content.addView(group, Kit.fill());
            } else group.addView(k.divider());
            group.addView(tourRow(t));
        }
        space(18);
        content.addView(k.button(R.drawable.ic_file_download, "Exporter tout en CSV", Kit.TONAL, () -> exportCsv(history)), Kit.fill());
    }

    private View tourRow(JSONObject t) {
        LinearLayout row = k.horizontal();
        row.setPadding(0, k.dp(10), 0, k.dp(10));
        LinearLayout col = k.vertical();
        String hours = time(t.optString("start")) + " → " + (t.isNull("end") ? "…" : time(t.optString("end")));
        col.addView(k.digits(hours, 16, k.text));
        col.addView(k.text(duration((long) (t.optDouble("duration_min", 0) * 60)) + " · " + km(t.optDouble("distance_km")) + " · " + plural(t.optInt("stops"), "arrêt"), 13.5f, k.muted, false));
        row.addView(col, Kit.weight());
        if (t.optDouble("tips", 0) > 0) {
            TextView tip = k.digits(euros(t.optDouble("tips")), 15.5f, k.good);
            tip.setPadding(0, 0, k.dp(10), 0);
            row.addView(tip);
        }
        row.addView(k.icon(R.drawable.ic_arrow_forward_ios, 14, k.muted));
        k.tap(row, "Tournée de " + hours, () -> tourSheet(t));
        return row;
    }

    private void tourSheet(JSONObject t) {
        LocalDate d = localDate(t.optString("start"));
        Sheet s = new Sheet(k, d == null ? "Tournée" : dayTitle(d));
        s.body.addView(k.text(time(t.optString("start")) + (t.isNull("end") ? "" : " → " + time(t.optString("end")))
                + (t.optBoolean("manual") ? " · démarrée à la main" : " · détectée par le GPS"), 14, k.muted, false));
        k.space(s.body, 12);
        RouteMap map = map(t, 220);
        if (map != null) {
            s.body.addView(map, Kit.fill());
            k.space(s.body, 14);
        }
        double hours = t.optDouble("duration_min", 0) / 60;
        s.body.addView(k.row(k.figure(duration((long) (hours * 3600)), "durée", k.text), k.figure(km(t.optDouble("distance_km")), "parcourus", k.text),
                k.figure(euros(t.optDouble("tips")), "pourboires", k.text)), Kit.fill());
        if (hours > 0.2 && t.optInt("stops") > 0) {
            k.space(s.body, 8);
            s.body.addView(k.text(String.format(FR, "%.1f arrêts/h · %s/h de pourboires", t.optInt("stops") / hours, euros(round2(t.optDouble("tips", 0) / hours))), 13.5f, k.muted, false));
        }

        JSONArray stops = t.optJSONArray("deliveries");
        int entered = stops == null ? 0 : stops.length();
        s.body.addView(k.section(plural(t.optInt("stops"), "arrêt"), null, null));
        for (int i = 0; i < entered; i++) {
            if (i > 0) s.body.addView(k.divider());
            s.body.addView(stopRow(t, i));
        }
        int auto = t.optInt("stops") - entered;
        if (auto > 0) s.body.addView(k.text((entered > 0 ? "+ " : "") + plural(auto, "arrêt") + (auto > 1 ? " repérés" : " repéré") + " par le GPS, sans détail", 13.5f, k.muted, false));
        s.footer(k.button(R.drawable.ic_share, "Partager", Kit.TONAL, () -> shareTour(t)),
                k.button(R.drawable.ic_more_horiz, "Plus", Kit.TONAL, () -> { s.dialog.dismiss(); tourOptions(t); }));
        s.show();
    }

    private void tourOptions(JSONObject t) {
        Sheet s = new Sheet(k, "Tournée de " + time(t.optString("start")));
        s.option(R.drawable.ic_route, "Exporter en GPX", "Pour Google Earth, Strava ou une autre appli de cartes", k.accent, () -> exportGpx(t));
        JSONObject latest = history().optJSONObject(0);
        if (latest != null && latest.optString("start").equals(t.optString("start"))) {
            s.option(R.drawable.ic_home, "C'était un trajet maison ↔ travail", "La retire des tournées et la compte dans les trajets", k.accent,
                    () -> Sheet.confirm(k, "Reclasser en trajet ?", "Cette tournée quittera l'historique, et ses kilomètres passeront dans les trajets maison ↔ travail.",
                            "Reclasser", false, () -> changeTour(t, -1, "reclassify_last_tour", new JSONObject(), "Tournée reclassée en trajet")));
        }
        s.option(R.drawable.ic_delete, "Supprimer la tournée", "Elle disparaît aussi des totaux", k.bad,
                () -> Sheet.confirm(k, "Supprimer cette tournée ?", dateTime(t.optString("start")) + " · " + km(t.optDouble("distance_km")) + " · "
                        + plural(t.optInt("stops"), "arrêt") + "\nElle sera effacée de Home Assistant, sans retour possible.", "Supprimer", true,
                        () -> changeTour(t, -1, "delete_tour", new JSONObject(), "Tournée supprimée")));
        s.show();
    }

    private void shareTour(JSONObject t) {
        share("Tournée du " + dateTime(t.optString("start")) + "\n"
                + "Durée : " + duration((long) (t.optDouble("duration_min", 0) * 60)) + "\n"
                + "Distance : " + km(t.optDouble("distance_km")) + "\n"
                + "Arrêts : " + t.optInt("stops") + "\n"
                + "Pourboires : " + euros(t.optDouble("tips")));
    }

    private void share(String text) {
        open(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "Partager"), "Partage impossible");
    }

    private void exportGpx(JSONObject t) {
        setStatus("Préparation du GPX…", k.muted);
        io.execute(() -> {
            try {
                JSONArray history = action("get_tours", new JSONObject().put("limit", HISTORY_LIMIT), true).optJSONArray("history");
                int index = -1;
                for (int i = 0; history != null && i < history.length(); i++) if (history.getJSONObject(i).optString("start").equals(t.optString("start"))) index = i;
                if (index < 0) throw new HttpException(0, "Cette tournée n'existe plus dans Home Assistant.");
                JSONObject got = action("export_gpx", new JSONObject().put("tour_index", index), true);
                String gpx = got == null ? "" : got.optString("gpx");
                if (gpx.isEmpty()) throw new HttpException(0, "Aucun trajet GPS pour cette tournée.");
                ui.post(() -> {
                    if (!canShowUi()) return;
                    setStatus("", k.muted);
                    pendingGpx = gpx;
                    pendingGpxName = got.optString("filename", "ma-tournee.gpx");
                    document(Intent.ACTION_CREATE_DOCUMENT, REQ_EXPORT_GPX);
                });
            } catch (Exception e) { failed(e); }
        });
    }

    // ------------------------------------------------------------------ onglet Statistiques

    private void renderStats() {
        String[] ranges = {"7 jours", "30 jours", "12 mois"};
        String[] metrics = {"Pourboires", "Arrêts", "Kilomètres", "Heures"};
        content.addView(k.segmented(ranges, statRange, i -> { statRange = i; render(true); }), Kit.fill());
        space(12);
        content.addView(k.chips(metrics, statMetric, i -> { statMetric = i; render(true); }));
        space(12);

        LocalDate today = LocalDate.now();
        boolean yearly = statRange == 2;
        int n = statRange == 0 ? 7 : statRange == 1 ? 30 : 12;
        double[] values = new double[n];
        String[] labels = new String[n], names = new String[n];
        LocalDate firstMonth = today.withDayOfMonth(1).minusMonths(11);
        for (int i = 0; i < n; i++) {
            LocalDate d = yearly ? firstMonth.plusMonths(i) : today.minusDays(n - 1 - i);
            labels[i] = yearly ? d.format(DateTimeFormatter.ofPattern("MMM", FR)).substring(0, 1).toUpperCase(FR)
                    : n == 7 ? d.format(DateTimeFormatter.ofPattern("EEE", FR)).replace(".", "") : (n - 1 - i) % 7 == 0 ? d.format(DateTimeFormatter.ofPattern("d/MM")) : "";
            names[i] = d.format(DateTimeFormatter.ofPattern(yearly ? "MMMM yyyy" : "EEEE d MMMM", FR));
        }
        List<JSONObject> tours = new ArrayList<>();
        JSONArray history = history();
        for (int i = 0; i < history.length(); i++) tours.add(history.optJSONObject(i));
        JSONObject cur = current();
        if (cur != null) tours.add(cur);

        double tips = 0, km = 0, minutes = 0, deliveryTips = 0;
        int stops = 0, count = 0, deliveries = 0, tipped = 0;
        Map<LocalDate, Double> byDay = new HashMap<>();
        double[] weekTips = new double[7];
        Set<LocalDate> worked = new HashSet<>();
        for (JSONObject t : tours) {
            LocalDate d = localDate(t.optString("start"));
            if (d == null) continue;
            int i = yearly ? (int) ChronoUnit.MONTHS.between(firstMonth, d.withDayOfMonth(1)) : n - 1 - (int) ChronoUnit.DAYS.between(d, today);
            if (i < 0 || i >= n) continue;
            double tTips = t.optDouble("tips", 0), tKm = t.optDouble("distance_km", 0), tMin = t.optDouble("duration_min", 0);
            values[i] += statMetric == 0 ? tTips : statMetric == 1 ? t.optInt("stops") : statMetric == 2 ? tKm : tMin / 60;
            count++;
            tips += tTips;
            km += tKm;
            minutes += tMin;
            stops += t.optInt("stops");
            byDay.put(d, (byDay.containsKey(d) ? byDay.get(d) : 0) + tTips);
            worked.add(d);
            weekTips[d.getDayOfWeek().getValue() - 1] += tTips;
            JSONArray list = t.optJSONArray("deliveries");
            for (int j = 0; list != null && j < list.length(); j++) {
                JSONObject s = list.optJSONObject(j);
                if (!KINDS[0].equalsIgnoreCase(s.optString("kind", KINDS[0]))) continue;
                deliveries++;
                deliveryTips += s.optDouble("tip", 0);
                if (s.optDouble("tip", 0) > 0) tipped++;
            }
        }
        Charts.Format format = statMetric == 0 ? v -> euros(round2(v)) : statMetric == 1 ? v -> plural((int) Math.round(v), "arrêt")
                : statMetric == 2 ? MainActivity::km : v -> duration(Math.round(v * 3600));
        LinearLayout chart = k.card();
        chart.addView(new Charts.Bars(k, values, labels, names, k.accent, format), Kit.fill());
        content.addView(chart, Kit.fill());
        if (count == 0) {
            space(12);
            content.addView(k.text("Aucune tournée sur cette période.", 14, k.muted, false));
            return;
        }

        double hours = minutes / 60;
        content.addView(k.section("Bilan", "Partager", shareSummary(tips, stops, km, minutes, count, ranges[statRange])));
        content.addView(k.row(k.stat(R.drawable.ic_euro, euros(round2(tips)), "de pourboires", k.good),
                k.stat(R.drawable.ic_schedule, hours < 0.1 ? "—" : euros(round2(tips / hours)), "de pourboire par heure", k.good)), Kit.fill());
        space(8);
        content.addView(k.row(k.stat(R.drawable.ic_location_on, String.valueOf(stops), "arrêts", k.accent),
                k.stat(R.drawable.ic_bolt, hours < 0.1 ? "—" : String.format(FR, "%.1f", stops / hours), "arrêts par heure", k.accent)), Kit.fill());
        space(8);
        content.addView(k.row(k.stat(R.drawable.ic_route, km(km), "en " + plural(count, "tournée"), k.accent),
                k.stat(R.drawable.ic_schedule, duration(Math.round(minutes * 60 / worked.size())), "dehors par jour travaillé", k.warn)), Kit.fill());

        content.addView(k.section("À retenir", null, null));
        LinearLayout facts = k.card();
        LocalDate best = null;
        for (Map.Entry<LocalDate, Double> e : byDay.entrySet()) if (best == null || e.getValue() > byDay.get(best)) best = e.getKey();
        boolean first = true;
        if (best != null && byDay.get(best) > 0) {
            fact(facts, R.drawable.ic_emoji_events, "Meilleur jour", capitalize(best.format(DateTimeFormatter.ofPattern("EEE d MMM", FR))) + " · " + euros(round2(byDay.get(best))), true);
            first = false;
        }
        if (statRange > 0) {
            // Moyenne par jour travaillé : un jour de repos ne pénalise pas.
            int[] days = new int[7];
            for (LocalDate d : worked) days[d.getDayOfWeek().getValue() - 1]++;
            int top = -1;
            for (int i = 0; i < 7; i++) if (days[i] > 0 && (top < 0 || weekTips[i] / days[i] > weekTips[top] / days[top])) top = i;
            if (top >= 0 && weekTips[top] > 0) {
                fact(facts, R.drawable.ic_event, "Jour qui rapporte le plus", capitalize(DayOfWeek.of(top + 1).getDisplayName(TextStyle.FULL, FR)) + " · " + euros(round2(weekTips[top] / days[top])) + " en moyenne", first);
                first = false;
            }
        }
        if (deliveries > 0) {
            fact(facts, R.drawable.ic_local_shipping, "Pourboire moyen", euros(round2(deliveryTips / deliveries)) + " par livraison · " + Math.round(100.0 * tipped / deliveries) + " % en laissent un", first);
            first = false;
        }
        double wh = data.optDouble("consumption_wh_km", 0);
        if (wh > 0 && km > 0) fact(facts, R.drawable.ic_two_wheeler, "Énergie du scooter", String.format(FR, "%.1f kWh estimés", km * wh / 1000), first);
        content.addView(facts, Kit.fill());
        if (data.optInt("history_total") > history.length()) {
            space(10);
            content.addView(k.text("Calculé sur les " + history.length() + " dernières tournées.", 12.5f, k.muted, false));
        }
    }

    private Runnable shareSummary(double tips, int stops, double km, double minutes, int tours, String range) {
        return () -> share("Mon bilan sur " + range + "\n" + plural(tours, "tournée") + ", " + plural(stops, "arrêt") + "\n"
                + km(km) + " en " + duration(Math.round(minutes * 60)) + "\n" + euros(round2(tips)) + " de pourboires");
    }

    private void fact(LinearLayout parent, int icon, String label, String value, boolean first) {
        if (!first) parent.addView(k.divider());
        LinearLayout row = k.horizontal();
        row.setPadding(0, k.dp(9), 0, k.dp(9));
        row.addView(k.badge(icon, k.accent));
        LinearLayout col = k.vertical();
        col.setPadding(k.dp(12), 0, 0, 0);
        col.addView(k.text(label, 13, k.muted, false));
        col.addView(k.text(value, 15.5f, k.text, true));
        row.addView(col, Kit.weight());
        parent.addView(row, Kit.fill());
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
        if (tab == CLIENTS) render(true);
    }

    private static String clientInfo(JSONObject c) {
        StringBuilder sb = new StringBuilder(c.optString("address"));
        if (!c.optString("codes").isEmpty()) sb.append(sb.length() > 0 ? "\n" : "").append("Codes : ").append(c.optString("codes"));
        if (!c.optString("note").isEmpty()) sb.append(sb.length() > 0 ? "\n" : "").append(c.optString("note"));
        return sb.toString();
    }

    private void renderClients() {
        content.addView(k.button(R.drawable.ic_person_add, "Nouveau client", Kit.PRIMARY, () -> editClient(null, null)), Kit.fill());
        EditText search = k.field(content, plural(clients.size(), "client"), clientQuery, InputType.TYPE_CLASS_TEXT);
        search.setHint("Nom, adresse, numéro ou code");
        space(10);
        LinearLayout list = k.vertical();
        ClientCallback detail = c -> clientSheet(c.optString("id"));
        content.addView(k.liveChips(new String[]{"Par nom", "Récents", "Meilleurs pourboires"}, clientSort, i -> {
            clientSort = i;
            clientLimit = CLIENT_PAGE;
            fillClients(list, detail);
        }));
        space(12);
        fillClients(list, detail);
        onTextChange(search, q -> {
            clientQuery = q;
            clientLimit = CLIENT_PAGE;
            fillClients(list, detail);
        });
        content.addView(list, Kit.fill());

        content.addView(k.section("Contacts du téléphone", null, null));
        content.addView(k.row(k.button(R.drawable.ic_person_add, "Importer", Kit.TONAL, () -> withContacts(this::importContacts)),
                k.button(R.drawable.ic_refresh, "Synchroniser", Kit.TONAL, this::syncSheet)), Kit.fill());
        space(10);
        content.addView(k.text(contactsStatus(), 12.5f, k.muted, false));

        content.addView(k.section("Sauvegarde", null, null));
        content.addView(k.row(k.button(R.drawable.ic_file_upload, "Sauvegarder", Kit.TONAL, () -> Sheet.confirm(k, "Sauvegarder les clients ?",
                "Le fichier exporté n'est pas chiffré : il contient les coordonnées et les codes d'immeuble. Range-le dans un endroit privé.",
                "Choisir où", false, () -> document(Intent.ACTION_CREATE_DOCUMENT, REQ_BACKUP))),
                k.button(R.drawable.ic_file_download, "Restaurer", Kit.TONAL, () -> document(Intent.ACTION_OPEN_DOCUMENT, REQ_RESTORE))), Kit.fill());
        space(10);
        content.addView(k.button(R.drawable.ic_delete, "Supprimer plusieurs clients", Kit.DANGER, this::deleteClients), Kit.fill());
        space(10);
        content.addView(k.text("Le carnet reste chiffré sur ce téléphone. Il est effacé si tu désinstalles l'appli : pense à le sauvegarder.", 12.5f, k.muted, false));
    }

    private void fillClients(LinearLayout holder, ClientCallback onClick) {
        holder.removeAllViews();
        List<JSONObject> found = clients.search(clientQuery);
        if (found.isEmpty()) {
            holder.addView(k.empty(R.drawable.ic_group, clients.size() == 0 ? "Aucun client pour l'instant" : "Aucun client trouvé",
                    clients.size() == 0 ? "Ajoute-les ici pour retrouver adresse, codes et pourboires." : "Essaie un autre nom, une rue ou un numéro."), Kit.fill());
            return;
        }
        if (clientSort == 1) found.sort((a, b) -> ClientBook.lastVisit(b).compareTo(ClientBook.lastVisit(a)));
        if (clientSort == 2) found.sort((a, b) -> Double.compare(ClientBook.tips(b), ClientBook.tips(a)));
        LinearLayout list = k.card();
        list.setPadding(k.dp(16), k.dp(6), k.dp(14), k.dp(6));
        for (int i = 0; i < Math.min(clientLimit, found.size()); i++) {
            JSONObject c = found.get(i);
            if (i > 0) list.addView(k.divider());
            LinearLayout row = k.horizontal();
            row.setPadding(0, k.dp(10), 0, k.dp(10));
            TextView initial = k.text(c.optString("name").substring(0, 1).toUpperCase(FR), 17, k.accent, true);
            initial.setGravity(Gravity.CENTER);
            initial.setBackground(k.round(k.accentSoft, 14));
            row.addView(initial, new LinearLayout.LayoutParams(k.dp(42), k.dp(42)));
            LinearLayout col = k.vertical();
            col.setPadding(k.dp(12), 0, k.dp(8), 0);
            col.addView(k.text(c.optString("name"), 15.5f, k.text, true));
            String sub = c.optString("address").isEmpty() ? c.optString("phone") : c.optString("address");
            if (!sub.isEmpty()) {
                TextView t = k.text(sub, 13.5f, k.muted, false);
                t.setSingleLine(true);
                t.setEllipsize(TextUtils.TruncateAt.END);
                col.addView(t);
            }
            row.addView(col, Kit.weight());
            int visits = c.optJSONArray("visits").length();
            if (visits > 0) {
                LinearLayout right = k.vertical();
                right.setGravity(Gravity.END);
                TextView tips = k.digits(euros(ClientBook.tips(c)), 15, k.good);
                tips.setGravity(Gravity.END);
                right.addView(tips);
                right.addView(k.text(plural(visits, "livraison"), 12.5f, k.muted, false));
                row.addView(right, Kit.wrap());
            }
            k.tap(row, c.optString("name"), () -> onClick.done(c));
            list.addView(row, Kit.fill());
        }
        holder.addView(list, Kit.fill());
        if (found.size() > clientLimit) {
            k.space(holder, 10);
            holder.addView(k.button(R.drawable.ic_expand_more, "Afficher plus (" + (found.size() - clientLimit) + ")", Kit.TONAL, () -> {
                clientLimit += CLIENT_PAGE;
                fillClients(holder, onClick);
            }), Kit.fill());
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
        String before = clientQuery;
        clientQuery = "";
        clientLimit = CLIENT_PAGE;
        Sheet s = new Sheet(k, "Choisir un client");
        EditText search = k.field(s.body, "Rechercher", null, InputType.TYPE_CLASS_TEXT);
        search.setHint("Nom, adresse, numéro ou code");
        k.space(s.body, 12);
        LinearLayout list = k.vertical();
        s.body.addView(list, Kit.fill());
        ClientCallback chosen = c -> { s.dialog.dismiss(); cb.done(c); };
        fillClients(list, chosen);
        onTextChange(search, q -> { clientQuery = q; clientLimit = CLIENT_PAGE; fillClients(list, chosen); });
        s.dialog.setOnDismissListener(d -> clientQuery = before);
        s.footer(k.button(R.drawable.ic_person_add, "Nouveau client", Kit.TONAL, () -> { s.dialog.dismiss(); editClient(null, cb); }));
        s.show();
    }

    private void editClient(JSONObject client, ClientCallback onSaved) {
        Sheet s = new Sheet(k, client == null ? "Nouveau client" : "Modifier le client");
        int caps = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS;
        String[] labels = {"Nom", "Téléphone", "Adresse", "Codes : portail, immeuble, étage", "Note"};
        int[] types = {caps, InputType.TYPE_CLASS_PHONE, caps | InputType.TYPE_TEXT_VARIATION_POSTAL_ADDRESS,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, Sheet.LONG_TEXT};
        EditText[] fields = new EditText[labels.length];
        for (int i = 0; i < labels.length; i++) {
            fields[i] = k.field(s.body, labels[i], client == null ? null : client.optString(ClientBook.FIELDS[i]), types[i]);
        }
        k.space(s.body, 12);
        s.body.addView(k.text("Ces infos restent chiffrées sur ce téléphone. Demande l'accord du client avant de les noter.", 12.5f, k.muted, false));
        s.footer(k.button(0, "Annuler", Kit.TONAL, s.dialog::dismiss), k.button(R.drawable.ic_check, "Enregistrer", Kit.PRIMARY, () -> {
            if (fields[0].getText().toString().trim().isEmpty()) { fields[0].setError("Obligatoire"); return; }
            try {
                JSONObject values = new JSONObject();
                if (client != null) values.put("id", client.optString("id"));
                for (int i = 0; i < fields.length; i++) values.put(ClientBook.FIELDS[i], fields[i].getText().toString());
                JSONObject saved = clients.save(values);
                saveClients();
                autoSyncContacts(0);
                s.dialog.dismiss();
                if (onSaved != null) onSaved.done(saved);
                else clientSheet(saved.optString("id"));
            } catch (Exception e) { toast(e.getMessage()); }
        }));
        s.show();
    }

    private void clientSheet(String id) {
        JSONObject c = clients.find(id);
        if (c == null) return;
        Sheet s = new Sheet(k, c.optString("name"));
        String phone = c.optString("phone"), address = c.optString("address");
        List<View> actions = new ArrayList<>();
        if (!phone.isEmpty()) {
            actions.add(k.button(R.drawable.ic_call, "Appeler", Kit.PRIMARY, () -> open(new Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", phone, null)), "Aucune appli de téléphone")));
            actions.add(k.button(R.drawable.ic_sms, "SMS", Kit.TONAL, () -> smsSheet(c)));
        }
        if (!actions.isEmpty()) {
            s.body.addView(k.row(actions.toArray(new View[0])), Kit.fill());
            k.space(s.body, 8);
        }
        boolean placed = !Double.isNaN(c.optDouble("lat", Double.NaN));
        if (!address.isEmpty() || placed) {
            s.body.addView(k.button(R.drawable.ic_navigation, "Itinéraire", actions.isEmpty() ? Kit.PRIMARY : Kit.TONAL, () -> {
                if (!address.isEmpty()) open(new Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(address))), "Aucune appli de cartes");
                else openMap(c.optDouble("lat"), c.optDouble("lon"), c.optString("name"));
            }), Kit.fill());
        }
        k.space(s.body, 6);
        info(s, R.drawable.ic_call, phone);
        info(s, R.drawable.ic_location_on, address);
        info(s, R.drawable.ic_key, c.optString("codes"));
        info(s, R.drawable.ic_notes, c.optString("note"));

        JSONArray visits = c.optJSONArray("visits");
        s.body.addView(k.section("Livraisons", null, null));
        if (visits.length() == 0) s.body.addView(k.text("Choisis ce client en ajoutant un arrêt pour garder l'historique de ses pourboires.", 14, k.muted, false));
        else {
            double tips = ClientBook.tips(c);
            s.body.addView(k.row(k.figure(String.valueOf(visits.length()), "livraisons", k.text), k.figure(euros(tips), "pourboires", k.text),
                    k.figure(euros(round2(tips / visits.length())), "en moyenne", k.text)), Kit.fill());
            k.space(s.body, 8);
            for (int i = visits.length() - 1; i >= Math.max(0, visits.length() - 15); i--) {
                JSONObject visit = visits.optJSONObject(i);
                double tip = visit.optDouble("tip", 0);
                LinearLayout row = k.horizontal();
                row.setPadding(0, k.dp(7), 0, k.dp(7));
                row.addView(k.text(visitDate(visit), 14, k.muted, false), Kit.weight());
                row.addView(k.digits(tip > 0 ? "+" + euros(tip) : "—", 14, tip > 0 ? k.good : k.muted));
                s.body.addView(row, Kit.fill());
            }
        }
        k.space(s.body, 10);
        if (c.optString("contact").isEmpty()) s.body.addView(k.button(R.drawable.ic_contacts, "Enregistrer dans mes contacts", Kit.GHOST, () -> addToContacts(c)), Kit.fill());
        else s.body.addView(k.text("Relié à un contact du téléphone", 12.5f, k.muted, false));
        s.footer(k.button(R.drawable.ic_delete, "Supprimer", Kit.DANGER, () -> Sheet.confirm(k, "Supprimer " + c.optString("name") + " ?",
                "Ses infos et son historique seront effacés de l'appli. Un contact déjà enregistré dans le téléphone n'est pas touché.", "Supprimer", true,
                () -> { s.dialog.dismiss(); clients.remove(id); saveClients(); })),
                k.button(R.drawable.ic_edit, "Modifier", Kit.TONAL, () -> { s.dialog.dismiss(); editClient(c, null); }));
        s.show();
    }

    private void info(Sheet s, int icon, String value) {
        if (value.isEmpty()) return;
        LinearLayout row = k.horizontal();
        row.setPadding(k.dp(4), k.dp(8), 0, k.dp(8));
        row.addView(k.icon(icon, 20, k.muted));
        TextView t = k.text(value, 15.5f, k.text, false);
        t.setPadding(k.dp(14), 0, 0, 0);
        t.setTextIsSelectable(true);
        row.addView(t, Kit.weight());
        s.body.addView(row, Kit.fill());
    }

    /** Messages prêts à envoyer : l'appli SMS s'ouvre, rien ne part sans validation. */
    private void smsSheet(JSONObject c) {
        String[] messages = {"Bonjour, c'est votre livreur, j'arrive dans 5 minutes.", "Bonjour, c'est votre livreur, je suis en bas de chez vous.",
                "Bonjour, c'est votre livreur. Quel est le code d'entrée, s'il vous plaît ?", "Bonjour, c'est votre livreur, j'ai un peu de retard. Merci de votre patience !"};
        String[] titles = {"J'arrive dans 5 minutes", "Je suis en bas", "Demander le code", "J'ai du retard"};
        int[] icons = {R.drawable.ic_two_wheeler, R.drawable.ic_location_on, R.drawable.ic_key, R.drawable.ic_schedule};
        Sheet s = new Sheet(k, "SMS à " + c.optString("name"));
        for (int i = 0; i < messages.length; i++) {
            String m = messages[i];
            s.option(icons[i], titles[i], m, k.accent, () -> open(new Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(c.optString("phone")))).putExtra("sms_body", m), "Aucune appli de SMS"));
        }
        s.option(R.drawable.ic_edit, "Écrire autre chose", null, k.accent,
                () -> open(new Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(c.optString("phone")))), "Aucune appli de SMS"));
        s.show();
    }

    private static String visitDate(JSONObject visit) {
        OffsetDateTime t = parseDateTime(visit.optString("time"));
        return t == null ? "—" : t.atZoneSameInstant(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm", FR));
    }

    /** Ouvre la fiche « nouveau contact » préremplie : aucune permission d'accès aux contacts. */
    // ------------------------------------------------------------------ contacts du téléphone

    private boolean contactsAllowed() {
        return checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
                && checkSelfPermission(Manifest.permission.WRITE_CONTACTS) == PackageManager.PERMISSION_GRANTED;
    }

    private void withContacts(Runnable then) {
        if (contactsAllowed()) { then.run(); return; }
        pendingContactsAction = then;
        requestPermissions(new String[]{Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS}, REQ_CONTACTS);
    }

    private String contactsStatus() {
        int linked = 0;
        for (JSONObject c : clients.all()) if (!c.optString("contact").isEmpty()) linked++;
        long at = prefs.getLong("contacts_at", 0);
        if (at == 0) return "Choisis les contacts à ajouter au carnet, puis garde les deux à jour.";
        return plural(linked, "client") + (linked > 1 ? " reliés" : " relié") + " · dernière synchro "
                + Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("d MMM à HH:mm", FR))
                + (prefs.getBoolean("contacts_auto", false) ? " · automatique" : "");
    }

    private void importContacts() {
        toast("Lecture des contacts…");
        io.execute(() -> {
            try {
                List<ContactSync.Entry> all = new PhoneContacts(getContentResolver()).read();
                ui.post(() -> { if (canShowUi()) pickContacts(ContactSync.candidates(all, clients.all()), all.size()); });
            } catch (Exception e) {
                ui.post(() -> { if (canShowUi()) toast("Contacts illisibles : " + e.getMessage()); });
            }
        });
    }

    private void pickContacts(List<ContactSync.Entry> list, int total) {
        if (list.isEmpty()) { toast(total == 0 ? "Aucun contact dans le téléphone" : "Tous tes contacts sont déjà dans le carnet"); return; }
        List<Choice> choices = new ArrayList<>();
        for (ContactSync.Entry e : list) {
            String phone = e.get("phone", "");
            choices.add(new Choice(e, e.name.isEmpty() ? phone : e.name, e.address.isEmpty() ? phone : phone.isEmpty() ? e.address : phone + " · " + e.address,
                    e.name + " " + e.address + " " + e.note, TextUtils.join(" ", e.phones.keySet()), !e.address.isEmpty()));
        }
        pickMany("Importer des contacts", plural(list.size(), "contact") + (list.size() > 1 ? " proposés" : " proposé")
                + ". Les doublons et ceux déjà dans le carnet sont masqués. Coche seulement tes clients.", "Avec adresse", "Importer", false, choices, chosen -> {
            int added = 0;
            try {
                for (Choice c : chosen) { clients.save(ContactSync.client((ContactSync.Entry) c.what)); added++; }
            } catch (Exception e) { toast(e.getMessage()); }
            prefs.edit().putLong("contacts_at", System.currentTimeMillis()).apply();
            saveClients();
            toast(plural(added, "client") + (added > 1 ? " ajoutés" : " ajouté"));
            if (!prefs.contains("contacts_auto")) syncSheet();
        });
    }

    private void deleteClients() {
        if (clients.size() == 0) { toast("Le carnet est déjà vide"); return; }
        List<Choice> choices = new ArrayList<>();
        for (JSONObject c : clients.search("")) {
            int visits = c.optJSONArray("visits").length();
            String sub = c.optString("address").isEmpty() ? c.optString("phone") : c.optString("address");
            choices.add(new Choice(c, c.optString("name"), visits > 0 ? plural(visits, "livraison") + (sub.isEmpty() ? "" : " · " + sub) : sub,
                    c.optString("name") + " " + c.optString("address") + " " + c.optString("codes") + " " + c.optString("note"), c.optString("phone"), visits == 0));
        }
        pickMany("Supprimer des clients", "Coche ceux à effacer du carnet. Les contacts du téléphone ne sont pas touchés.", "Jamais livrés", "Supprimer", true, choices, chosen -> {
            int visited = 0;
            for (Choice c : chosen) if (!c.special) visited++;
            Sheet.confirm(k, "Supprimer " + plural(chosen.size(), "client") + " ?", (visited > 0 ? "Dont " + visited + " avec un historique de livraisons et de pourboires. " : "")
                    + "C'est définitif : fais d'abord une sauvegarde si tu as un doute.", "Supprimer", true, () -> {
                for (Choice c : chosen) clients.remove(((JSONObject) c.what).optString("id"));
                saveClients();
                toast(plural(chosen.size(), "client") + (chosen.size() > 1 ? " supprimés" : " supprimé"));
            });
        });
    }

    /** Une ligne à cocher ; « special » répond au filtre du milieu. */
    private static final class Choice {
        final Object what;
        final String title, sub, text, phones;
        final boolean special;

        Choice(Object what, String title, String sub, String text, String phones, boolean special) {
            this.what = what;
            this.title = title;
            this.sub = sub;
            this.text = ClientBook.fold(text);
            this.phones = phones.replaceAll("[^0-9 ]", "");
            this.special = special;
        }
    }

    private interface Chosen { void done(List<Choice> chosen); }

    /** Liste à cocher avec recherche, filtre et « Tout cocher » sur ce qui est affiché. */
    private void pickMany(String title, String intro, String special, String verb, boolean danger, List<Choice> list, Chosen then) {
        Sheet s = new Sheet(k, title);
        s.body.addView(k.text(intro, 14, k.muted, false));
        Set<Choice> chosen = new HashSet<>();
        String[] query = {""};
        int[] filter = {0}, limit = {CLIENT_PAGE};
        LinearLayout rows = k.vertical();
        LinearLayout tools = k.horizontal();
        TextView[] action = new TextView[1];
        Runnable[] fill = new Runnable[1];
        fill[0] = () -> {
            List<Choice> shown = new ArrayList<>();
            String q = ClientBook.fold(query[0]), digits = ContactSync.key(query[0]);
            for (Choice c : list) {
                if (filter[0] == 1 && !c.special || filter[0] == 2 && !chosen.contains(c)) continue;
                if (q.isEmpty() || c.text.contains(q) || digits.length() >= 3 && c.phones.replace(" ", "").contains(digits)) shown.add(c);
            }
            boolean every = !shown.isEmpty() && chosen.containsAll(shown);
            tools.removeAllViews();
            tools.addView(k.text(plural(shown.size(), "fiche"), 13.5f, k.muted, false), Kit.weight());
            if (!shown.isEmpty()) tools.addView(k.small(every ? "Tout décocher" : "Tout cocher", k.accent, () -> {
                if (every) chosen.removeAll(shown); else chosen.addAll(shown);
                fill[0].run();
            }));
            rows.removeAllViews();
            for (int i = 0; i < Math.min(limit[0], shown.size()); i++) {
                Choice c = shown.get(i);
                if (i > 0) rows.addView(k.divider());
                LinearLayout row = k.horizontal();
                row.setPadding(0, k.dp(6), 0, k.dp(6));
                CheckBox box = new CheckBox(this);
                box.setButtonTintList(ColorStateList.valueOf(danger ? k.bad : k.accent));
                box.setChecked(chosen.contains(c));
                box.setClickable(false);
                box.setFocusable(false);
                row.addView(box);
                LinearLayout col = k.vertical();
                col.setPadding(k.dp(8), 0, 0, 0);
                col.addView(k.text(c.title, 15.5f, k.text, true));
                if (!c.sub.isEmpty()) {
                    TextView t = k.text(c.sub, 13, k.muted, false);
                    t.setSingleLine(true);
                    t.setEllipsize(TextUtils.TruncateAt.END);
                    col.addView(t);
                }
                row.addView(col, Kit.weight());
                k.tap(row, c.title, () -> {
                    if (!chosen.remove(c)) chosen.add(c);
                    box.setChecked(chosen.contains(c));
                    action[0].setText(verb + " " + chosen.size());
                });
                rows.addView(row, Kit.fill());
            }
            if (shown.size() > limit[0]) rows.addView(k.button(R.drawable.ic_expand_more, "Afficher plus (" + (shown.size() - limit[0]) + ")", Kit.TONAL, () -> {
                limit[0] += CLIENT_PAGE;
                fill[0].run();
            }), Kit.fill());
            action[0].setText(verb + " " + chosen.size());
        };
        EditText search = k.field(s.body, "Rechercher", null, InputType.TYPE_CLASS_TEXT);
        search.setHint("Nom, rue, numéro ou note");
        k.space(s.body, 10);
        s.body.addView(k.liveChips(new String[]{"Tous", special, "Cochés"}, 0, i -> { filter[0] = i; limit[0] = CLIENT_PAGE; fill[0].run(); }));
        k.space(s.body, 8);
        s.body.addView(tools, Kit.fill());
        s.body.addView(rows, Kit.fill());
        LinearLayout go = k.button(danger ? R.drawable.ic_delete : R.drawable.ic_check, verb + " 0", danger ? Kit.DANGER : Kit.PRIMARY, () -> {
            if (chosen.isEmpty()) { toast("Coche au moins une fiche"); return; }
            List<Choice> picked = new ArrayList<>();
            for (Choice c : list) if (chosen.contains(c)) picked.add(c);
            s.dialog.dismiss();
            then.done(picked);
        });
        action[0] = (TextView) go.getChildAt(1);
        s.footer(k.button(0, "Annuler", Kit.TONAL, s.dialog::dismiss), go);
        fill[0].run();
        onTextChange(search, q -> { query[0] = q; limit[0] = CLIENT_PAGE; fill[0].run(); });
        s.show();
    }

    private void syncSheet() {
        Sheet s = new Sheet(k, "Synchroniser les contacts");
        s.body.addView(k.text("Nom, numéro et adresse passent dans les deux sens entre le carnet et les contacts reliés. "
                + "Un client est relié à son contact par son numéro.", 14.5f, k.text, false));
        k.space(s.body, 6);
        s.body.addView(k.text("• Les codes, notes et pourboires restent dans l'appli.\n• Rien n'est supprimé, ni ici ni dans le téléphone.\n"
                + "• Changé des deux côtés : l'appli l'emporte.\n• Tes autres contacts ne sont pas ajoutés au carnet.", 13.5f, k.muted, false));
        boolean[] auto = {prefs.getBoolean("contacts_auto", true)}, create = {prefs.getBoolean("contacts_create", false)};
        s.body.addView(k.section("Quand", null, null));
        s.body.addView(k.liveSegmented(new String[]{"Automatique", "À la main"}, auto[0] ? 0 : 1, i -> auto[0] = i == 0));
        s.body.addView(k.section("Clients absents du téléphone", null, null));
        s.body.addView(k.liveSegmented(new String[]{"Laisser", "Créer le contact"}, create[0] ? 1 : 0, i -> create[0] = i == 1));
        TextView t = k.text("Tes contacts peuvent être copiés sur ton compte Google ou Samsung.", 12.5f, k.muted, false);
        t.setPadding(k.dp(4), k.dp(8), 0, 0);
        s.body.addView(t);
        s.footer(k.button(R.drawable.ic_refresh, "Enregistrer et synchroniser", Kit.PRIMARY, () -> {
            s.dialog.dismiss();
            withContacts(() -> {
                prefs.edit().putBoolean("contacts_auto", auto[0]).putBoolean("contacts_create", create[0]).apply();
                syncContacts(true);
            });
        }));
        s.show();
    }

    private void autoSyncContacts(long minimum) {
        if (!prefs.getBoolean("contacts_auto", false) || !contactsAllowed()) return;
        if (System.currentTimeMillis() - prefs.getLong("contacts_at", 0) >= minimum) syncContacts(false);
    }

    private void syncContacts(boolean manual) {
        if (syncingContacts || io.isShutdown()) return;
        syncingContacts = true;
        if (manual) toast("Synchronisation…");
        PhoneContacts phone = new PhoneContacts(getContentResolver());
        boolean create = prefs.getBoolean("contacts_create", false);
        io.execute(() -> {
            try {
                List<ContactSync.Entry> entries = phone.read();
                ui.post(() -> applyContacts(phone, entries, create, manual));
            } catch (Exception e) { contactsFailed(e, manual); }
        });
    }

    /** Le carnet n'est modifié que sur le fil principal, le téléphone que sur celui d'arrière-plan. */
    private void applyContacts(PhoneContacts phone, List<ContactSync.Entry> entries, boolean create, boolean manual) {
        if (!canShowUi() || io.isShutdown()) { syncingContacts = false; return; }
        ContactSync.Plan plan;
        try { plan = ContactSync.plan(entries, clients.all(), true); }
        catch (Exception e) { contactsFailed(e, manual); return; }
        List<JSONObject> added = new ArrayList<>();
        try { if (create) for (JSONObject c : plan.missing) added.add(new JSONObject(c.toString())); } catch (Exception ignored) { }
        io.execute(() -> {
            List<ContactSync.Change> written = new ArrayList<>();
            int created = 0, failed = 0;
            for (ContactSync.Change c : plan.writes) {
                try { phone.write(c); written.add(c); } catch (Exception e) { failed++; }
            }
            for (JSONObject c : added) {
                try { phone.create(c); created++; } catch (Exception e) { failed++; }
            }
            List<ContactSync.Entry> again = null;
            if (created > 0) try { again = phone.read(); } catch (Exception ignored) { }
            List<ContactSync.Entry> after = again;
            int made = created, errors = failed;
            ui.post(() -> {
                syncingContacts = false;
                if (!canShowUi()) return;
                try {
                    for (ContactSync.Change c : written) c.done();
                    if (after != null) ContactSync.plan(after, clients.all(), false);  // relie les contacts créés
                } catch (Exception e) { toast(e.getMessage()); }
                prefs.edit().putLong("contacts_at", System.currentTimeMillis()).apply();
                boolean visible = plan.changed() || !written.isEmpty() || made > 0;
                if (manual || visible) saveClients();
                else try { SecureStore.putString(prefs, "clients", clients.toJson()); } catch (Exception ignored) { }
                List<String> parts = new ArrayList<>();
                if (!plan.pulled.isEmpty()) parts.add(plan.pulled.size() + " mis à jour dans l'appli");
                if (!written.isEmpty()) parts.add(written.size() + " dans le téléphone");
                if (made > 0) parts.add(plural(made, "contact") + (made > 1 ? " créés" : " créé"));
                if (errors > 0) parts.add(plural(errors, "échec"));
                if (!parts.isEmpty()) toast("Contacts : " + TextUtils.join(", ", parts));
                else if (manual) toast(plan.linked > 0 ? plural(plan.linked, "client") + (plan.linked > 1 ? " reliés" : " relié") : "Contacts déjà à jour");
            });
        });
    }

    private void contactsFailed(Exception e, boolean manual) {
        ui.post(() -> {
            syncingContacts = false;
            if (manual && canShowUi()) toast("Synchronisation impossible : " + e.getMessage());
        });
    }

    private void addToContacts(JSONObject c) {
        Sheet s = new Sheet(k, "Enregistrer le contact");
        s.body.addView(k.text("Le nom, le téléphone et l'adresse seront préremplis. Il te restera à valider dans l'appli Contacts.", 15, k.text, false));
        k.space(s.body, 12);
        CheckBox extra = new CheckBox(this);
        extra.setText("Ajouter aussi les codes et les pourboires dans la note du contact");
        extra.setTextColor(k.text);
        extra.setTextSize(15);
        extra.setButtonTintList(ColorStateList.valueOf(k.accent));
        extra.setMinHeight(k.dp(48));
        s.body.addView(extra);
        s.body.addView(k.text("Cette note peut être synchronisée avec ton compte Google ou Samsung et lue par les applis qui accèdent à tes contacts. Elle ne se met pas à jour toute seule.", 12.5f, k.muted, false));
        s.footer(k.button(0, "Annuler", Kit.TONAL, s.dialog::dismiss), k.button(0, "Continuer", Kit.PRIMARY, () -> {
            s.dialog.dismiss();
            Intent i = new Intent(Intent.ACTION_INSERT);
            i.setType(ContactsContract.RawContacts.CONTENT_TYPE);
            i.putExtra(ContactsContract.Intents.Insert.NAME, c.optString("name"));
            i.putExtra(ContactsContract.Intents.Insert.PHONE, c.optString("phone"));
            i.putExtra(ContactsContract.Intents.Insert.POSTAL, c.optString("address"));
            if (extra.isChecked()) i.putExtra(ContactsContract.Intents.Insert.NOTES, contactNote(c));
            i.putExtra("finishActivityOnSaveCompleted", true);
            open(i, "Aucune appli de contacts");
        }));
        s.show();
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
        } else if (request == REQ_EXPORT_GPX) {
            i.setType("application/gpx+xml");
            i.putExtra(Intent.EXTRA_TITLE, pendingGpxName);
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
                    ui.post(() -> { if (canShowUi()) toast(plural(count, "client") + (count > 1 ? " sauvegardés" : " sauvegardé")); });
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
                        toast(plural(added, "client") + (added > 1 ? " ajoutés" : " ajouté"));
                    });
                } catch (Exception e) {
                    ui.post(() -> { if (canShowUi()) toast("Ce fichier n'est pas une sauvegarde de clients"); });
                }
            });
        } else if (request == REQ_EXPORT_CSV || request == REQ_EXPORT_GPX) {
            final boolean isCsv = request == REQ_EXPORT_CSV;
            final String csv = isCsv ? pendingCsvExport : pendingGpx;
            if (isCsv) pendingCsvExport = null; else pendingGpx = null;
            if (csv == null) { toast("Export perdu : relance-le"); return; }
            io.execute(() -> {
                try (OutputStream os = getContentResolver().openOutputStream(uri, "wt")) {
                    if (os == null) throw new Exception("Flux introuvable");
                    os.write(csv.getBytes(StandardCharsets.UTF_8));
                    ui.post(() -> { if (canShowUi()) toast("Fichier enregistré"); });
                } catch (Exception e) {
                    ui.post(() -> { if (canShowUi()) toast("Enregistrement impossible"); });
                }
            });
        }
    }

    // ------------------------------------------------------------------ réglages

    private void showSettings(boolean firstRun) {
        Sheet s = new Sheet(k, firstRun ? "Bienvenue dans Ma tournée" : "Réglages", !firstRun);
        EditText[] goals = new EditText[2];
        if (!firstRun) {
            s.body.addView(k.text("Objectif du jour (vide = aucun)", 17, k.text, true));
            goals[0] = k.field(s.body, "Pourboires (€)", prefs.getString("goal_tips", ""), Sheet.DECIMAL);
            goals[1] = k.field(s.body, "Nombre d'arrêts", prefs.getString("goal_stops", ""), Sheet.NUMBER);
        }
        String[] themes = {"auto", "light", "dark"};
        String before = prefs.getString("theme", "auto");
        int[] theme = {"light".equals(before) ? 1 : "dark".equals(before) ? 2 : 0};
        int[] tiles = {prefs.getBoolean("map_tiles", true) ? 0 : 1};
        boolean initialAutoStops = data != null && data.has("auto_stops")
                ? data.optBoolean("auto_stops", true)
                : prefs.getBoolean("auto_stops", true);
        boolean[] autoStops = {initialAutoStops};
        if (!firstRun) {
            s.body.addView(k.section("Apparence", null, null));
            s.body.addView(k.liveSegmented(new String[]{"Automatique", "Clair", "Sombre"}, theme[0], i -> theme[0] = i));
            s.body.addView(k.section("Arrêts automatiques GPS", null, null));
            s.body.addView(k.liveSegmented(new String[]{"Activés", "Désactivés"}, autoStops[0] ? 0 : 1, i -> autoStops[0] = (i == 0)));
            TextView autoHint = k.text("« Désactivés » coupe les arrêts détectés par immobilité GPS : seuls les arrêts saisis dans l'appli sont comptés.", 12.5f, k.muted, false);
            autoHint.setPadding(k.dp(4), k.dp(8), 0, 0);
            s.body.addView(autoHint);
            s.body.addView(k.section("Plan des tournées", null, null));
            s.body.addView(k.liveSegmented(new String[]{"Avec les rues", "Tracé seul"}, tiles[0], i -> tiles[0] = i));
            TextView t = k.text("« Avec les rues » télécharge le fond de carte depuis OpenStreetMap, qui voit donc la zone affichée.", 12.5f, k.muted, false);
            t.setPadding(k.dp(4), k.dp(8), 0, 0);
            s.body.addView(t);
            s.body.addView(k.section("Widgets de l'écran d'accueil", null, null));
            for (int i = 0; i < Widgets.NAMES.length; i++) {
                int index = i;
                if (i > 0) k.space(s.body, 8);
                s.body.addView(k.button(R.drawable.ic_add, Widgets.NAMES[i], Kit.TONAL, () -> pinWidget(index)), Kit.fill());
            }
            s.body.addView(k.section("Connexion", null, null));
        }
        s.body.addView(k.text("Il faut l'adresse HTTPS de ton Home Assistant et un jeton d'accès longue durée.\n"
                + "Pour le créer : Home Assistant → ton profil → Sécurité → Jetons d'accès longue durée.", 14, k.muted, false));
        EditText urlField = k.field(s.body, "Adresse de Home Assistant", prefs.getString("url", DEFAULT_URL),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        urlField.setHint(URL_HINT);
        EditText tokenField = k.field(s.body, "Jeton d'accès longue durée", token(),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        EditText entryField = k.field(s.body, "Identifiant d'entrée (si tu as plusieurs « Ma tournée »)", entryId(),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        s.footer(k.button(R.drawable.ic_check, firstRun ? "Se connecter" : "Enregistrer", Kit.PRIMARY, () -> {
            String u = urlField.getText().toString().trim();
            String t = tokenField.getText().toString().trim();
            if (!u.startsWith("https://")) { urlField.setError("Doit commencer par https://"); urlField.requestFocus(); return; }
            if (t.isEmpty()) { tokenField.setError("Obligatoire"); tokenField.requestFocus(); return; }
            try {
                SecureStore.putString(prefs, "token", t);
                SharedPreferences.Editor e = prefs.edit();
                String entry = entryField.getText().toString().trim();
                if (!u.equals(prefs.getString("url", DEFAULT_URL)) || !entry.equals(entryId())) {
                    e.remove("last_data").remove("widget_data");
                    data = null;
                }
                e.putString("url", u).putString("entry_id", entry).putString("theme", themes[theme[0]]).putBoolean("map_tiles", tiles[0] == 0).putBoolean("auto_stops", autoStops[0]);
                if (!firstRun) e.putString("goal_tips", goals[0].getText().toString().trim()).putString("goal_stops", goals[1].getText().toString().trim());
                e.apply();
            } catch (Exception e) {
                toast("Enregistrement impossible : " + e.getMessage());
                return;
            }
            s.dialog.dismiss();
            Widgets.update(this);
            Widgets.syncNow(this);
            if (!firstRun && autoStops[0] != initialAutoStops) {
                try {
                    send("set_auto_stops", new JSONObject().put("enabled", autoStops[0]),
                            autoStops[0] ? "Arrêts automatiques activés" : "Arrêts automatiques désactivés");
                } catch (Exception ignored) { }
            }
            if (!themes[theme[0]].equals(before)) { recreate(); return; }
            render(true);
            flushOfflineQueue(false);
            refresh(true);
        }));
        s.show();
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
        setStatus("Localisation…", k.muted);
        AtomicBoolean delivered = new AtomicBoolean(false);
        CancellationSignal cancel = new CancellationSignal();
        LocationListener[] listener = new LocationListener[1];
        Runnable fallback = () -> {
            if (delivered.getAndSet(true)) return;
            cancelLocationRequest();
            if (!canShowUi()) return;
            setStatus("", k.muted);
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
                    setStatus("", k.muted);
                    cb.done(loc != null ? loc : lastKnown(lm));
                });
            } else {
                listener[0] = new LocationListener() {
                    @Override public void onLocationChanged(Location loc) {
                        if (delivered.getAndSet(true)) return;
                        cancelLocationRequest();
                        if (!canShowUi()) return;
                        setStatus("", k.muted);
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
        if (code == REQ_CONTACTS) {
            Runnable then = pendingContactsAction;
            pendingContactsAction = null;
            if (contactsAllowed()) { if (then != null) then.run(); }
            else if (results.length > 0) toast("Autorise les contacts : réglages d'Android → Applis → Ma tournée → Autorisations");
            return;
        }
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

    private static String plural(int n, String word) { return n + " " + word + (n > 1 ? "s" : ""); }

    private static double round2(double v) { return Math.round(v * 100) / 100.0; }

    private static double number(String s) {
        try { return Double.parseDouble(s.trim().replace(',', '.')); } catch (Exception e) { return 0; }
    }

    private static String plain(double v) {
        return v == Math.rint(v) ? String.valueOf((long) v) : String.valueOf(round2(v));
    }

    private static double hoursSince(String start) {
        OffsetDateTime t = parseDateTime(start);
        return t == null ? 0 : Duration.between(t.toInstant(), Instant.now()).getSeconds() / 3600.0;
    }

    private static String dayTitle(LocalDate d) {
        LocalDate now = LocalDate.now();
        if (d.equals(now)) return "Aujourd'hui";
        if (d.equals(now.minusDays(1))) return "Hier";
        return capitalize(d.format(DateTimeFormatter.ofPattern(d.getYear() == now.getYear() ? "EEEE d MMMM" : "EEEE d MMMM yyyy", FR)));
    }

    private static int kindIcon(String kind) {
        switch (kind) {
            case "Livraison": return R.drawable.ic_local_shipping;
            case "Retrait": return R.drawable.ic_storefront;
            case "Pause": return R.drawable.ic_coffee;
            default: return R.drawable.ic_location_on;
        }
    }

    // ------------------------------------------------------------------ messages

    private static String waiting(int n) { return n > 1 ? " actions en attente" : " action en attente"; }

    private void space(int height) { k.space(content, height); }

    private void setStatus(String message, int color) {
        statusLine.setText(message);
        statusLine.setTextColor(color);
        statusLine.setVisibility(TextUtils.isEmpty(message) ? View.GONE : View.VISIBLE);
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }
}
