package com.liskovsoft.smartyoutubetv2.common.app.models.history;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;

/** Durable watch markers, independent of the existing resume-position cache.
 * All methods that access SQLite must be called on a worker thread.
 */
public final class LocalHistoryDatabase extends SQLiteOpenHelper {
    private static final int BATCH_SIZE = 400;

    public LocalHistoryDatabase(Context context) {
        super(context.getApplicationContext(), "local_watch_history.db", null, 2);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE history (profile TEXT NOT NULL, video_id TEXT NOT NULL, " +
                "watched_at INTEGER NOT NULL, PRIMARY KEY(profile, video_id))");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (oldVersion == 1 && newVersion == 2) {
            // SQLiteOpenHelper wraps the migration in a transaction. Preserve every marker and timestamp.
            db.execSQL("ALTER TABLE history RENAME TO history_v1");
            onCreate(db);
            db.execSQL("INSERT INTO history(profile,video_id,watched_at) SELECT profile,video_id,watched_at FROM history_v1");
            db.execSQL("DROP TABLE history_v1");
            return;
        }
        throw new IllegalStateException("Missing local history database migration");
    }

    public void record(String profile, Collection<String> entries) {
        if (profile == null || entries.isEmpty()) return;
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try (android.database.sqlite.SQLiteStatement insert = db.compileStatement(
                "INSERT OR IGNORE INTO history(profile,video_id,watched_at) VALUES(?,?,?)")) {
            long now = System.currentTimeMillis();
            insert.bindString(1, profile);
            insert.bindLong(3, now);
            for (String id : entries) {
                if (!HistoryVideoId.valid(id)) continue;
                insert.bindString(2, id);
                insert.executeInsert();
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    public Map<String, Boolean> find(String profile, Collection<String> ids) {
        Map<String, Boolean> result = new HashMap<>();
        if (profile == null || ids.isEmpty()) return result;
        ArrayList<String> keys = new ArrayList<>(ids);
        SQLiteDatabase db = getReadableDatabase();
        for (int offset = 0; offset < keys.size(); offset += BATCH_SIZE) {
            int end = Math.min(offset + BATCH_SIZE, keys.size());
            StringBuilder query = new StringBuilder("SELECT video_id FROM history WHERE profile=? AND video_id IN (");
            String[] args = new String[end - offset + 1];
            args[0] = profile;
            for (int i = offset; i < end; i++) {
                if (i > offset) query.append(',');
                query.append('?');
                args[i - offset + 1] = keys.get(i);
            }
            query.append(')');
            try (Cursor cursor = db.rawQuery(query.toString(), args)) {
                while (cursor.moveToNext()) {
                    result.put(cursor.getString(0), Boolean.TRUE);
                }
            }
        }
        return result;
    }

    public static final class ImportResult {
        public long added, existing, invalid, total;
    }

    /** One transaction: cancellation or invalid input leaves existing history intact. */
    ImportResult importTakeout(String profile, java.io.InputStream input, String format,
                               TakeoutReader.Check check) throws java.io.IOException {
        SQLiteDatabase db = getWritableDatabase();
        ImportResult result = new ImportResult();
        db.beginTransaction();
        try (android.database.sqlite.SQLiteStatement insert = db.compileStatement(
                "INSERT OR IGNORE INTO history(profile,video_id,watched_at) VALUES(?,?,?)");
             android.database.sqlite.SQLiteStatement update = db.compileStatement(
                     "UPDATE history SET watched_at=MIN(watched_at,?) WHERE profile=? AND video_id=? AND watched_at>?")) {
            long now = System.currentTimeMillis();
            TakeoutReader.read(input, format, (id, recordedAt) -> {
                check.check();
                if (id == null) { result.invalid++; return; }
                insert.clearBindings();
                insert.bindString(1, profile);
                insert.bindString(2, id);
                long timestamp = recordedAt > 0 && recordedAt <= now ? recordedAt : now;
                insert.bindLong(3, timestamp);
                if (insert.executeInsert() == -1) {
                    result.existing++;
                    if (recordedAt > 0 && recordedAt <= now) {
                        update.bindLong(1, recordedAt);
                        update.bindString(2, profile);
                        update.bindString(3, id);
                        update.bindLong(4, recordedAt);
                        update.executeUpdateDelete();
                    }
                } else result.added++;
            }, check);
            check.check();
            result.total = count(profile);
            db.setTransactionSuccessful();
            return result;
        } finally {
            db.endTransaction();
        }
    }

    long exportProfile(String profile, java.io.OutputStream output, TakeoutReader.Check check) throws java.io.IOException {
        android.util.JsonWriter writer = new android.util.JsonWriter(new java.io.OutputStreamWriter(output, "UTF-8"));
        long count = 0;
        writer.beginArray();
        try (Cursor cursor = getReadableDatabase().rawQuery(
                "SELECT video_id, watched_at FROM history WHERE profile=? ORDER BY video_id", new String[]{profile})) {
            while (cursor.moveToNext()) {
                check.check();
                writer.beginObject();
                writer.name("STHV").value(1);
                writer.name("titleUrl").value("https://www.youtube.com/watch?v=" + cursor.getString(0));
                writer.name("recordedAt").value(cursor.getLong(1));
                writer.endObject();
                if (++count % 256 == 0) writer.flush();
            }
        }
        check.check();
        writer.endArray();
        writer.flush();
        return count;
    }

    int clearProfile(String profile) {
        if (profile == null) throw new IllegalArgumentException("Profile required");
        return getWritableDatabase().delete("history", "profile=?", new String[]{profile});
    }

    public long count(String profile) {
        if (profile == null) return 0;
        try (Cursor cursor = getReadableDatabase().rawQuery(
                "SELECT COUNT(*) FROM history WHERE profile=?", new String[]{profile})) {
            return cursor.moveToFirst() ? cursor.getLong(0) : 0;
        }
    }
}
