package fr.djangohome.matournee;

import android.content.ContentProviderOperation;
import android.content.ContentResolver;
import android.database.Cursor;
import android.provider.ContactsContract;
import android.provider.ContactsContract.CommonDataKinds.Note;
import android.provider.ContactsContract.CommonDataKinds.Phone;
import android.provider.ContactsContract.CommonDataKinds.StructuredName;
import android.provider.ContactsContract.CommonDataKinds.StructuredPostal;
import android.provider.ContactsContract.Data;
import android.provider.ContactsContract.RawContacts;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Lecture et écriture des contacts du téléphone. À utiliser hors du fil principal. */
final class PhoneContacts {

    /** Comptes que d'autres applis ou la carte SIM gèrent elles-mêmes. */
    private static final String[] READ_ONLY = {"whatsapp", "telegram", "signal", "viber", "messenger", "contact.sim", "sim.", "skype", "threema"};

    private final ContentResolver cr;
    private final Map<Long, String[]> accounts = new HashMap<>();

    PhoneContacts(ContentResolver cr) { this.cr = cr; }

    private static boolean writable(String type) {
        String t = type == null ? "" : type.toLowerCase(Locale.ROOT);
        for (String no : READ_ONLY) if (t.contains(no)) return false;
        return true;
    }

    List<ContactSync.Entry> read() {
        accounts.clear();
        try (Cursor c = cr.query(RawContacts.CONTENT_URI, new String[]{RawContacts._ID, RawContacts.ACCOUNT_TYPE, RawContacts.ACCOUNT_NAME},
                RawContacts.DELETED + "=0", null, null)) {
            while (c != null && c.moveToNext()) accounts.put(c.getLong(0), new String[]{c.getString(1), c.getString(2)});
        }
        Map<Long, ContactSync.Entry> found = new LinkedHashMap<>();
        String[] columns = {Data.CONTACT_ID, Data.LOOKUP_KEY, Data.DISPLAY_NAME, Data.RAW_CONTACT_ID, Data._ID, Data.MIMETYPE, Data.DATA1};
        try (Cursor c = cr.query(Data.CONTENT_URI, columns, Data.MIMETYPE + " IN (?,?,?,?)",
                new String[]{StructuredName.CONTENT_ITEM_TYPE, Phone.CONTENT_ITEM_TYPE, StructuredPostal.CONTENT_ITEM_TYPE, Note.CONTENT_ITEM_TYPE},
                Data.DISPLAY_NAME + " COLLATE LOCALIZED ASC, " + Data.IS_SUPER_PRIMARY + " DESC, " + Data._ID)) {
            while (c != null && c.moveToNext()) {
                ContactSync.Entry e = found.get(c.getLong(0));
                if (e == null) {
                    found.put(c.getLong(0), e = new ContactSync.Entry());
                    e.lookup = text(c.getString(1));
                    e.name = text(c.getString(2));
                }
                long raw = c.getLong(3), row = c.getLong(4);
                String[] account = accounts.get(raw);
                boolean mine = account != null && writable(account[0]);
                String type = c.getString(5), value = text(c.getString(6));
                if (StructuredName.CONTENT_ITEM_TYPE.equals(type)) {
                    if (mine && e.nameRow < 0) e.nameRow = row;
                } else if (value.isEmpty()) continue;
                else if (Phone.CONTENT_ITEM_TYPE.equals(type)) {
                    boolean twice = false;
                    for (Map.Entry<String, Long> p : e.phones.entrySet()) {
                        if (!ContactSync.key(p.getKey()).equals(ContactSync.key(value))) continue;
                        twice = true;
                        if (mine && p.getValue() < 0) p.setValue(row);
                    }
                    if (!twice) e.phones.put(value, mine ? row : -1L);
                } else if (StructuredPostal.CONTENT_ITEM_TYPE.equals(type)) {
                    if (e.address.isEmpty()) {
                        e.address = value.replaceAll("\\s*\\R\\s*", ", ");
                        if (mine) e.addressRow = row;
                    }
                } else if (!e.note.contains(value)) e.note += (e.note.isEmpty() ? "" : "\n") + value;
                if (mine && e.raw < 0) e.raw = raw;
            }
        }
        List<ContactSync.Entry> list = new ArrayList<>();
        for (ContactSync.Entry e : found.values()) if (!e.lookup.isEmpty()) list.add(e);
        return list;
    }

