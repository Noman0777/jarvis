package com.aria.browser;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.webkit.MimeTypeMap;
import android.webkit.URLUtil;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Segmented download engine (UC-Browser style), framework APIs only.
 *
 * - Probes the server with HEAD (falling back to a 1-byte ranged GET).
 * - If the server supports Range requests and the file is big enough, the
 *   file is split into up to {@link #CHUNKS} parallel ranged connections,
 *   each writing to its own part file in the app cache.
 * - Otherwise it falls back to a single stream.
 * - Pause/resume: part files stay on disk and state is persisted as JSON in
 *   the files dir, so a paused download survives an app restart and resumes
 *   with Range headers from the exact byte each chunk reached.
 * - Finished files are published to Downloads/ARIA Browser through
 *   MediaStore (API 29+), with a MediaStore.Files fallback on API 26-28,
 *   so they can be opened with a plain content:// Uri (no FileProvider,
 *   which is AndroidX).
 * - Progress is shown in a notification. Downloads run on background
 *   threads in the app process (no foreground service); if Android kills
 *   the process the download is marked paused and can be resumed.
 */
public final class DownloadEngine {

    public static final String STATUS_QUEUED = "Queued";
    public static final String STATUS_DOWNLOADING = "Downloading";
    public static final String STATUS_PAUSED = "Paused";
    public static final String STATUS_MERGING = "Finishing";
    public static final String STATUS_COMPLETE = "Complete";
    public static final String STATUS_FAILED = "Failed";

    private static final int CHUNKS = 8;
    private static final long MIN_SEGMENTED_BYTES = 1024L * 1024L;
    private static final String CHANNEL_ID = "aria_downloads";
    private static final String STATE_FILE = "downloads.json";

    public static final class Item {
        public String id;
        public String url;
        public String fileName;
        public String mimeType;
        public String userAgent;
        public String cookie;
        public String status = STATUS_QUEUED;
        public String mediaUri;
        public String error;
        public long total = -1;
        public long downloaded = 0;
        public long created = System.currentTimeMillis();
        public boolean supportsRange = false;
        public long[] chunkStart = new long[0];
        public long[] chunkEnd = new long[0];   // inclusive; -1 = open ended
        public long[] chunkDone = new long[0];

        public volatile boolean pauseRequested = false;
        public volatile boolean cancelRequested = false;
        public volatile long speedBps = 0;

        public int percent() {
            if (total <= 0) {
                return -1;
            }
            long pct = downloaded * 100L / total;
            if (pct < 0) {
                pct = 0;
            }
            if (pct > 100) {
                pct = 100;
            }
            return (int) pct;
        }

        public long etaSeconds() {
            if (total <= 0 || speedBps <= 0 || downloaded >= total) {
                return -1;
            }
            return (total - downloaded) / speedBps;
        }
    }

    private static DownloadEngine instance;

    public static synchronized DownloadEngine get(Context context) {
        if (instance == null) {
            instance = new DownloadEngine(context.getApplicationContext());
        }
        return instance;
    }

    private final Context appContext;
    private final List<Item> items = new ArrayList<Item>();
    private final ExecutorService pool = Executors.newCachedThreadPool();

    private DownloadEngine(Context context) {
        appContext = context;
        createChannel();
        loadState();
    }

    // ---- public API -----------------------------------------------------

    public List<Item> items() {
        synchronized (items) {
            return new ArrayList<Item>(items);
        }
    }

    public Item start(String url, String userAgent, String contentDisposition,
                      String mimeType, String cookie) {
        Item item = new Item();
        item.id = UUID.randomUUID().toString();
        item.url = url;
        item.userAgent = userAgent;
        item.cookie = cookie;
        item.mimeType = mimeType;
        item.fileName = sanitizeFileName(
                URLUtil.guessFileName(url, contentDisposition, mimeType));
        synchronized (items) {
            items.add(0, item);
        }
        saveState();
        launch(item);
        return item;
    }

    public void pause(Item item) {
        if (STATUS_DOWNLOADING.equals(item.status)
                || STATUS_QUEUED.equals(item.status)) {
            item.pauseRequested = true;
        }
    }

