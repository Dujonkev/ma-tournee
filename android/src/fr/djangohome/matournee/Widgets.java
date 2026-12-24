package fr.djangohome.matournee;

import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.view.View;
import android.widget.RemoteViews;

import org.json.JSONObject;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * Widgets de l'écran d'accueil. Ils affichent une petite copie chiffrée des dernières données,
 * écrite par l'appli à chaque actualisation et par {@link WidgetSync} quand l'appli est fermée.
 */
public final class Widgets {

    /** Grand widget : tournée en cours et boutons. */
    public static final class Tour extends Provider { }

    /** Pourboires du jour et objectif. */
    public static final class Day extends Provider { }

    /** Bouton « Livraison express ». */
    public static final class Quick extends Provider { }

    static final Class<?>[] ALL = {Tour.class, Day.class, Quick.class};
    static final String[] NAMES = {"Tournée en cours", "Pourboires du jour", "Bouton livraison express"};
    private static final String KEY = "widget_data";
    private static final String REFRESH = "fr.djangohome.matournee.WIDGET_REFRESH";
    private static final int JOB_PERIODIC = 1, JOB_NOW = 2;
    private static final Locale FR = Locale.FRANCE;

    private Widgets() { }

    abstract static class Provider extends AppWidgetProvider {
        @Override
        public void onReceive(Context c, Intent intent) {
            if (REFRESH.equals(intent.getAction())) syncNow(c);
            else super.onReceive(c, intent);
        }

        @Override
        public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
            update(c);
            if (getClass() == Quick.class) return;  // un simple bouton n'a rien à actualiser
            schedule(c);
            syncNow(c);
        }

