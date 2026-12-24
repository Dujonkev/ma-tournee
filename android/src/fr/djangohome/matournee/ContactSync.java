package fr.djangohome.matournee;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Compare le carnet et les contacts du téléphone, sans rien lire ni écrire lui-même.
 * Chaque client relié garde les dernières valeurs vues des deux côtés (« seen ») : on sait donc
 * qui a changé. Un champ vidé d'un côté n'efface jamais l'autre. Codes, notes et pourboires restent dans l'appli.
 */
final class ContactSync {

    private static final String[] FIELDS = {"name", "phone", "address"};

    /** Un contact du téléphone. Les identifiants de lignes servent à le modifier. */
    static final class Entry {
        String lookup = "", name = "", address = "", note = "";
        final Map<String, Long> phones = new LinkedHashMap<>();
        long raw = -1, nameRow = -1, addressRow = -1;

        String get(String field, String preferred) {
            if ("name".equals(field)) return name;
            if ("address".equals(field)) return address;
            for (String p : phones.keySet()) if (key(p).equals(key(preferred))) return p;
            return phones.isEmpty() ? "" : phones.keySet().iterator().next();
        }

        boolean writable() { return raw >= 0; }
    }

    /** Modification à écrire dans le téléphone ; un champ absent ne change pas. */
    static final class Change {
        final JSONObject client;
        final Entry entry;
        final Map<String, String> values = new HashMap<>();
        String oldPhone = "";

        Change(JSONObject client, Entry entry) { this.client = client; this.entry = entry; }

        /** À appeler une fois l'écriture réussie : les deux côtés sont d'accord. */
        void done() throws JSONException {
            for (Map.Entry<String, String> v : values.entrySet()) see(client, v.getKey(), v.getValue(), v.getValue());
        }
    }

    static final class Plan {
        final List<Change> writes = new ArrayList<>();
        final List<JSONObject> missing = new ArrayList<>();  // clients avec un numéro, absents du téléphone
        final Set<JSONObject> pulled = new HashSet<>();
        int linked, lost;

        boolean changed() { return linked + lost + pulled.size() > 0; }
    }

    private ContactSync() { }

    /** Numéro comparable : +33 6…, 0033 6… et 06… sont les mêmes. */
    static String key(String phone) {
        String d = phone == null ? "" : phone.replaceAll("[^0-9]", "");
        if (d.length() == 13 && d.startsWith("0033")) return d.substring(4);
        if (d.length() == 11 && d.startsWith("33")) return d.substring(2);
        if (d.length() == 10 && d.startsWith("0")) return d.substring(1);
        return d;
    }

    private static boolean usable(String key) { return key.length() >= 6; }

    private static boolean same(String field, String a, String b) {
        if ("phone".equals(field)) return key(a).equals(key(b));
        return a.replaceAll("[\\s,]+", " ").trim().equalsIgnoreCase(b.replaceAll("[\\s,]+", " ").trim());
    }

    private static void see(JSONObject c, String field, String phone, String app) throws JSONException {
        JSONObject seen = c.optJSONObject("seen");
        if (seen == null) c.put("seen", seen = new JSONObject());
        seen.put(field, new JSONObject().put("p", phone).put("a", app));
    }

    private static void link(JSONObject c, Entry e) throws JSONException {
        c.put("contact", e.lookup);
        c.remove("seen");
    }

