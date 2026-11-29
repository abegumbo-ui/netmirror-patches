package app.abe.nmexport;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import java.util.ArrayList;
import java.util.List;

/** Reads the app's Media3 download index (exoplayer_internal.db, table ExoPlayerDownloads). */
final class Rows {
    static final int STATE_COMPLETED = 3;

    static final class Row {
        String id;
        String uri;
        String mime;
        String customKey;
        byte[] data;
        int state;
        long updateMs;
        long contentLength;
        long bytes;
    }

    private Rows() {
    }

    private static final String COLS = "id, mime_type, uri, custom_cache_key, data, state, update_time_ms, content_length, bytes_downloaded";

    static List<Row> completed(Context c) {
        return query(c, "state = " + STATE_COMPLETED, null);
    }

    static Row byId(Context c, String id) {
        List<Row> l = query(c, "id = ?", new String[]{id});
        return l.isEmpty() ? null : l.get(0);
    }

    private static List<Row> query(Context c, String where, String[] args) {
        List<Row> out = new ArrayList<>();
        SQLiteDatabase db = null;
        try {
            db = SQLiteDatabase.openDatabase(c.getDatabasePath("exoplayer_internal.db").getPath(), null,
                    SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS);
            try (Cursor cur = db.rawQuery("SELECT " + COLS + " FROM ExoPlayerDownloads WHERE " + where
                    + " ORDER BY update_time_ms DESC", args)) {
                while (cur.moveToNext()) {
                    Row r = new Row();
                    r.id = cur.getString(0);
                    r.mime = cur.getString(1);
                    r.uri = cur.getString(2);
                    r.customKey = cur.getString(3);
                    r.data = cur.getBlob(4);
                    r.state = cur.getInt(5);
                    r.updateMs = cur.getLong(6);
                    r.contentLength = cur.getLong(7);
                    r.bytes = cur.getLong(8);
                    out.add(r);
                }
            }
        } catch (Exception e) {
            L.w("download index", e);
        } finally {
            if (db != null) {
                db.close();
            }
        }
        return out;
    }
}
