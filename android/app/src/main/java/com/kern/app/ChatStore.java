package com.kern.app;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Local store: accessibility snapshots (context), (context -> my reply) samples,
 * and candidate groups (prompt context + all generated candidates + which one
 * was chosen) used for retrieval, offline LoRA and a future preference/rank model.
 */
public final class ChatStore {
    private static final String TAG = "KernStore";

    public static final class Msg {
        public final boolean mine;
        public final String text;
        public final long ts;

        public Msg(boolean mine, String text, long ts) {
            this.mine = mine;
            this.text = text;
            this.ts = ts;
        }
    }

    public static final class Example {
        public final long id;
        public final String app;
        public final String contextJson;
        public final String reply;
        public final boolean accepted;
        public final long ts;

        Example(long id, String app, String contextJson, String reply, boolean accepted, long ts) {
            this.id = id;
            this.app = app;
            this.contextJson = contextJson;
            this.reply = reply;
            this.accepted = accepted;
            this.ts = ts;
        }

        /** One JSONL line for offline LoRA fine-tuning. */
        public String toJsonLine() {
            return "{\"app\":" + jsonString(app)
                    + ",\"context\":" + (contextJson == null || contextJson.isEmpty() ? "[]" : contextJson)
                    + ",\"reply\":" + jsonString(reply)
                    + ",\"accepted\":" + accepted
                    + ",\"ts\":" + ts + "}";
        }
    }

    /** One generation group: context + every candidate + what the user did. */
    public static final class Generation {
        public final long id;
        public final String app;
        public final String contextJson;
        public final String candidatesJson;
        public final int selectedIndex;
        public final String finalText;
        public final String outcome;
        public final long ts;

        Generation(long id, String app, String contextJson, String candidatesJson,
                   int selectedIndex, String finalText, String outcome, long ts) {
            this.id = id;
            this.app = app;
            this.contextJson = contextJson;
            this.candidatesJson = candidatesJson;
            this.selectedIndex = selectedIndex;
            this.finalText = finalText;
            this.outcome = outcome;
            this.ts = ts;
        }

        public String toJsonLine() {
            return "{\"app\":" + jsonString(app)
                    + ",\"context\":" + (contextJson == null || contextJson.isEmpty() ? "[]" : contextJson)
                    + ",\"candidates\":" + (candidatesJson == null || candidatesJson.isEmpty() ? "[]" : candidatesJson)
                    + ",\"selected\":" + selectedIndex
                    + ",\"final\":" + jsonString(finalText)
                    + ",\"outcome\":" + jsonString(outcome)
                    + ",\"ts\":" + ts + "}";
        }
    }

    private final Helper helper;
    private SQLiteDatabase db;

    public ChatStore(Context c) {
        this.helper = new Helper(c.getApplicationContext());
    }

    private synchronized SQLiteDatabase db() {
        if (db == null) db = helper.getWritableDatabase();
        return db;
    }

    public synchronized void saveSnapshot(String app, List<Msg> msgs) {
        SQLiteDatabase d = db();
        d.beginTransaction();
        try {
            d.delete("snapshots", "app=?", new String[]{app});
            ContentValues cv = new ContentValues();
            int i = 0;
            for (Msg m : msgs) {
                cv.clear();
                cv.put("app", app);
                cv.put("ord", i++);
                cv.put("mine", m.mine ? 1 : 0);
                cv.put("text", m.text);
                cv.put("ts", m.ts);
                d.insert("snapshots", null, cv);
            }
            d.setTransactionSuccessful();
        } finally {
            d.endTransaction();
        }
    }

    public synchronized List<Msg> getSnapshot(String app) {
        ArrayList<Msg> out = new ArrayList<>();
        if (app == null || app.isEmpty()) return out;
        try (Cursor c = db().query("snapshots", new String[]{"mine", "text", "ts"},
                "app=?", new String[]{app}, null, null, "ord ASC")) {
            while (c.moveToNext()) {
                out.add(new Msg(c.getInt(0) == 1, c.getString(1), c.getLong(2)));
            }
        } catch (Throwable e) {
            Log.e(TAG, "getSnapshot failed", e);
        }
        return out;
    }

    public synchronized void recordExample(String app, String contextJson, String reply, boolean accepted) {
        if (reply == null || reply.trim().isEmpty()) return;
        try {
            ContentValues cv = new ContentValues();
            cv.put("app", app == null ? "" : app);
            cv.put("context_json", contextJson == null ? "[]" : contextJson);
            cv.put("reply", reply);
            cv.put("accepted", accepted ? 1 : 0);
            cv.put("ts", System.currentTimeMillis());
            db().insert("examples", null, cv);
        } catch (Throwable e) {
            Log.e(TAG, "recordExample failed", e);
        }
    }

    public synchronized int countExamples() {
        try (Cursor c = db().rawQuery("select count(*) from examples", null)) {
            if (c.moveToFirst()) return c.getInt(0);
        } catch (Throwable e) {
            Log.e(TAG, "count failed", e);
        }
        return 0;
    }

