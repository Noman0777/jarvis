package com.aria.browser;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Bookmarks, history and settings, persisted as JSON in SharedPreferences.
 * No database, no external library.
 */
public final class Store {

    public static final class Entry {
        public final String title;
        public final String url;
        public final long time;

        public Entry(String title, String url, long time) {
            this.title = title == null ? "" : title;
            this.url = url == null ? "" : url;
            this.time = time;
        }
    }

    private static final String PREFS = "aria_store";
    private static final String KEY_BOOKMARKS = "bookmarks";
    private static final String KEY_HISTORY = "history";
    private static final int MAX_HISTORY = 500;

    private final SharedPreferences prefs;

    public Store(Context context) {
        prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // ---- settings -------------------------------------------------------

    public boolean getBool(String key, boolean def) {
        return prefs.getBoolean(key, def);
    }

    public void setBool(String key, boolean value) {
        prefs.edit().putBoolean(key, value).apply();
    }

    // ---- bookmarks ------------------------------------------------------

    public List<Entry> bookmarks() {
        return readList(KEY_BOOKMARKS);
    }

    public boolean isBookmarked(String url) {
        List<Entry> list = bookmarks();
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).url.equals(url)) {
                return true;
            }
        }
        return false;
    }

    /** Adds a bookmark; returns false if it already existed. */
    public boolean addBookmark(String title, String url) {
        if (url == null || url.length() == 0 || isBookmarked(url)) {
            return false;
        }
        List<Entry> list = bookmarks();
        list.add(0, new Entry(title, url, System.currentTimeMillis()));
        writeList(KEY_BOOKMARKS, list);
        return true;
    }

    public void removeBookmark(String url) {
        List<Entry> list = bookmarks();
        for (int i = list.size() - 1; i >= 0; i--) {
            if (list.get(i).url.equals(url)) {
                list.remove(i);
            }
        }
        writeList(KEY_BOOKMARKS, list);
    }

    // ---- history --------------------------------------------------------

    public List<Entry> history() {
        return readList(KEY_HISTORY);
    }

    public void addHistory(String title, String url) {
        if (url == null || url.length() == 0
                || url.startsWith("about:") || url.startsWith("data:")) {
            return;
        }
        List<Entry> list = history();
        for (int i = list.size() - 1; i >= 0; i--) {
            if (list.get(i).url.equals(url)) {
                list.remove(i);
            }
        }
        list.add(0, new Entry(title, url, System.currentTimeMillis()));
        while (list.size() > MAX_HISTORY) {
            list.remove(list.size() - 1);
        }
        writeList(KEY_HISTORY, list);
    }

    public void removeHistory(String url) {
        List<Entry> list = history();
        for (int i = list.size() - 1; i >= 0; i--) {
            if (list.get(i).url.equals(url)) {
                list.remove(i);
            }
        }
        writeList(KEY_HISTORY, list);
    }

    public void clearHistory() {
        prefs.edit().remove(KEY_HISTORY).apply();
    }

    // ---- JSON plumbing --------------------------------------------------

    private List<Entry> readList(String key) {
        List<Entry> out = new ArrayList<Entry>();
        String raw = prefs.getString(key, null);
        if (raw == null) {
            return out;
        }
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) {
                    continue;
                }
                out.add(new Entry(o.optString("t"), o.optString("u"), o.optLong("ts")));
            }
        } catch (JSONException e) {
            // Corrupt value: start fresh rather than crash.
        }
        return out;
    }

    private void writeList(String key, List<Entry> list) {
        JSONArray arr = new JSONArray();
        for (int i = 0; i < list.size(); i++) {
            Entry e = list.get(i);
            JSONObject o = new JSONObject();
            try {
                o.put("t", e.title);
                o.put("u", e.url);
                o.put("ts", e.time);
            } catch (JSONException ignored) {
            }
            arr.put(o);
        }
        prefs.edit().putString(key, arr.toString()).apply();
    }
}
