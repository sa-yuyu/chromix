// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import io.github.chromix.core.SafeNetworkDns;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import okhttp3.CookieJar;
import okhttp3.OkHttpClient;
import org.json.JSONArray;
import org.json.JSONObject;

/** SQLite storage for the last committed subscription graph. */
public final class AdBlockLists extends SQLiteOpenHelper {
    private static final int CACHE_READ_CHUNK_BYTES = 1024 * 1024;
    private final OkHttpClient http;

    interface ProgressListener {
        void onDownloadProgress(int completed, int total);
    }

    enum Change { CACHED, METADATA, CONTENT }

    record Document(String url, String finalUrl, String body, int bodyBytes, String etag,
                    String modified, long checked, Change change) {
        static Document received(String url, String finalUrl, String body, int bytes, String etag,
                                 String modified, Document previous) {
            // The final URL is the base for relative includes and the source of rule locations.
            if (previous != null && finalUrl.equals(previous.finalUrl) && body.equals(previous.body))
                return previous.metadata(etag, modified);
            return new Document(url, finalUrl, body, bytes, etag, modified, System.currentTimeMillis(), Change.CONTENT);
        }

        Document checked(String newEtag, String newModified) {
            return metadata(newEtag == null ? etag : newEtag, newModified == null ? modified : newModified);
        }

        private Document metadata(String etag, String modified) {
            return new Document(url, finalUrl, body, bodyBytes, etag, modified, System.currentTimeMillis(), Change.METADATA);
        }

        JSONObject json() throws Exception {
            return new JSONObject().put("url", url).put("finalURL", finalUrl).put("text", body);
        }
    }

    /** Only reachable documents from accepted roots can enter the transaction. */
    static final class Batch {
        final List<String> refreshed = new ArrayList<>();
        final Map<String, String> failures = new LinkedHashMap<>();
        final List<String> failureDetails = new ArrayList<>();
        final JSONArray lists = new JSONArray();
        final Map<String, Document> documents;
        final boolean contentChanged;

        Batch(Map<String, Document> documents) {
            this.documents = Map.copyOf(documents);
            contentChanged = documents.values().stream().anyMatch(d -> d.change == Change.CONTENT);
        }
    }