    /** Applique au carnet ce qui vient du téléphone et liste ce qu'il faut y écrire. */
    static Plan plan(List<Entry> entries, List<JSONObject> clients, boolean write) throws JSONException {
        Plan plan = new Plan();
        Map<String, Entry> byLookup = new HashMap<>(), byPhone = new HashMap<>();
        for (Entry e : entries) {
            byLookup.put(e.lookup, e);
            for (String p : e.phones.keySet()) if (usable(key(p))) byPhone.putIfAbsent(key(p), e);
        }
        Set<Entry> used = new HashSet<>();
        for (JSONObject c : clients) {
            Entry e = byLookup.get(c.optString("contact"));
            if (e != null) used.add(e);
        }
        for (JSONObject c : clients) {
            Entry e = byLookup.get(c.optString("contact"));
            if (e == null) {
                if (!c.optString("contact").isEmpty()) {
                    // Contact supprimé ou fusionné : le client reste dans le carnet.
                    c.remove("contact");
                    c.remove("seen");
                    plan.lost++;
                }
                String k = key(c.optString("phone"));
                e = usable(k) ? byPhone.get(k) : null;
                if (e == null) {
                    if (usable(k)) plan.missing.add(c);
                    continue;
                }
                if (!used.add(e)) continue;  // déjà relié à une autre fiche
                link(c, e);
                plan.linked++;
            }
            Change change = new Change(c, e);
            for (String f : FIELDS) compare(plan, change, f, write && e.writable());
            if (!change.values.isEmpty()) plan.writes.add(change);
        }
        return plan;
    }

    private static void compare(Plan plan, Change change, String f, boolean write) throws JSONException {
        JSONObject c = change.client, all = c.optJSONObject("seen"), seen = all == null ? null : all.optJSONObject(f);
        String app = c.optString(f), phone = change.entry.get(f, seen == null ? app : seen.optString("p"));
        if (same(f, phone, app)) { see(c, f, phone, app); return; }
        boolean pull, push;
        if (seen == null) {
            // Première rencontre : on complète les vides, sans départager deux valeurs différentes.
            pull = app.isEmpty();
            push = phone.isEmpty();
        } else {
            boolean appChanged = !same(f, app, seen.optString("a")), phoneChanged = !same(f, phone, seen.optString("p"));
            push = appChanged && !app.isEmpty();
            pull = phoneChanged && !phone.isEmpty() && !push;
        }
        if (pull) {
            c.put(f, phone);
            see(c, f, phone, phone);
            plan.pulled.add(c);
        } else if (push) {
            // Sans droit d'écriture, la différence reste en attente.
            if (!write) return;
            change.values.put(f, app);
            if ("phone".equals(f)) change.oldPhone = phone;
        } else see(c, f, phone, app);
    }

    /** Nouveau client à partir d'un contact. Une note « Codes : … » remplit le champ des codes. */
    static JSONObject client(Entry e) throws JSONException {
        StringBuilder codes = new StringBuilder(), note = new StringBuilder();
        for (String line : e.note.split("\\R")) {
            String l = line.trim();
            if (l.isEmpty() || l.startsWith("Pourboires :") || l.matches("\\d{2}/\\d{2}/\\d{4}.* : .*€")) continue;
            if (l.matches("(?i)codes?\\b[^:]*:.+")) codes.append(codes.length() > 0 ? " / " : "").append(l.substring(l.indexOf(':') + 1).trim());
            else note.append(note.length() > 0 ? "\n" : "").append(l);
        }
        String phone = e.get("phone", "");
        JSONObject c = new JSONObject().put("name", e.name.isEmpty() ? phone : e.name).put("phone", phone).put("address", e.address)
                .put("codes", codes.toString()).put("note", note.toString()).put("contact", e.lookup);
        for (String f : FIELDS) see(c, f, e.get(f, phone), c.optString(f));
        return c;
    }

    /** Contacts à proposer : ni déjà clients, ni deux fois le même numéro, ni vides. */
    static List<Entry> candidates(List<Entry> entries, List<JSONObject> clients) {
        Set<String> known = new HashSet<>();
        for (JSONObject c : clients) {
            known.add("c" + c.optString("contact"));
            if (usable(key(c.optString("phone")))) known.add(key(c.optString("phone")));
        }
        List<Entry> out = new ArrayList<>();
        for (Entry e : entries) {
            if (e.phones.isEmpty() && e.address.isEmpty() || known.contains("c" + e.lookup)) continue;
            boolean seen = false;
            for (String p : e.phones.keySet()) seen |= known.contains(key(p));
            if (seen) continue;
            for (String p : e.phones.keySet()) if (usable(key(p))) known.add(key(p));
            out.add(e);
        }
        return out;
    }
}
