package io.mirofish.pocket;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Projects on disk. The two arrays that keep growing are stored one element per row. */
final class Store extends SQLiteOpenHelper {
    static final class Newer extends IllegalStateException {
        Newer() { super("这些项目由更新版本的 App 保存，请安装新版后再打开"); }
    }

    private static final String[] GROWING = {"events", "graph"};
    /** One project spans several queries: the page reads through its own instance while a job writes. */
    private static final Object DISK = new Object();
    /** What each row holds on disk, so that a save touches only the rows that differ. */
    private final Map<Long, Map<String, List<String>>> known = new HashMap<>();

    Store(Context context) { super(context.getApplicationContext(), "studio.db", null, 2); }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE projects(id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT, data TEXT, updated INTEGER, state TEXT)");
        rows(db);
    }

    private static void rows(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE rows(project INTEGER, kind TEXT, seq INTEGER, data TEXT, PRIMARY KEY(project, kind, seq))");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int old, int version) {
        // One step per version; a new version adds its own "if (old < n)" below.
        if (old < 2) {
            db.execSQL("ALTER TABLE projects ADD COLUMN updated INTEGER");
            db.execSQL("ALTER TABLE projects ADD COLUMN state TEXT");
            rows(db);
        }
    }

    @Override public void onDowngrade(SQLiteDatabase db, int old, int version) { throw new Newer(); }

    static String state(JSONObject p) throws JSONException {
        if (p.has("report")) return "done";
        String by = p.optString("pausedBy");
        if (by.equals("error")) return "failed";
        if (!by.isEmpty()) return "paused";
        return Studio.prepared(p) ? "running" : "preparing";
    }

    // Android cursor rows are bounded. Read large archives in SQLite character windows.
    private String data(SQLiteDatabase db, long id) throws IOException {
        StringBuilder data = new StringBuilder();
        for (int start = 1; ; start += 100000) {
            try (Cursor c = db.rawQuery("SELECT substr(data,?,100000),length(data) FROM projects WHERE id=?",
                    new String[]{String.valueOf(start), String.valueOf(id)})) {
                if (!c.moveToFirst()) throw new IOException("本机项目不存在");
                data.append(c.getString(0));
                if (start + 99999 >= c.getInt(1)) break;
            }
        }
        return data.toString();
    }

    private Map<String, List<String>> stored(SQLiteDatabase db, long id) {
        Map<String, List<String>> rows = new HashMap<>();
        for (String kind : GROWING) rows.put(kind, new ArrayList<>());
        try (Cursor c = db.rawQuery("SELECT kind,data FROM rows WHERE project=? ORDER BY kind,seq",
                new String[]{String.valueOf(id)})) {
            while (c.moveToNext()) rows.get(c.getString(0)).add(c.getString(1));
        }
        return rows;
    }

    /** Version 1 kept both arrays inside the project text; either form is accepted. */
    JSONObject load(long id) throws IOException, JSONException {
        JSONObject p;
        Map<String, List<String>> rows;
        synchronized (DISK) {
            SQLiteDatabase db = getWritableDatabase();
            p = new JSONObject(data(db, id));
            rows = stored(db, id);
        }
        for (String kind : GROWING) {
            List<String> list = rows.get(kind);
            if (p.has(kind) || kind.equals("graph") && list.isEmpty() && !p.has("actors")) continue;
            JSONArray array = new JSONArray();
            for (String row : list) array.put(new JSONObject(row));
            p.put(kind, array);
        }
        known.put(id, rows);
        // Older builds saved the finished micro-blog half of one actor as "draft".
        JSONObject draft = p.optJSONObject("draft");
        if (draft != null) {
            p.remove("draft");
            p.put("pending", new JSONObject().put("round", draft.getInt("round")).put("items", new JSONObject()
                    .put(String.valueOf(draft.getInt("actor")), new JSONObject().put("micro", draft))));
        }
        return p.put("id", id);
    }

    /** One transaction for the project row and every changed array element. Id 0 inserts. */
    void save(JSONObject p, long id) throws IOException, JSONException {
        synchronized (DISK) {
            write(p, id);
        }
    }

    private void write(JSONObject p, long id) throws IOException, JSONException {
        SQLiteDatabase db = getWritableDatabase();
        JSONObject head = new JSONObject();
        for (Iterator<String> keys = p.keys(); keys.hasNext(); ) {
            String key = keys.next();
            if (!key.equals("events") && !key.equals("graph")) head.put(key, p.get(key));
        }
        ContentValues row = new ContentValues();
        row.put("title", p.getString("title"));
        row.put("data", head.toString());
        row.put("updated", System.currentTimeMillis());
        row.put("state", state(p));
        Map<String, List<String>> next = new HashMap<>();
        db.beginTransaction();
        try {
            if (id == 0) id = db.insertOrThrow("projects", null, row);
            else if (db.update("projects", row, "id=?", new String[]{String.valueOf(id)}) != 1)
                throw new IOException("项目已删除");
            Map<String, List<String>> old = known.get(id);
            if (old == null) old = stored(db, id);
            for (String kind : GROWING) {
                JSONArray array = p.optJSONArray(kind);
                List<String> before = old.get(kind), after = new ArrayList<>();
                for (int i = 0; array != null && i < array.length(); i++) {
                    String text = array.get(i).toString();
                    after.add(text);
                    if (i < before.size() && before.get(i).equals(text)) continue;
                    ContentValues item = new ContentValues();
                    item.put("project", id);
                    item.put("kind", kind);
                    item.put("seq", i + 1);
                    item.put("data", text);
                    db.insertWithOnConflict("rows", null, item, SQLiteDatabase.CONFLICT_REPLACE);
                }
                if (before.size() > after.size()) db.delete("rows", "project=? AND kind=? AND seq>?",
                        new String[]{String.valueOf(id), kind, String.valueOf(after.size())});
                next.put(kind, after);
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        known.put(id, next);
        p.put("id", id);
    }

    void delete(long id) {
        synchronized (DISK) {
            erase(id);
        }
    }

    private void erase(long id) {
        SQLiteDatabase db = getWritableDatabase();
        String[] where = {String.valueOf(id)};
        db.beginTransaction();
        try {
            db.delete("rows", "project=?", where);
            db.delete("projects", "id=?", where);
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        known.remove(id);
    }

    String title(long id) {
        synchronized (DISK) {
            try (Cursor c = getReadableDatabase().rawQuery("SELECT title FROM projects WHERE id=?",
                    new String[]{String.valueOf(id)})) {
                return c.moveToFirst() ? c.getString(0) : "";
            }
        }
    }

    /** A damaged project still gets a row, so that it can be seen and deleted. */
    JSONArray list(long running) throws JSONException {
        synchronized (DISK) {
            return summaries(running);
        }
    }

    private JSONArray summaries(long running) throws JSONException {
        SQLiteDatabase db = getWritableDatabase();
        JSONArray items = new JSONArray();
        try (Cursor c = db.rawQuery("SELECT id,title,state,updated FROM projects ORDER BY id DESC", null)) {
            while (c.moveToNext()) {
                long id = c.getLong(0);
                String state = c.getString(2);
                JSONObject item = new JSONObject().put("id", id).put("title", c.isNull(1) ? "" : c.getString(1))
                        .put("updated", c.getLong(3)).put("size", 0).put("rounds", 0).put("done", 0).put("hasReport", false);
                try {
                    JSONObject p = new JSONObject(data(db, id));
                    int size = p.optInt("size"), events;
                    if (p.has("events")) events = p.getJSONArray("events").length();
                    else try (Cursor n = db.rawQuery("SELECT count(*) FROM rows WHERE project=? AND kind='events'",
                            new String[]{String.valueOf(id)})) {
                        n.moveToFirst();
                        events = n.getInt(0);
                    }
                    item.put("size", size).put("rounds", p.optInt("rounds")).put("done", size > 0 ? events / size : 0)
                            .put("hasReport", p.has("report"));
                    // Projects from version 1 have no stored state.
                    if (state == null) state = p.has("report") ? "done" : "paused";
                } catch (IOException | JSONException | RuntimeException damaged) {
                    state = "failed";
                }
                // Without its job, "running" only means that the app was killed mid-way.
                if (id != running && (state.equals("running") || state.equals("preparing"))) state = "paused";
                items.put(item.put("state", state));
            }
        }
        return items;
    }
}
