package fr.djangohome.matournee;

import android.app.job.JobParameters;
import android.app.job.JobService;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** Relit la tournée dans Home Assistant pour les widgets, sans ouvrir l'appli. */
public class WidgetSync extends JobService {

    @Override
    public boolean onStartJob(JobParameters params) {
        if (!Widgets.needsData(this) || !Widgets.configured(this)) return false;
        new Thread(() -> {
            try {
                JSONObject data = fetch(Widgets.prefs(this));
                // Une action en attente d'envoi est déjà affichée : Home Assistant ne la connaît pas encore.
                if (data != null && OfflineQueue.size(Widgets.prefs(this)) == 0) Widgets.save(this, Widgets.snapshot(data));
            } catch (Exception e) {
                Widgets.update(this);  // hors ligne : on garde les dernières données, avec leur heure
            }
            jobFinished(params, false);
        }, "widget-sync").start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) { return false; }

    private static JSONObject fetch(SharedPreferences prefs) throws Exception {
        String url = prefs.getString("url", "").trim(), entry = prefs.getString("entry_id", "").trim();
        while (url.endsWith("/")) url = url.substring(0, url.length() - 1);
        if (!url.startsWith("https://")) return null;
        JSONObject body = new JSONObject().put("limit", 1);
        if (!entry.isEmpty()) body.put("config_entry_id", entry);
        HttpURLConnection c = (HttpURLConnection) new URL(url + "/api/services/ma_tournee/get_tours?return_response").openConnection();
        try {
            c.setRequestMethod("POST");
            c.setConnectTimeout(10_000);
            c.setReadTimeout(20_000);
            // Le jeton ne suit jamais une redirection vers un autre site.
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("Authorization", "Bearer " + SecureStore.getString(prefs, "token").trim());
            c.setRequestProperty("Content-Type", "application/json");
            c.setDoOutput(true);
            try (OutputStream os = c.getOutputStream()) { os.write(body.toString().getBytes(StandardCharsets.UTF_8)); }
            if (c.getResponseCode() >= 300) return null;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (InputStream in = c.getInputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    if (out.size() > 4_000_000) return null;
                }
            }
            return new JSONObject(out.toString("UTF-8")).optJSONObject("service_response");
        } finally { c.disconnect(); }
    }
}