    public synchronized int countExamples(String scope) {
        try (Cursor cursor = db().rawQuery("select count(*) from examples where app=?", new String[]{scope})) {
            return cursor.moveToFirst() ? cursor.getInt(0) : 0;
        }
    }

    public synchronized List<Example> recentExamples(String scope, int limit) {
        List<Example> examples = new ArrayList<>();
        try (Cursor cursor = db().query("examples", new String[]{"id", "app", "context_json", "reply", "accepted", "ts"},
                "app=?", new String[]{scope}, null, null, "id DESC", String.valueOf(Math.max(1, Math.min(20, limit))))) {
            while (cursor.moveToNext()) examples.add(new Example(cursor.getLong(0), cursor.getString(1),
                    cursor.getString(2), cursor.getString(3), cursor.getInt(4) == 1, cursor.getLong(5)));
        }
        return examples;
    }

    public synchronized List<Example> allExamples() {
        ArrayList<Example> out = new ArrayList<>();
        try (Cursor c = db().query("examples", new String[]{"id", "app", "context_json", "reply", "accepted", "ts"},
                null, null, null, null, "id ASC")) {
            while (c.moveToNext()) {
                out.add(new Example(c.getLong(0), c.getString(1), c.getString(2), c.getString(3), c.getInt(4) == 1, c.getLong(5)));
            }
        } catch (Throwable e) {
            Log.e(TAG, "allExamples failed", e);
        }
        return out;
    }

    /**
     * Retrieves past (context -> reply) examples with a similar conversation
     * context, using character-bigram Jaccard similarity.
     */
    public synchronized List<Example> similarExamples(String app, String queryContextJson, int limit, int pool) {
        ArrayList<Example> poolList = new ArrayList<>();
        try (Cursor c = db().query("examples", new String[]{"id", "app", "context_json", "reply", "accepted", "ts"},
                "accepted=1 AND app=?", new String[]{app}, null, null, "id DESC", String.valueOf(pool))) {
            while (c.moveToNext()) {
                poolList.add(new Example(c.getLong(0), c.getString(1), c.getString(2), c.getString(3), c.getInt(4) == 1, c.getLong(5)));
            }
        } catch (Throwable e) {
            Log.e(TAG, "similarExamples failed", e);
            return new ArrayList<>();
        }
        Set<String> q = bigrams(flatten(queryContextJson));
        final ArrayList<Example> scored = new ArrayList<>();
        final ArrayList<Double> scores = new ArrayList<>();
        for (Example e : poolList) {
            Set<String> s = bigrams(flatten(e.contextJson));
            double sim = jaccard(q, s);
            if (e.app != null && e.app.equals(app)) sim += 0.02;
            scored.add(e);
            scores.add(sim);
        }
        // insertion sort by score desc (pool is small)
        for (int i = 1; i < scored.size(); i++) {
            Example e = scored.get(i);
            double sc = scores.get(i);
            int j = i - 1;
            while (j >= 0 && scores.get(j) < sc) {
                scores.set(j + 1, scores.get(j));
                scored.set(j + 1, scored.get(j));
                j--;
            }
            scores.set(j + 1, sc);
            scored.set(j + 1, e);
        }
        ArrayList<Example> out = new ArrayList<>();
        for (int i = 0; i < scored.size() && out.size() < limit; i++) {
            if (scores.get(i) > 0.05) out.add(scored.get(i));
        }
        // With little or no captured context, still honor the user's most
        // recent phrasing inside THIS scope. Never fall back to another chat.
        if (out.isEmpty()) {
            for (Example example : poolList) {
                if (out.size() >= Math.min(limit, 2)) break;
                out.add(example);
            }
        }
        return out;
    }

    public synchronized long recordGenerationStart(String app, String contextJson, List<String> candidates) {
        try {
            JSONArray arr = new JSONArray();
            if (candidates != null) {
                for (String c : candidates) arr.put(c == null ? "" : c);
            }
            ContentValues cv = new ContentValues();
            cv.put("app", app == null ? "" : app);
            cv.put("context_json", contextJson == null ? "[]" : contextJson);
            cv.put("candidates_json", arr.toString());
            cv.put("selected_index", -1);
            cv.put("outcome", "pending");
            cv.put("ts", System.currentTimeMillis());
            return db().insert("generations", null, cv);
        } catch (Throwable e) {
            Log.e(TAG, "recordGenerationStart failed", e);
            return -1;
        }
    }

    public synchronized void updateGeneration(long id, int selectedIndex, String finalText, String outcome) {
        if (id < 0) return;
        try {
            ContentValues cv = new ContentValues();
            cv.put("selected_index", selectedIndex);
            if (finalText == null) cv.putNull("final_text");
            else cv.put("final_text", finalText);
            cv.put("outcome", outcome == null ? "ignored" : outcome);
            db().update("generations", cv, "id=?", new String[]{String.valueOf(id)});
        } catch (Throwable e) {
            Log.e(TAG, "updateGeneration failed", e);
        }
    }

