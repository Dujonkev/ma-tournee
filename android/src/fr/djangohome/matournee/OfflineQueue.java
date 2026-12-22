package fr.djangohome.matournee;

import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.time.OffsetDateTime;

/**
 * File d'attente persistante (chiffrée) pour les actions effectuées hors ligne
 * (start_tour, add_stop, end_tour), rejouées automatiquement au retour du réseau.
 */
final class OfflineQueue {

    private static final String PREF_KEY = "offline_queue";
    private static final int MAX_ITEMS = 100;

    private OfflineQueue() { }

    static boolean isQueueable(String service) {
        return "start_tour".equals(service)
                || "add_stop".equals(service)
                || "end_tour".equals(service);
    }

    static synchronized int size(SharedPreferences prefs) {
        return load(prefs).length();
    }

    static synchronized int enqueue(SharedPreferences prefs, String service, JSONObject body) {
        JSONArray queue = load(prefs);
        try {
            JSONObject item = new JSONObject();
            item.put("service", service);
            item.put("body", body == null ? new JSONObject() : new JSONObject(body.toString()));
            item.put("queued_at", OffsetDateTime.now().toString());
            queue.put(item);
            while (queue.length() > MAX_ITEMS) {
                queue.remove(0);
            }
            save(prefs, queue);
        } catch (Exception ignored) { }
        return queue.length();
    }

    static synchronized JSONObject peek(SharedPreferences prefs) {
        JSONArray queue = load(prefs);
        return queue.length() == 0 ? null : queue.optJSONObject(0);
    }

    static synchronized void pop(SharedPreferences prefs) {
        JSONArray queue = load(prefs);
        if (queue.length() == 0) return;
        queue.remove(0);
        save(prefs, queue);
    }

    private static JSONArray load(SharedPreferences prefs) {
        String raw = SecureStore.getString(prefs, PREF_KEY);
        if (raw.isEmpty()) return new JSONArray();
        try {
            return new JSONArray(raw);
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    private static void save(SharedPreferences prefs, JSONArray queue) {
        try {
            SecureStore.putString(prefs, PREF_KEY, queue.length() == 0 ? "" : queue.toString());
        } catch (Exception ignored) { }
    }
}
