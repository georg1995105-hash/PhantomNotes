package pro.veor.notes;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteFullException;
import android.database.sqlite.SQLiteOpenHelper;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;

final class NotesLanJournal extends SQLiteOpenHelper {
    private static final byte[] ZERO = new byte[16];
    private static final byte[] OK = {'Y'}, NONE = {'N'}, RESET = {'R'}, QUOTA = {'Q'};
    private static final long LIMIT = 4L << 30, RESERVE = 8L << 20;
    private static final int CHUNK = NoteSyncTransport.CHUNK + 28, KEY_BATCH = NoteSyncTransport.CHUNK / 32;
    private static final Object JOURNAL = new Object();
    private final String scope;

    NotesLanJournal(Context app, String scope) {
        super(app, "notes-lan-journal.db", null, 1);
        this.scope = scope;
        setWriteAheadLoggingEnabled(true);
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE chunks(scope TEXT NOT NULL,id TEXT NOT NULL,content BLOB NOT NULL,PRIMARY KEY(scope,id)) WITHOUT ROWID");
        db.execSQL("CREATE TABLE revisions(seq INTEGER PRIMARY KEY,scope TEXT NOT NULL,id TEXT NOT NULL,note TEXT NOT NULL,deleted INTEGER NOT NULL,content BLOB NOT NULL,UNIQUE(scope,id))");
        db.execSQL("CREATE INDEX revision_note ON revisions(scope,note,seq)");
        db.execSQL("CREATE INDEX revision_next ON revisions(scope,seq)");
    }
    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        throw new IllegalStateException("Unsupported Notes journal schema");
    }

    byte[] request(byte[] data) throws IOException {
        synchronized (JOURNAL) { return execute(data); }
    }

    private byte[] execute(byte[] data) throws IOException {
        if (data.length == 0) throw invalid();
        SQLiteDatabase db = getWritableDatabase();
        db.setMaximumSize(LIMIT);
        try {
            switch (data[0]) {
                case 'H':
                    if (data.length < 33 || data.length > 1 + 32 * KEY_BATCH || (data.length - 1) % 32 != 0) throw invalid();
                    for (int i = 1; i < data.length; i += 32)
                        if (!has(db, "chunks", key(data, i, 32))) return NONE;
                    return OK;
                case 'G':
                    if (data.length != 33) throw invalid();
                    try (Cursor c = db.rawQuery("SELECT content FROM chunks WHERE scope=? AND id=?", args(key(data, 1, 32)))) {
                        return c.moveToFirst() ? NoteSyncTransport.message('Y', c.getBlob(0)) : NONE;
                    }
                case 'B':
                    if (data.length < 61 || data.length > 33 + CHUNK) throw invalid();
                    return putChunk(db, key(data, 1, 32), Arrays.copyOfRange(data, 33, data.length));
                case 'L':
                    if (data.length != 49) throw invalid();
                    return pull(db, data);
                case 'P':
                    if (data.length < 78 || data.length > 4096 || (data[49] != 0 && data[49] != 1)) throw invalid();
                    return publish(db, data);
                default: throw invalid();
            }
        } catch (SQLiteFullException full) {
            return QUOTA;
        }
    }

    private byte[] putChunk(SQLiteDatabase db, String key, byte[] bytes) {
        if (has(db, "chunks", key)) return OK;
        db.setMaximumSize(LIMIT - RESERVE);
        try {
            ContentValues row = new ContentValues();
            row.put("scope", scope);row.put("id", key);row.put("content", bytes);
            if (db.insertWithOnConflict("chunks", null, row, SQLiteDatabase.CONFLICT_IGNORE) < 0 && !has(db, "chunks", key))
                return QUOTA;
            return OK;
        } finally { db.setMaximumSize(LIMIT); }
    }

    private byte[] pull(SQLiteDatabase db, byte[] data) throws IOException {
        long after = ByteBuffer.wrap(data, 1, 8).getLong();
        if (!matches(db, after, data, 9) || !matches(db, ByteBuffer.wrap(data, 25, 8).getLong(), data, 33)) return RESET;
        try (Cursor c = db.rawQuery("SELECT seq,id,note,deleted,content FROM revisions WHERE scope=? AND seq>? ORDER BY seq LIMIT 1", args(Long.toString(after)))) {
            if (!c.moveToFirst()) return NONE;
            return NoteSyncTransport.message('Y', ByteBuffer.allocate(8).putLong(c.getLong(0)).array(),
                    NoteSyncTransport.binary(c.getString(1)), NoteSyncTransport.binary(c.getString(2)),
                    new byte[]{(byte)c.getInt(3)}, c.getBlob(4));
        }
    }

    private boolean matches(SQLiteDatabase db, long seq, byte[] data, int offset) throws IOException {
        String id = key(data, offset, 16);
        boolean zero = id.equals(SpaceCode.hex(ZERO));
        if (seq < 0 || seq == 0 && !zero) throw invalid();
        if (seq == 0) return true;
        try (Cursor c = db.rawQuery("SELECT id FROM revisions WHERE scope=? AND seq=?", args(Long.toString(seq)))) {
            return c.moveToFirst() && id.equals(c.getString(0));
        }
    }

    private byte[] publish(SQLiteDatabase db, byte[] data) throws IOException {
        String id = key(data,1,16), original = key(data,17,16), parent = key(data,33,16);
        String zero = SpaceCode.hex(ZERO), note = original;
        int deleted = data[49];
        byte[] content = Arrays.copyOfRange(data,50,data.length);
        if (id.equals(zero) || note.equals(zero)) throw invalid();
        db.beginTransactionNonExclusive();
        try {
            try (Cursor c = db.rawQuery("SELECT seq,note,deleted,content FROM revisions WHERE scope=? AND id=?", args(id))) {
                if (c.moveToFirst()) {
                    String prior = c.getString(1);
                    if (!(prior.equals(original) || prior.equals(id)) || c.getInt(2) != deleted || !Arrays.equals(content,c.getBlob(3))) throw invalid();
                    db.setTransactionSuccessful();
                    return ack(c.getLong(0), prior);
                }
            }
            String latest = zero;
            boolean tombstone = false;
            try (Cursor c = db.rawQuery("SELECT id,deleted FROM revisions WHERE scope=? AND note=? ORDER BY seq DESC LIMIT 1", args(note))) {
                if (c.moveToFirst()) {latest = c.getString(0);tombstone = c.getInt(1) != 0;}
            }
            if (!latest.equals(parent) || tombstone) {
                if (deleted != 0) {db.setTransactionSuccessful();return NONE;}
                try (Cursor c = db.rawQuery("SELECT 1 FROM revisions WHERE scope=? AND note=? LIMIT 1", args(id))) {
                    if (c.moveToFirst()) throw invalid();
                }
                note = id;
            }
            ContentValues row = new ContentValues();
            row.put("scope",scope);row.put("id",id);row.put("note",note);row.put("deleted",deleted);row.put("content",content);
            long seq = db.insertOrThrow("revisions",null,row);
            db.setTransactionSuccessful();
            return ack(seq,note);
        } finally {db.endTransaction();}
    }

    private boolean has(SQLiteDatabase db, String table, String id) {
        try (Cursor c = db.rawQuery("SELECT 1 FROM " + table + " WHERE scope=? AND id=?", args(id))) {return c.moveToFirst();}
    }
    private String[] args(String value) {return new String[]{scope,value};}
    private static String key(byte[] frame,int start,int length) {return SpaceCode.hex(Arrays.copyOfRange(frame,start,start+length));}
    private static byte[] ack(long seq,String id) throws IOException {
        return NoteSyncTransport.message('Y', ByteBuffer.allocate(8).putLong(seq).array(),NoteSyncTransport.binary(id));
    }
    private static IOException invalid() {return new IOException("Недопустимый запрос обмена заметками");}
}
