package fr.djangohome.matournee;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Carnet de clients, gardé uniquement sur le téléphone : rien n'est envoyé à Home Assistant.
 * Un client : id, name, phone, address, codes, note et visits ([{time, tip}]).
 */
final class ClientBook {

    static final String[] FIELDS = {"name", "phone", "address", "codes", "note"};

    private final List<JSONObject> clients = new ArrayList<>();

    static ClientBook parse(String json) throws JSONException {
        ClientBook book = new ClientBook();
        JSONArray list = new JSONObject(json).getJSONArray("clients");
        for (int i = 0; i < list.length(); i++) {
            JSONObject c = clean(list.getJSONObject(i));
            if (!c.optString("name").isEmpty()) book.clients.add(c);
        }
        return book;
    }

    /** Ne garde que les champs connus et répare ceux qui manquent. */
    private static JSONObject clean(JSONObject raw) throws JSONException {
        JSONObject c = new JSONObject();
        String id = raw.optString("id");
        c.put("id", id.isEmpty() ? UUID.randomUUID().toString() : id);
        for (String f : FIELDS) c.put(f, raw.optString(f).trim());
        JSONArray visits = new JSONArray();
        JSONArray old = raw.optJSONArray("visits");
        for (int i = 0; old != null && i < old.length(); i++) {
            JSONObject v = old.optJSONObject(i);
            if (v == null || v.optString("time").isEmpty()) continue;
            visits.put(new JSONObject().put("time", v.optString("time")).put("tip", Math.max(0, number(v))));
        }
        return c.put("visits", visits);
    }

    private static double number(JSONObject visit) {
        double tip = visit.optDouble("tip", 0);
        return Double.isNaN(tip) || Double.isInfinite(tip) ? 0 : tip;
    }

    String toJson() throws JSONException {
        JSONArray list = new JSONArray();
        for (JSONObject c : clients) list.put(c);
        return new JSONObject().put("version", 1).put("clients", list).toString();
    }

    int size() { return clients.size(); }

    JSONObject find(String id) {
        for (JSONObject c : clients) if (c.optString("id").equals(id)) return c;
        return null;
    }

    /** Crée (id absent) ou modifie un client. L'historique des visites est conservé. */
    JSONObject save(JSONObject values) throws JSONException {
        JSONObject existing = find(values.optString("id"));
        if (existing == null) {
            existing = clean(values);
            clients.add(existing);
        } else {
            for (String f : FIELDS) existing.put(f, values.optString(f).trim());
        }
        return existing;
    }

    void remove(String id) { clients.removeIf(c -> c.optString("id").equals(id)); }

    /** Enregistre une livraison chez ce client, avec son pourboire (0 si aucun). */
    void addVisit(String id, String time, double tip) throws JSONException {
        JSONObject c = find(id);
        if (c != null) c.getJSONArray("visits").put(new JSONObject().put("time", time).put("tip", Math.max(0, tip)));
    }

    /** Ajoute les clients d'une sauvegarde ; un client déjà présent (même id) est gardé tel quel. */
    int merge(ClientBook other) {
        int added = 0;
        for (JSONObject c : other.clients) {
            if (find(c.optString("id")) == null) { clients.add(c); added++; }
        }
        return added;
    }

    static double tips(JSONObject client) {
        double total = 0;
        JSONArray visits = client.optJSONArray("visits");
        for (int i = 0; visits != null && i < visits.length(); i++) total += number(visits.optJSONObject(i));
        return total;
    }

    /** Clients triés par nom ; la recherche porte sur nom, téléphone et adresse, sans accents. */
    List<JSONObject> search(String query) {
        String q = fold(query);
        String digits = query.replaceAll("[^0-9]", "");
        List<JSONObject> found = new ArrayList<>();
        for (JSONObject c : clients) {
            boolean phone = digits.length() >= 3
                    && c.optString("phone").replaceAll("[^0-9]", "").contains(digits);
            if (q.isEmpty() || phone || fold(c.optString("name") + " " + c.optString("address")).contains(q)) found.add(c);
        }
        found.sort((a, b) -> fold(a.optString("name")).compareTo(fold(b.optString("name"))));
        return found;
    }

    private static String fold(String s) {
        return Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT).trim();
    }
}