    public synchronized int countGenerations() {
        try (Cursor c = db().rawQuery("select count(*) from generations", null)) {
            if (c.moveToFirst()) return c.getInt(0);
        } catch (Throwable e) {
            Log.e(TAG, "countGenerations failed", e);
        }
        return 0;
    }

    public synchronized List<Generation> allGenerations() {
        ArrayList<Generation> out = new ArrayList<>();
        try (Cursor c = db().query("generations",
                new String[]{"id", "app", "context_json", "candidates_json", "selected_index", "final_text", "outcome", "ts"},
                null, null, null, null, "id ASC")) {
            while (c.moveToNext()) {
                out.add(new Generation(c.getLong(0), c.getString(1), c.getString(2), c.getString(3),
                        c.getInt(4), c.getString(5), c.getString(6), c.getLong(7)));
            }
        } catch (Throwable e) {
            Log.e(TAG, "allGenerations failed", e);
        }
        return out;
    }

    /** Single ordered cursor creates an immutable export, without loading all rows into RAM. */
    public synchronized int writeExport(boolean generations, java.io.Writer writer) throws java.io.IOException {
        int count = 0;
        if (generations) {
            try (Cursor cursor = db().query("generations",
                    new String[]{"id", "app", "context_json", "candidates_json", "selected_index", "final_text", "outcome", "ts"},
                    null, null, null, null, "id ASC")) {
                while (cursor.moveToNext()) {
                    Generation record = new Generation(cursor.getLong(0), cursor.getString(1), cursor.getString(2),
                            cursor.getString(3), cursor.getInt(4), cursor.getString(5), cursor.getString(6), cursor.getLong(7));
                    writer.write(record.toJsonLine());
                    writer.write('\n');
                    count++;
                }
            }
        } else {
            try (Cursor cursor = db().query("examples",
                    new String[]{"id", "app", "context_json", "reply", "accepted", "ts"},
                    null, null, null, null, "id ASC")) {
                while (cursor.moveToNext()) {
                    Example record = new Example(cursor.getLong(0), cursor.getString(1), cursor.getString(2),
                            cursor.getString(3), cursor.getInt(4) == 1, cursor.getLong(5));
                    writer.write(record.toJsonLine());
                    writer.write('\n');
                    count++;
                }
            }
        }
        writer.flush();
        return count;
    }

    public synchronized void clearAll() {
        db().delete("snapshots", null, null);
        db().delete("examples", null, null);
        db().delete("generations", null, null);
    }

    public static String snapshotJson(List<Msg> msgs) {
        JSONArray arr = new JSONArray();
        try {
            for (Msg m : msgs) {
                JSONObject o = new JSONObject();
                o.put("mine", m.mine);
                o.put("text", m.text);
                arr.put(o);
            }
        } catch (Throwable ignored) {
        }
        return arr.toString();
    }

    private static String jsonString(String s) {
        if (s == null) return "null";
        StringBuilder sb = new StringBuilder(s.length() + 16);
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
            }
        }
        sb.append('"');
        return sb.toString();
    }

    private static String flatten(String contextJson) {
        if (contextJson == null) return "";
        try {
            JSONArray arr = new JSONArray(contextJson);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null) sb.append(o.optString("text")).append('\n');
            }
            return sb.toString();
        } catch (Throwable e) {
            return contextJson;
        }
    }

    private static Set<String> bigrams(String s) {
        HashSet<String> set = new HashSet<>();
        if (s == null) return set;
        String t = s.replaceAll("\\s+", "");
        for (int i = 0; i + 1 < t.length(); i++) set.add(t.substring(i, i + 2));
        return set;
    }

    private static double jaccard(Set<String> a, Set<String> b) {
        if (a.isEmpty() || b.isEmpty()) return 0;
        int inter = 0;
        for (String s : a) if (b.contains(s)) inter++;
        int union = a.size() + b.size() - inter;
        return union == 0 ? 0 : (double) inter / union;
    }

    private static final class Helper extends SQLiteOpenHelper {
        Helper(Context c) {
            super(c, "kern.db", null, 2);
        }

        @Override
        public void onCreate(SQLiteDatabase d) {
            d.execSQL("create table if not exists snapshots (" +
                    "app text not null, ord integer not null, mine integer not null, text text not null, ts integer not null, primary key(app, ord))");
            d.execSQL("create table if not exists examples (" +
                    "id integer primary key autoincrement, app text, context_json text, reply text, accepted integer, ts integer)");
            createGenerations(d);
        }

        @Override
        public void onUpgrade(SQLiteDatabase d, int oldVersion, int newVersion) {
            if (oldVersion < 2) createGenerations(d);
        }

        private void createGenerations(SQLiteDatabase d) {
            d.execSQL("create table if not exists generations (" +
                    "id integer primary key autoincrement, app text, context_json text, candidates_json text, " +
                    "selected_index integer, final_text text, outcome text, ts integer)");
        }
    }
}