    public void resume(Item item) {
        if (STATUS_PAUSED.equals(item.status) || STATUS_FAILED.equals(item.status)) {
            item.pauseRequested = false;
            item.cancelRequested = false;
            item.error = null;
            item.status = STATUS_QUEUED;
            saveState();
            launch(item);
        }
    }

    public void delete(Item item) {
        item.cancelRequested = true;
        item.pauseRequested = true;
        synchronized (items) {
            items.remove(item);
        }
        deleteRecursively(partDir(item));
        cancelNotification(item);
        saveState();
    }

    public void clearFinished() {
        synchronized (items) {
            for (int i = items.size() - 1; i >= 0; i--) {
                Item it = items.get(i);
                if (STATUS_COMPLETE.equals(it.status)
                        || STATUS_FAILED.equals(it.status)) {
                    items.remove(i);
                }
            }
        }
        saveState();
    }

    // ---- download core --------------------------------------------------

    private void launch(final Item item) {
        pool.execute(new Runnable() {
            @Override
            public void run() {
                runDownload(item);
            }
        });
    }

    private void runDownload(Item item) {
        item.status = STATUS_DOWNLOADING;
        item.speedBps = 0;
        notifyProgress(item);
        try {
            if (item.chunkStart.length == 0) {
                probe(item);
                planChunks(item);
            } else if (!item.supportsRange) {
                // Single-stream resume cannot seek: restart that chunk.
                item.chunkDone[0] = 0;
                File part = partFile(item, 0);
                if (part.exists() && !part.delete()) {
                    // best effort; opening with append=false truncates anyway
                }
            }
            // Reconcile persisted progress with what is really on disk.
            long sum = 0;
            for (int i = 0; i < item.chunkDone.length; i++) {
                File part = partFile(item, i);
                long onDisk = part.exists() ? part.length() : 0;
                long chunkLen = chunkLength(item, i);
                if (chunkLen >= 0 && onDisk > chunkLen) {
                    onDisk = chunkLen;
                }
                item.chunkDone[i] = onDisk;
                sum += onDisk;
            }
            item.downloaded = sum;
            saveState();

            downloadChunks(item);

            if (item.cancelRequested) {
                return;
            }
            if (item.pauseRequested) {
                item.status = STATUS_PAUSED;
                item.speedBps = 0;
                saveState();
                notifyProgress(item);
                return;
            }
            if (item.total > 0 && item.downloaded < item.total) {
                throw new IOException("Incomplete download: "
                        + item.downloaded + " of " + item.total + " bytes");
            }

            item.status = STATUS_MERGING;
            notifyProgress(item);
            Uri published = mergeAndPublish(item);
            item.mediaUri = published == null ? null : published.toString();
            item.status = STATUS_COMPLETE;
            item.speedBps = 0;
            if (item.total > 0) {
                item.downloaded = item.total;
            }
            deleteRecursively(partDir(item));
            saveState();
            notifyProgress(item);
        } catch (Exception e) {
            if (item.cancelRequested) {
                return;
            }
            if (item.pauseRequested) {
                item.status = STATUS_PAUSED;
            } else {
                item.status = STATUS_FAILED;
                item.error = e.getMessage() == null
                        ? e.getClass().getSimpleName() : e.getMessage();
            }
            item.speedBps = 0;
            saveState();
            notifyProgress(item);
        }
    }

    private long chunkLength(Item item, int i) {
        if (item.chunkEnd[i] < 0) {
            return -1;
        }
        return item.chunkEnd[i] - item.chunkStart[i] + 1;
    }

