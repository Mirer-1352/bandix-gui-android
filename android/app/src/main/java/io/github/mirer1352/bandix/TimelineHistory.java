package io.github.mirer1352.bandix;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashMap;
import java.util.Map;

final class TimelineHistory extends SQLiteOpenHelper {
    static final long HOUR = 3_600_000L;
    static final long DAY = 24 * HOUR;
    private static TimelineHistory instance;

    static synchronized TimelineHistory get(Context context) {
        if (instance == null) instance = new TimelineHistory(context.getApplicationContext());
        return instance;
    }

    private TimelineHistory(Context context) {
        super(context, "bandix-history.db", null, 1);
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE history (key TEXT PRIMARY KEY, fetched INTEGER NOT NULL, payload TEXT NOT NULL)");
        db.execSQL("CREATE INDEX history_fetched ON history(fetched)");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        db.execSQL("DROP TABLE history");
        onCreate(db);
    }

    record Volume(long lanDown, long lanUp, long wanDown, long wanUp) {
        long bytes(boolean lan, boolean upload) {
            return lan ? (upload ? lanUp : lanDown) : (upload ? wanUp : wanDown);
        }

        Volume plus(Volume other) {
            return new Volume(lanDown + other.lanDown, lanUp + other.lanUp,
                    wanDown + other.wanDown, wanUp + other.wanUp);
        }
    }

    record Result(Map<Long, Volume> buckets, boolean stale) {}
    private record Cached(long fetched, Map<Long, Volume> buckets) {}

    Result load(BandixClient server, String mac, long start, long end, long step, boolean force) throws Exception {
        String key = server.address() + "|" + mac + "|" + start + "|" + end + "|" + step;
        Cached saved = read(key);
        long now = System.currentTimeMillis();
        long ttl = end < now - HOUR ? HOUR : 90_000L;
        if (!force && saved != null && now - saved.fetched() < ttl) {
            return new Result(saved.buckets(), false);
        }

        Map<Long, Volume> buckets = new HashMap<>();
        try {
            if (step == DAY && start % DAY != 0) {
                // The daily API omits a first day that starts before the requested window.
                long firstEnd = Math.min(end, floor(start, DAY) + DAY);
                add(buckets, server.history("all", mac, start, firstEnd, "hourly"), start, firstEnd, step);
                if (firstEnd < end) add(buckets, server.history("all", mac, firstEnd, end, "daily"), firstEnd, end, step);
            } else {
                add(buckets, server.history("all", mac, start, end, step == DAY ? "daily" : "hourly"),
                        start, end, step);
            }
        } catch (Exception error) {
            if (saved != null) return new Result(saved.buckets(), true);
            throw error;
        }
        save(key, buckets);
        return new Result(buckets, false);
    }

    static long floor(long time, long step) {
        return Math.floorDiv(time, step) * step;
    }

    static void add(Map<Long, Volume> buckets, JSONArray rows, long start, long end, long step) {
        for (JSONObject row : MainActivity.objects(rows)) {
            long time = row.optLong("start", row.optLong("ts_ms", -1));
            if (time < 0 || time >= end || floor(time, HOUR) < floor(start, HOUR)) continue;
            Volume volume = new Volume(row.optLong("l_rx_b"), row.optLong("l_tx_b"),
                    row.optLong("w_rx_b"), row.optLong("w_tx_b"));
            buckets.merge(floor(time, step), volume, Volume::plus);
        }
    }

    private Cached read(String key) {
        try (Cursor cursor = getReadableDatabase().query("history", new String[]{"fetched", "payload"},
                "key = ?", new String[]{key}, null, null, null)) {
            if (!cursor.moveToFirst()) return null;
            JSONArray raw = new JSONArray(cursor.getString(1));
            Map<Long, Volume> buckets = new HashMap<>();
            for (int i = 0; i < raw.length(); i++) {
                JSONArray row = raw.getJSONArray(i);
                buckets.put(row.getLong(0), new Volume(row.getLong(1), row.getLong(2), row.getLong(3), row.getLong(4)));
            }
            return new Cached(cursor.getLong(0), buckets);
        } catch (Exception error) {
            if (BuildConfig.DEBUG) android.util.Log.w("BandixHistory", "Could not read history cache", error);
            return null;
        }
    }

    private void save(String key, Map<Long, Volume> buckets) {
        JSONArray raw = new JSONArray();
        for (var entry : buckets.entrySet()) {
            Volume value = entry.getValue();
            raw.put(new JSONArray().put(entry.getKey()).put(value.lanDown()).put(value.lanUp())
                    .put(value.wanDown()).put(value.wanUp()));
        }
        try {
            SQLiteDatabase db = getWritableDatabase();
            ContentValues row = new ContentValues();
            row.put("key", key);
            row.put("fetched", System.currentTimeMillis());
            row.put("payload", raw.toString());
            db.insertWithOnConflict("history", null, row, SQLiteDatabase.CONFLICT_REPLACE);
            db.execSQL("DELETE FROM history WHERE key IN (SELECT key FROM history ORDER BY fetched DESC LIMIT -1 OFFSET 240)");
        } catch (android.database.SQLException error) {
            if (BuildConfig.DEBUG) android.util.Log.w("BandixHistory", "Could not write history cache", error);
        }
    }
}