        @Override
        public void onDisabled(Context c) {
            JobScheduler js = c.getSystemService(JobScheduler.class);
            if (js != null && !needsData(c)) js.cancel(JOB_PERIODIC);
        }
    }

    // ------------------------------------------------------------------ données

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("ma_tournee", Context.MODE_PRIVATE); }

    /** Ne garde que ce qu'affichent les widgets : ni trajet, ni client, ni position. */
    static JSONObject snapshot(JSONObject data) {
        JSONObject out = new JSONObject();
        try {
            out.put("at", Instant.now().toString()).put("day", LocalDate.now().toString());
            JSONObject cur = data.optJSONObject("current");
            if (cur != null) {
                out.put("current", new JSONObject().put("start", cur.optString("start")).put("km", number(cur, "distance_km"))
                        .put("stops", cur.optInt("stops")).put("tips", number(cur, "tips")));
            }
            for (String key : new String[]{"today", "week"}) {
                JSONObject t = data.optJSONObject(key);
                if (t != null) out.put(key, new JSONObject().put("km", number(t, "distance_km")).put("stops", t.optInt("stops")).put("tips", number(t, "tips")));
            }
        } catch (Exception ignored) { }
        return out;
    }

    static void save(Context c, JSONObject snapshot) {
        try {
            SecureStore.putString(prefs(c), KEY, snapshot.toString());
        } catch (Exception ignored) { }
        update(c);
    }

    static void clear(Context c) {
        prefs(c).edit().remove(KEY).apply();
        update(c);
    }

    private static JSONObject load(Context c) {
        try {
            return new JSONObject(SecureStore.getString(prefs(c), KEY));
        } catch (Exception e) { return null; }
    }

    // ------------------------------------------------------------------ actualisation

    private static int[] ids(Context c, Class<?> type) {
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        return m == null ? new int[0] : m.getAppWidgetIds(new ComponentName(c, type));
    }

    static boolean needsData(Context c) { return ids(c, Tour.class).length + ids(c, Day.class).length > 0; }

    static boolean configured(Context c) {
        return !prefs(c).getString("url", "").trim().isEmpty() && !prefs(c).getString("token", "").isEmpty();
    }

    private static JobInfo.Builder job(Context c, int id) {
        return new JobInfo.Builder(id, new ComponentName(c, WidgetSync.class)).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY);
    }

    /** Toutes les 15 minutes, le minimum accepté par Android. */
    private static void schedule(Context c) {
        JobScheduler js = c.getSystemService(JobScheduler.class);
        if (js != null && js.getPendingJob(JOB_PERIODIC) == null) js.schedule(job(c, JOB_PERIODIC).setPeriodic(15 * 60_000L).build());
    }

    static void syncNow(Context c) {
        JobScheduler js = c.getSystemService(JobScheduler.class);
        if (js != null && configured(c)) js.schedule(job(c, JOB_NOW).setOverrideDeadline(3_000).build());
    }

    // ------------------------------------------------------------------ affichage

    static void update(Context c) {
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        if (m == null) return;
        int[] tour = ids(c, Tour.class), day = ids(c, Day.class), quick = ids(c, Quick.class);
        if (tour.length + day.length > 0) {
            JSONObject s = load(c);
            if (tour.length > 0) m.updateAppWidget(tour, tour(c, s));
            if (day.length > 0) m.updateAppWidget(day, day(c, s));
        }
        if (quick.length > 0) m.updateAppWidget(quick, quick(c));
    }

    static RemoteViews tour(Context c, JSONObject s) {
        RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.widget_tour);
        JSONObject cur = s == null ? null : s.optJSONObject("current");
        OffsetDateTime start = cur == null ? null : date(cur.optString("start"));
        boolean on = start != null;
        // Les totaux d'hier ne sont pas ceux d'aujourd'hui, même sans réseau depuis minuit.
        JSONObject t = on ? cur : today(s);
        v.setTextViewText(R.id.title, on ? "Tournée en cours" : configured(c) ? "Prêt à partir" : "À connecter dans l'appli");
        v.setTextViewText(R.id.updated, updated(s));
        v.setViewVisibility(R.id.chrono, on ? View.VISIBLE : View.GONE);
        v.setViewVisibility(R.id.big, on ? View.GONE : View.VISIBLE);
        if (on) {
            long since = Math.max(0, System.currentTimeMillis() - start.toInstant().toEpochMilli());
            v.setChronometer(R.id.chrono, SystemClock.elapsedRealtime() - since, null, true);
            v.setTextViewText(R.id.big_label, "depuis " + time(start.toInstant()));
        } else {
            v.setChronometer(R.id.chrono, SystemClock.elapsedRealtime(), null, false);
            v.setTextViewText(R.id.big, euros(number(t, "tips")));
            v.setTextViewText(R.id.big_label, "pourboires du jour");
        }
        v.setTextViewText(R.id.km, km(number(t, "km")));
        int stops = t == null ? 0 : t.optInt("stops");
        v.setTextViewText(R.id.stops, String.valueOf(stops));
        v.setTextViewText(R.id.stops_label, stops > 1 ? "arrêts" : "arrêt");
        v.setTextViewText(R.id.tips, euros(number(on ? cur : s == null ? null : s.optJSONObject("week"), "tips")));
        v.setTextViewText(R.id.tips_label, on ? "pourb." : "semaine");
        v.setImageViewResource(R.id.toggle_icon, on ? R.drawable.ic_stop : R.drawable.ic_play_arrow);
        v.setTextViewText(R.id.toggle_label, on ? "Terminer" : "Démarrer");
        v.setOnClickPendingIntent(android.R.id.background, command(c, 10, "open"));
        v.setOnClickPendingIntent(R.id.express, command(c, 11, "quick"));
        v.setOnClickPendingIntent(R.id.stop, command(c, 12, "stop"));
        v.setOnClickPendingIntent(R.id.toggle, command(c, on ? 13 : 14, on ? "end" : "start"));
        v.setOnClickPendingIntent(R.id.refresh, PendingIntent.getBroadcast(c, 15, new Intent(c, Tour.class).setAction(REFRESH),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
        return v;
    }

    static RemoteViews day(Context c, JSONObject s) {
        RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.widget_day);
        JSONObject t = today(s);
        double tips = number(t, "tips"), goal = goal(c, "goal_tips");
        int stops = t == null ? 0 : t.optInt("stops");
        v.setTextViewText(R.id.day_tips, euros(tips));
        v.setTextViewText(R.id.day_label, goal <= 0 ? "de pourboires" : tips >= goal ? "Objectif atteint, bravo !" : "sur " + euros(goal) + " visés");
        v.setViewVisibility(R.id.day_progress, goal > 0 ? View.VISIBLE : View.GONE);
        v.setProgressBar(R.id.day_progress, 100, goal > 0 ? (int) Math.min(100, Math.round(tips * 100 / goal)) : 0, false);
        v.setTextViewText(R.id.day_stops, stops + (stops > 1 ? " arrêts · " : " arrêt · ") + km(number(t, "km")));
        v.setTextViewText(R.id.day_week, "Semaine : " + euros(number(s == null ? null : s.optJSONObject("week"), "tips")));
        v.setOnClickPendingIntent(android.R.id.background, command(c, 10, "open"));
        return v;
    }

    static RemoteViews quick(Context c) {
        RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.widget_quick);
        v.setOnClickPendingIntent(android.R.id.background, command(c, 11, "quick"));
        return v;
    }

    private static PendingIntent command(Context c, int code, String what) {
        return PendingIntent.getActivity(c, code, MainActivity.commandIntent(c, what), PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    // ------------------------------------------------------------------ formats

    private static JSONObject today(JSONObject s) {
        return s == null || !LocalDate.now().toString().equals(s.optString("day")) ? null : s.optJSONObject("today");
    }

    private static double number(JSONObject o, String key) {
        double v = o == null ? 0 : o.optDouble(key, 0);
        return Double.isNaN(v) ? 0 : v;
    }

    private static double goal(Context c, String key) {
        try { return Double.parseDouble(prefs(c).getString(key, "").trim().replace(',', '.')); } catch (Exception e) { return 0; }
    }

    private static OffsetDateTime date(String v) {
        try { return OffsetDateTime.parse(v); } catch (Exception e) { return null; }
    }

    private static String time(Instant t) { return t.atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("HH:mm", FR)); }

    /** Heure des données ; le jour en plus si elles ne sont pas d'aujourd'hui. */
    private static String updated(JSONObject s) {
        try {
            Instant at = Instant.parse(s.optString("at"));
            boolean now = at.atZone(ZoneId.systemDefault()).toLocalDate().equals(LocalDate.now());
            return now ? time(at) : at.atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("d MMM", FR));
        } catch (Exception e) { return ""; }
    }

    private static String km(double v) { return String.format(FR, v < 10 ? "%.1f km" : "%.0f km", v); }

    private static String euros(double v) { return v == Math.rint(v) ? String.format(FR, "%.0f €", v) : String.format(FR, "%.2f €", v); }
}