    private static String text(String s) { return s == null ? "" : s.trim(); }

    void write(ContactSync.Change change) throws Exception {
        ContactSync.Entry e = change.entry;
        ArrayList<ContentProviderOperation> ops = new ArrayList<>();
        for (Map.Entry<String, String> v : change.values.entrySet()) {
            long row;
            String mime, column;
            if ("name".equals(v.getKey())) {
                row = e.nameRow;
                mime = StructuredName.CONTENT_ITEM_TYPE;
                column = StructuredName.DISPLAY_NAME;  // Android en déduit prénom et nom
            } else if ("phone".equals(v.getKey())) {
                Long old = e.phones.get(change.oldPhone);
                row = old == null ? -1 : old;
                mime = Phone.CONTENT_ITEM_TYPE;
                column = Phone.NUMBER;
            } else {
                row = e.addressRow;
                mime = StructuredPostal.CONTENT_ITEM_TYPE;
                column = StructuredPostal.FORMATTED_ADDRESS;
            }
            if (row >= 0) {
                ops.add(ContentProviderOperation.newUpdate(Data.CONTENT_URI)
                        .withSelection(Data._ID + "=? AND " + Data.MIMETYPE + "=?", new String[]{String.valueOf(row), mime})
                        .withValue(column, v.getValue()).withExpectedCount(1).build());
            } else {
                ops.add(insert(mime, column, v.getValue()).withValue(Data.RAW_CONTACT_ID, e.raw).build());
            }
        }
        if (!ops.isEmpty()) cr.applyBatch(ContactsContract.AUTHORITY, ops);
    }

    private static ContentProviderOperation.Builder insert(String mime, String column, String value) {
        ContentProviderOperation.Builder b = ContentProviderOperation.newInsert(Data.CONTENT_URI).withValue(Data.MIMETYPE, mime).withValue(column, value);
        if (Phone.CONTENT_ITEM_TYPE.equals(mime)) b.withValue(Phone.TYPE, Phone.TYPE_MOBILE);
        if (StructuredPostal.CONTENT_ITEM_TYPE.equals(mime)) b.withValue(StructuredPostal.TYPE, StructuredPostal.TYPE_HOME);
        return b;
    }

    /** Crée le contact dans le compte le plus utilisé du téléphone, sinon dans le téléphone lui-même. */
    void create(JSONObject client) throws Exception {
        String[] account = usual();
        try {
            create(client, account);
        } catch (Exception e) {
            if (account == null) throw e;
            create(client, null);
        }
    }

    private String[] usual() {
        Map<String, Integer> count = new HashMap<>();
        String[] best = null;
        int most = 0;
        for (String[] a : accounts.values()) {
            if (a[0] == null || a[1] == null || !writable(a[0])) continue;
            int n = count.merge(a[0] + "\n" + a[1], 1, Integer::sum);
            if (n > most) { most = n; best = a; }
        }
        return best;
    }

    private void create(JSONObject client, String[] account) throws Exception {
        ArrayList<ContentProviderOperation> ops = new ArrayList<>();
        ops.add(ContentProviderOperation.newInsert(RawContacts.CONTENT_URI)
                .withValue(RawContacts.ACCOUNT_TYPE, account == null ? null : account[0])
                .withValue(RawContacts.ACCOUNT_NAME, account == null ? null : account[1]).build());
        ops.add(insert(StructuredName.CONTENT_ITEM_TYPE, StructuredName.DISPLAY_NAME, client.optString("name")).withValueBackReference(Data.RAW_CONTACT_ID, 0).build());
        ops.add(insert(Phone.CONTENT_ITEM_TYPE, Phone.NUMBER, client.optString("phone")).withValueBackReference(Data.RAW_CONTACT_ID, 0).build());
        if (!client.optString("address").isEmpty())
            ops.add(insert(StructuredPostal.CONTENT_ITEM_TYPE, StructuredPostal.FORMATTED_ADDRESS, client.optString("address")).withValueBackReference(Data.RAW_CONTACT_ID, 0).build());
        cr.applyBatch(ContactsContract.AUTHORITY, ops);
    }
}