    AdBlockLists(Context context) {
        this(context, new OkHttpClient.Builder()
                .dns(SafeNetworkDns.PUBLIC_ONLY)
                .followRedirects(false).followSslRedirects(false)
                .cookieJar(CookieJar.NO_COOKIES)
                .connectTimeout(6, TimeUnit.SECONDS)
                .readTimeout(12, TimeUnit.SECONDS)
                .callTimeout(20, TimeUnit.SECONDS).build());
    }
    AdBlockLists(Context context, OkHttpClient http) {
        this(context, http, "chrome-adblock-cache.db");
    }
    AdBlockLists(Context context, OkHttpClient http, String databaseName) {
        super(context, databaseName, null, 2);
        this.http = http;
    }
    @Override public synchronized void close() {
        http.dispatcher().cancelAll();
        http.connectionPool().evictAll();
        super.close();
    }
    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE lists (url TEXT PRIMARY KEY, final_url TEXT NOT NULL, body TEXT NOT NULL, etag TEXT, modified TEXT, checked INTEGER NOT NULL)");
    }
    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int version) { db.execSQL("DELETE FROM lists"); }

    @Override public void onOpen(SQLiteDatabase db) {
        super.onOpen(db);
        db.execSQL("CREATE TABLE IF NOT EXISTS snapshot_version (id INTEGER PRIMARY KEY, token TEXT NOT NULL)");
        db.execSQL("INSERT OR IGNORE INTO snapshot_version VALUES (1, hex(randomblob(16)))");
    }

    String snapshotVersion() {
        return android.database.DatabaseUtils.stringForQuery(getReadableDatabase(),
                "SELECT token FROM snapshot_version WHERE id=1", null);
    }

    synchronized boolean hasCached(String url) {
        try (Cursor c = getReadableDatabase().rawQuery("SELECT 1 FROM lists WHERE url=? LIMIT 1", new String[]{url})) {
            return c.moveToFirst();
        }
    }

    synchronized Document cached(String url) throws Exception {
        String finalUrl, etag, modified;
        long checked;
        int length;
        // Keep large bodies out of CursorWindow.
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT final_url, etag, modified, checked, length(CAST(body AS BLOB)) FROM lists WHERE url=?",
                new String[]{url})) {
            if (!c.moveToFirst()) return null;
            finalUrl = c.getString(0);
            etag = c.getString(1);
            modified = c.getString(2);
            checked = c.getLong(3);
            length = c.getInt(4);
        }
        if (length < 1 || length > SubscriptionDownload.LIST_BYTES)
            throw new java.io.IOException("订阅缓存大小无效");
        byte[] body = new byte[length];
        for (int offset = 0; offset < length;) {
            try (Cursor c = getReadableDatabase().rawQuery("SELECT substr(CAST(body AS BLOB), ?, ?) FROM lists WHERE url=?",
                    new String[]{String.valueOf(offset + 1), String.valueOf(Math.min(CACHE_READ_CHUNK_BYTES, length - offset)), url})) {
                if (!c.moveToFirst()) throw new java.io.IOException("订阅缓存不完整");
                byte[] chunk = c.getBlob(0);
                if (chunk == null || chunk.length == 0 || chunk.length > length - offset)
                    throw new java.io.IOException("订阅缓存不完整");
                System.arraycopy(chunk, 0, body, offset, chunk.length);
                offset += chunk.length;
            }
        }
        String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(body)).toString();
        return new Document(url, finalUrl, text, length, etag, modified, checked, Change.CACHED);
    }

    Map<String, Long> updateDates() {
        Map<String, Long> dates = new HashMap<>();
        try (Cursor cursor = getReadableDatabase().query("lists", new String[]{"url", "checked"},
                null, null, null, null, null)) {
            while (cursor.moveToNext()) dates.put(cursor.getString(0), cursor.getLong(1));
        }
        return dates;
    }

    public static Set<String> enabledSources(JSONObject config) {
        Set<String> urls = new LinkedHashSet<>();
        JSONArray sources = config == null ? null : config.optJSONArray("subscriptions");
        if (sources == null) return urls;
        for (int i = 0; i < sources.length(); i++) {
            JSONObject source = sources.optJSONObject(i);
            if (source != null && source.optBoolean("enabled") && !source.optString("url").isEmpty())
                urls.add(source.optString("url"));
        }
        return urls;
    }

    static boolean mayContainDirectives(String body) {
        return body != null && body.contains("!#");
    }

    interface IncludePlanner {
        JSONArray urls(String text, String url) throws Exception;
        void redirect(String url, String next) throws Exception;
    }

    Batch prepare(JSONObject config, Set<String> refresh, BooleanSupplier current,
                  IncludePlanner planner) throws Exception {
        return prepare(config, refresh, current, planner, false, null);
    }

    Batch prepare(JSONObject config, Set<String> refresh, BooleanSupplier current,
                  IncludePlanner planner, boolean toleratePartialFailures) throws Exception {
        return prepare(config, refresh, current, planner, toleratePartialFailures, null);
    }

    Batch prepare(JSONObject config, Set<String> refresh, BooleanSupplier current,
                  IncludePlanner planner, boolean toleratePartialFailures, ProgressListener progress) throws Exception {
        return new SubscriptionRefresh(this, new SubscriptionDownload(http), planner, current, toleratePartialFailures)
                .prepare(config, refresh, progress);
    }

    static final class UpdateFailure extends java.io.IOException {
        final String url;
        UpdateFailure(String url, Exception cause) {
            super(cause.getMessage(), cause);
            this.url = url;
        }
    }

    void commit(Batch batch) {
        commit(batch, () -> true);
    }

    String commit(Batch batch, BooleanSupplier current) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            List<String> stale = new ArrayList<>();
            try (Cursor c = db.rawQuery("SELECT url FROM lists", null)) {
                while (c.moveToNext()) {
                    String url = c.getString(0);
                    if (!batch.documents.containsKey(url)) stale.add(url);
                }
            }
            for (String url : stale) db.delete("lists", "url=?", new String[]{url});
            for (Document doc : batch.documents.values()) write(db, doc);
            if (!current.getAsBoolean()) throw new CancellationException();
            if (batch.contentChanged || !stale.isEmpty())
                db.execSQL("UPDATE snapshot_version SET token=hex(randomblob(16)) WHERE id=1");
            String version = snapshotVersion();
            db.setTransactionSuccessful();
            return version;
        } finally { db.endTransaction(); }
    }

    private static void write(SQLiteDatabase db, Document doc) {
        if (doc.change == Change.CACHED) return;
        ContentValues row = new ContentValues();
        row.put("etag", doc.etag);
        row.put("modified", doc.modified);
        row.put("checked", doc.checked);
        if (doc.change == Change.METADATA) {
            if (db.update("lists", row, "url=?", new String[]{doc.url}) != 1)
                throw new IllegalStateException("订阅子列表缓存不完整");
            return;
        }
        row.put("url", doc.url);
        row.put("final_url", doc.finalUrl);
        row.put("body", doc.body);
        db.replaceOrThrow("lists", null, row);
    }
}