    /** HEAD first; if that fails or gives no size, a 1-byte ranged GET. */
    private void probe(Item item) throws IOException {
        HttpURLConnection conn = null;
        try {
            conn = open(item, item.url, -1, -1, "HEAD");
            int code = conn.getResponseCode();
            if (code >= 200 && code < 300) {
                long len = parseLong(conn.getHeaderField("Content-Length"), -1);
                String accept = conn.getHeaderField("Accept-Ranges");
                item.supportsRange = accept != null
                        && accept.toLowerCase(Locale.US).contains("bytes");
                if (len > 0) {
                    item.total = len;
                }
                applyContentHeaders(item, conn);
                if (item.total > 0 && item.supportsRange) {
                    return;
                }
            }
        } catch (IOException ignored) {
            // fall through to ranged GET probe
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }

        conn = null;
        try {
            conn = open(item, item.url, 0, 0, "GET");
            int code = conn.getResponseCode();
            if (code == 206) {
                item.supportsRange = true;
                String range = conn.getHeaderField("Content-Range");
                long total = parseContentRangeTotal(range);
                if (total > 0) {
                    item.total = total;
                }
            } else if (code >= 200 && code < 300) {
                item.supportsRange = false;
                long len = parseLong(conn.getHeaderField("Content-Length"), -1);
                if (len > 0) {
                    item.total = len;
                }
            } else {
                throw new IOException("Server replied HTTP " + code);
            }
            applyContentHeaders(item, conn);
            drainQuietly(conn);
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private void applyContentHeaders(Item item, HttpURLConnection conn) {
        String disposition = conn.getHeaderField("Content-Disposition");
        if (disposition != null) {
            String name = URLUtil.guessFileName(item.url, disposition, item.mimeType);
            if (name != null && name.length() > 0) {
                item.fileName = sanitizeFileName(name);
            }
        }
        String type = conn.getContentType();
        if (type != null) {
            int semi = type.indexOf(';');
            if (semi > 0) {
                type = type.substring(0, semi);
            }
            type = type.trim();
            if (type.length() > 0 && !"application/octet-stream".equals(type)) {
                item.mimeType = type;
            }
        }
    }

    private void planChunks(Item item) {
        if (item.supportsRange && item.total >= MIN_SEGMENTED_BYTES) {
            int count = CHUNKS;
            long chunkSize = item.total / count;
            item.chunkStart = new long[count];
            item.chunkEnd = new long[count];
            item.chunkDone = new long[count];
            for (int i = 0; i < count; i++) {
                item.chunkStart[i] = i * chunkSize;
                item.chunkEnd[i] = (i == count - 1)
                        ? item.total - 1
                        : (i + 1) * chunkSize - 1;
            }
        } else {
            item.chunkStart = new long[]{0};
            item.chunkEnd = new long[]{item.total > 0 ? item.total - 1 : -1};
            item.chunkDone = new long[]{0};
            if (item.total <= 0) {
                item.supportsRange = false;
            }
        }
    }

    private void downloadChunks(final Item item) throws IOException {
        final int count = item.chunkStart.length;
        final CountDownLatch latch = new CountDownLatch(count);
        final AtomicReference<String> failure = new AtomicReference<String>(null);
        ExecutorService chunkPool = Executors.newFixedThreadPool(count);
        final long[] lastTick = new long[]{System.currentTimeMillis()};
        final long[] lastBytes = new long[]{item.downloaded};

        for (int i = 0; i < count; i++) {
            final int index = i;
            chunkPool.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        downloadChunk(item, index, lastTick, lastBytes);
                    } catch (Exception e) {
                        if (!item.pauseRequested && !item.cancelRequested) {
                            failure.compareAndSet(null,
                                    e.getMessage() == null
                                            ? e.getClass().getSimpleName()
                                            : e.getMessage());
                        }
                    } finally {
                        latch.countDown();
                    }
                }
            });
        }
        chunkPool.shutdown();
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Download interrupted");
        }
        String error = failure.get();
        if (error != null && !item.pauseRequested && !item.cancelRequested) {
            throw new IOException(error);
        }
    }

    private void downloadChunk(Item item, int index,
                               long[] lastTick, long[] lastBytes) throws IOException {
        long chunkLen = chunkLength(item, index);
        if (chunkLen >= 0 && item.chunkDone[index] >= chunkLen) {
            return; // already complete (resume)
        }
        File part = partFile(item, index);
        File parent = part.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }

        long from = item.chunkStart[index] + item.chunkDone[index];
        long to = item.chunkEnd[index];
        boolean ranged = item.supportsRange && (from > 0 || to >= 0);

        HttpURLConnection conn = open(item, item.url,
                ranged ? from : -1, ranged ? to : -1, "GET");
        try {
            int code = conn.getResponseCode();
            if (ranged && from > 0 && code == 200) {
                throw new IOException("Server ignored Range request");
            }
            if (code != 200 && code != 206) {
                throw new IOException("Server replied HTTP " + code);
            }
            if (item.total <= 0 && code == 200) {
                long len = parseLong(conn.getHeaderField("Content-Length"), -1);
                if (len > 0) {
                    item.total = len;
                }
            }

            InputStream in = conn.getInputStream();
            OutputStream out = new FileOutputStream(part, item.chunkDone[index] > 0);
            try {
                byte[] buffer = new byte[32 * 1024];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    if (item.pauseRequested || item.cancelRequested) {
                        break;
                    }
                    if (chunkLen >= 0) {
                        long remaining = chunkLen - item.chunkDone[index];
                        if (remaining <= 0) {
                            break;
                        }
                        if (read > remaining) {
                            read = (int) remaining;
                        }
                    }
                    out.write(buffer, 0, read);
                    item.chunkDone[index] += read;
                    synchronized (item) {
                        item.downloaded += read;
                        long now = System.currentTimeMillis();
                        if (now - lastTick[0] >= 500) {
                            long deltaBytes = item.downloaded - lastBytes[0];
                            long deltaMs = now - lastTick[0];
                            if (deltaMs > 0) {
                                item.speedBps = deltaBytes * 1000L / deltaMs;
                            }
                            lastTick[0] = now;
                            lastBytes[0] = item.downloaded;
                            notifyProgress(item);
                            saveStateThrottled(item);
                        }
                    }
                }
                out.flush();
            } finally {
                try {
                    out.close();
                } catch (IOException ignored) {
                }
                try {
                    in.close();
                } catch (IOException ignored) {
                }
            }
        } finally {
            conn.disconnect();
        }
    }

    /**
     * Opens a connection, following redirects manually (HttpURLConnection
     * will not follow http -> https). Range headers are re-applied on each hop.
     */
    private HttpURLConnection open(Item item, String urlString,
                                   long rangeFrom, long rangeTo,
                                   String method) throws IOException {
        String current = urlString;
        for (int hop = 0; hop < 6; hop++) {
            URL url = new URL(current);
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(20000);
            conn.setReadTimeout(30000);
            conn.setRequestMethod(method);
            conn.setRequestProperty("Accept-Encoding", "identity");
            if (item.userAgent != null && item.userAgent.length() > 0) {
                conn.setRequestProperty("User-Agent", item.userAgent);
            }
            if (item.cookie != null && item.cookie.length() > 0) {
                conn.setRequestProperty("Cookie", item.cookie);
            }
            if (rangeFrom >= 0) {
                String range = "bytes=" + rangeFrom + "-"
                        + (rangeTo >= rangeFrom ? String.valueOf(rangeTo) : "");
                conn.setRequestProperty("Range", range);
            }
            int code = conn.getResponseCode();
            if (code == 301 || code == 302 || code == 303
                    || code == 307 || code == 308) {
                String location = conn.getHeaderField("Location");
                conn.disconnect();
                if (location == null || location.length() == 0) {
                    throw new IOException("Redirect without Location header");
                }
                current = new URL(url, location).toString();
                if (code == 303) {
                    method = "GET";
                }
                continue;
            }
            return conn;
        }
        throw new IOException("Too many redirects");
    }

    // ---- merge + publish ------------------------------------------------

    private Uri mergeAndPublish(Item item) throws IOException {
        String mime = item.mimeType;
        if (mime == null || mime.length() == 0) {
            String ext = MimeTypeMap.getFileExtensionFromUrl(item.fileName);
            mime = ext == null ? null
                    : MimeTypeMap.getSingleton().getMimeTypeFromExtension(
                            ext.toLowerCase(Locale.US));
            if (mime == null) {
                mime = "application/octet-stream";
            }
            item.mimeType = mime;
        }

        ContentResolver resolver = appContext.getContentResolver();
        Uri collection;
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, item.fileName);
        values.put(MediaStore.MediaColumns.MIME_TYPE, mime);

        if (Build.VERSION.SDK_INT >= 29) {
            collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
            values.put(MediaStore.MediaColumns.RELATIVE_PATH,
                    Environment.DIRECTORY_DOWNLOADS + "/ARIA Browser");
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);
        } else {
            // API 26-28: write to the app-specific Downloads dir and register
            // it in MediaStore.Files so we still get an openable content Uri.
            File dir = new File(appContext.getExternalFilesDir(
                    Environment.DIRECTORY_DOWNLOADS), "ARIA Browser");
            if (!dir.exists()) {
                dir.mkdirs();
            }
            File dest = uniqueFile(dir, item.fileName);
            copyPartsTo(item, new FileOutputStream(dest));
            values.put(MediaStore.MediaColumns.DATA, dest.getAbsolutePath());
            Uri uri = resolver.insert(
                    MediaStore.Files.getContentUri("external"), values);
            return uri != null ? uri : Uri.fromFile(dest);
        }

        Uri uri = resolver.insert(collection, values);
        if (uri == null) {
            throw new IOException("Could not create file in Downloads");
        }
        OutputStream out = resolver.openOutputStream(uri);
        if (out == null) {
            resolver.delete(uri, null, null);
            throw new IOException("Could not open Downloads file for writing");
        }
        try {
            copyPartsTo(item, out);
        } catch (IOException e) {
            resolver.delete(uri, null, null);
            throw e;
        }
        ContentValues done = new ContentValues();
        done.put(MediaStore.MediaColumns.IS_PENDING, 0);
        resolver.update(uri, done, null, null);
        return uri;
    }

    private void copyPartsTo(Item item, OutputStream out) throws IOException {
        try {
            byte[] buffer = new byte[64 * 1024];
            for (int i = 0; i < item.chunkStart.length; i++) {
                File part = partFile(item, i);
                if (!part.exists()) {
                    continue;
                }
                InputStream in = new FileInputStream(part);
                try {
                    int read;
                    while ((read = in.read(buffer)) != -1) {
                        out.write(buffer, 0, read);
                    }
                } finally {
                    in.close();
                }
            }
            out.flush();
        } finally {
            out.close();
        }
    }

    private File uniqueFile(File dir, String name) {
        File file = new File(dir, name);
        if (!file.exists()) {
            return file;
        }
        String base = name;
        String ext = "";
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            base = name.substring(0, dot);
            ext = name.substring(dot);
        }
        for (int i = 1; i < 1000; i++) {
            file = new File(dir, base + " (" + i + ")" + ext);
            if (!file.exists()) {
                return file;
            }
        }
        return file;
    }

    // ---- files / state --------------------------------------------------

    private File partDir(Item item) {
        return new File(new File(appContext.getCacheDir(), "aria-downloads"), item.id);
    }

    private File partFile(Item item, int index) {
        return new File(partDir(item), "part" + index);
    }

    private void deleteRecursively(File file) {
        if (file == null || !file.exists()) {
            return;
        }
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (int i = 0; i < children.length; i++) {
                    deleteRecursively(children[i]);
                }
            }
        }
        file.delete();
    }

    private long lastSaveMs = 0;

    private synchronized void saveStateThrottled(Item item) {
        long now = System.currentTimeMillis();
        if (now - lastSaveMs >= 2000) {
            lastSaveMs = now;
            saveState();
        }
    }

    public synchronized void saveState() {
        try {
            JSONArray arr = new JSONArray();
            List<Item> snapshot = items();
            for (int i = 0; i < snapshot.size(); i++) {
                Item it = snapshot.get(i);
                JSONObject o = new JSONObject();
                o.put("id", it.id);
                o.put("url", it.url);
                o.put("fileName", it.fileName);
                o.put("mimeType", it.mimeType == null ? "" : it.mimeType);
                o.put("userAgent", it.userAgent == null ? "" : it.userAgent);
                o.put("cookie", it.cookie == null ? "" : it.cookie);
                o.put("status", it.status);
                o.put("mediaUri", it.mediaUri == null ? "" : it.mediaUri);
                o.put("error", it.error == null ? "" : it.error);
                o.put("total", it.total);
                o.put("downloaded", it.downloaded);
                o.put("created", it.created);
                o.put("supportsRange", it.supportsRange);
                o.put("chunkStart", longArrayToJson(it.chunkStart));
                o.put("chunkEnd", longArrayToJson(it.chunkEnd));
                o.put("chunkDone", longArrayToJson(it.chunkDone));
                arr.put(o);
            }
            File file = new File(appContext.getFilesDir(), STATE_FILE);
            FileOutputStream out = new FileOutputStream(file);
            try {
                out.write(arr.toString().getBytes("UTF-8"));
            } finally {
                out.close();
            }
        } catch (Exception ignored) {
            // State persistence is best-effort; part files still allow resume
            // within this process.
        }
    }

    private void loadState() {
        File file = new File(appContext.getFilesDir(), STATE_FILE);
        if (!file.exists()) {
            return;
        }
        try {
            FileInputStream in = new FileInputStream(file);
            byte[] data = new byte[(int) file.length()];
            int offset = 0;
            int read;
            while (offset < data.length
                    && (read = in.read(data, offset, data.length - offset)) != -1) {
                offset += read;
            }
            in.close();
            JSONArray arr = new JSONArray(new String(data, 0, offset, "UTF-8"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) {
                    continue;
                }
                Item it = new Item();
                it.id = o.optString("id");
                it.url = o.optString("url");
                it.fileName = o.optString("fileName", "download");
                it.mimeType = emptyToNull(o.optString("mimeType"));
                it.userAgent = emptyToNull(o.optString("userAgent"));
                it.cookie = emptyToNull(o.optString("cookie"));
                it.status = o.optString("status", STATUS_PAUSED);
                it.mediaUri = emptyToNull(o.optString("mediaUri"));
                it.error = emptyToNull(o.optString("error"));
                it.total = o.optLong("total", -1);
                it.downloaded = o.optLong("downloaded", 0);
                it.created = o.optLong("created", System.currentTimeMillis());
                it.supportsRange = o.optBoolean("supportsRange", false);
                it.chunkStart = jsonToLongArray(o.optJSONArray("chunkStart"));
                it.chunkEnd = jsonToLongArray(o.optJSONArray("chunkEnd"));
                it.chunkDone = jsonToLongArray(o.optJSONArray("chunkDone"));
                // Anything that was mid-flight when the process died is paused.
                if (STATUS_DOWNLOADING.equals(it.status)
                        || STATUS_QUEUED.equals(it.status)
                        || STATUS_MERGING.equals(it.status)) {
                    it.status = STATUS_PAUSED;
                }
                if (it.id.length() > 0 && it.url.length() > 0) {
                    items.add(it);
                }
            }
        } catch (Exception ignored) {
            items.clear();
        }
    }

    private JSONArray longArrayToJson(long[] values) {
        JSONArray arr = new JSONArray();
        for (int i = 0; i < values.length; i++) {
            arr.put(values[i]);
        }
        return arr;
    }

    private long[] jsonToLongArray(JSONArray arr) {
        if (arr == null) {
            return new long[0];
        }
        long[] out = new long[arr.length()];
        for (int i = 0; i < arr.length(); i++) {
            out[i] = arr.optLong(i, 0);
        }
        return out;
    }

    private String emptyToNull(String s) {
        return (s == null || s.length() == 0) ? null : s;
    }

    // ---- notifications --------------------------------------------------

    private void createChannel() {
        NotificationManager nm = (NotificationManager)
                appContext.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null && nm.getNotificationChannel(CHANNEL_ID) == null) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID, "Downloads", NotificationManager.IMPORTANCE_LOW);
            channel.setDescription("ARIA Browser download progress");
            nm.createNotificationChannel(channel);
        }
    }

    private int notificationId(Item item) {
        return 1000 + Math.abs(item.id.hashCode() % 100000);
    }

    private void notifyProgress(Item item) {
        NotificationManager nm = (NotificationManager)
                appContext.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) {
            return;
        }
        Intent intent = new Intent(appContext, DownloadsActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pending = PendingIntent.getActivity(
                appContext, notificationId(item), intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        boolean active = STATUS_DOWNLOADING.equals(item.status)
                || STATUS_QUEUED.equals(item.status)
                || STATUS_MERGING.equals(item.status);
        String text;
        if (STATUS_COMPLETE.equals(item.status)) {
            text = "Complete - " + formatBytes(item.downloaded);
        } else if (STATUS_FAILED.equals(item.status)) {
            text = "Failed" + (item.error == null ? "" : ": " + item.error);
        } else if (STATUS_PAUSED.equals(item.status)) {
            text = "Paused - " + progressText(item);
        } else {
            text = progressText(item)
                    + (item.speedBps > 0
                            ? " - " + formatSpeed(item.speedBps) : "")
                    + (item.etaSeconds() >= 0
                            ? " - ETA " + formatEta(item.etaSeconds()) : "");
        }

        Notification.Builder builder = new Notification.Builder(appContext, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(item.fileName)
                .setContentText(text)
                .setContentIntent(pending)
                .setOnlyAlertOnce(true)
                .setOngoing(active)
                .setAutoCancel(!active);
        int pct = item.percent();
        if (active) {
            if (pct >= 0) {
                builder.setProgress(100, pct, false);
            } else {
                builder.setProgress(0, 0, true);
            }
        }
        try {
            nm.notify(notificationId(item), builder.build());
        } catch (SecurityException ignored) {
            // POST_NOTIFICATIONS not granted on API 33+: download continues,
            // progress is still visible in the Downloads screen.
        }
    }

    private void cancelNotification(Item item) {
        NotificationManager nm = (NotificationManager)
                appContext.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.cancel(notificationId(item));
        }
    }

    // ---- formatting helpers (shared with DownloadsActivity) --------------

    public static String progressText(Item item) {
        if (item.total > 0) {
            return item.percent() + "% - " + formatBytes(item.downloaded)
                    + " / " + formatBytes(item.total);
        }
        return formatBytes(item.downloaded) + " downloaded";
    }

    public static String formatBytes(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        double kb = bytes / 1024.0;
        if (kb < 1024) {
            return String.format(Locale.US, "%.1f KB", kb);
        }
        double mb = kb / 1024.0;
        if (mb < 1024) {
            return String.format(Locale.US, "%.1f MB", mb);
        }
        return String.format(Locale.US, "%.2f GB", mb / 1024.0);
    }

    public static String formatSpeed(long bps) {
        return formatBytes(bps) + "/s";
    }

    public static String formatEta(long seconds) {
        if (seconds < 60) {
            return seconds + "s";
        }
        if (seconds < 3600) {
            return (seconds / 60) + "m " + (seconds % 60) + "s";
        }
        return (seconds / 3600) + "h " + ((seconds % 3600) / 60) + "m";
    }

    // ---- misc helpers ----------------------------------------------------

    private static long parseLong(String value, long def) {
        if (value == null) {
            return def;
        }
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static long parseContentRangeTotal(String range) {
        // "bytes 0-0/123456"
        if (range == null) {
            return -1;
        }
        int slash = range.lastIndexOf('/');
        if (slash < 0 || slash == range.length() - 1) {
            return -1;
        }
        return parseLong(range.substring(slash + 1), -1);
    }

    private static void drainQuietly(HttpURLConnection conn) {
        // Read only a little: if the server ignored our 1-byte Range probe
        // it may be streaming the whole file, which we must not download.
        try {
            InputStream in = conn.getInputStream();
            byte[] buffer = new byte[1024];
            int total = 0;
            int read;
            while (total < 8192 && (read = in.read(buffer)) != -1) {
                total += read;
            }
            in.close();
        } catch (Exception ignored) {
        }
    }

    public static String sanitizeFileName(String name) {
        if (name == null || name.trim().length() == 0) {
            return "download";
        }
        String cleaned = name.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
        if (cleaned.length() == 0 || ".".equals(cleaned) || "..".equals(cleaned)) {
            return "download";
        }
        if (cleaned.length() > 180) {
            int dot = cleaned.lastIndexOf('.');
            if (dot > 0 && cleaned.length() - dot <= 10) {
                cleaned = cleaned.substring(0, 180 - (cleaned.length() - dot))
                        + cleaned.substring(dot);
            } else {
                cleaned = cleaned.substring(0, 180);
            }
        }
        return cleaned;
    }
}
