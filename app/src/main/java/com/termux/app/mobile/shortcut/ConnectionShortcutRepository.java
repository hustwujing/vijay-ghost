package com.termux.app.mobile.shortcut;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class ConnectionShortcutRepository {

    private static final String PREFERENCES = "mobile_relay_shortcuts";
    private static final String KEY_ITEMS = "items";
    private static final String KEY_SELECTED = "selected";

    public interface Storage {
        String get(String key, String defaultValue);
        void put(String key, String value);
    }

    private final Storage storage;

    public ConnectionShortcutRepository(Context context) {
        this(new SharedPreferencesStorage(context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)));
    }

    public ConnectionShortcutRepository(Storage storage) { this.storage = storage; }

    public List<ConnectionShortcut> list() {
        try {
            JSONArray array = new JSONArray(storage.get(KEY_ITEMS, "[]"));
            List<ConnectionShortcut> result = new ArrayList<>();
            for (int index = 0; index < array.length(); index++) {
                JSONObject item = array.getJSONObject(index);
                ConnectionShortcut.Type type = ConnectionShortcut.Type.valueOf(
                    item.optString("type", ConnectionShortcut.Type.SSH.name()));
                result.add(new ConnectionShortcut(item.getString("id"), item.getString("name"), type,
                    item.getString("host"), item.optString("user", "")));
            }
            return Collections.unmodifiableList(result);
        } catch (Exception invalid) {
            return Collections.emptyList();
        }
    }

    public void save(ConnectionShortcut shortcut) {
        List<ConnectionShortcut> updated = new ArrayList<>(list());
        for (int index = 0; index < updated.size(); index++) {
            if (updated.get(index).getId().equals(shortcut.getId())) {
                updated.set(index, shortcut);
                persist(updated);
                return;
            }
        }
        updated.add(shortcut);
        persist(updated);
        if (storage.get(KEY_SELECTED, "").isEmpty()) select(shortcut.getId());
    }

    public void select(String id) {
        for (ConnectionShortcut shortcut : list()) {
            if (shortcut.getId().equals(id)) {
                storage.put(KEY_SELECTED, id);
                return;
            }
        }
        throw new IllegalArgumentException("Unknown shortcut");
    }

    public ConnectionShortcut selected() {
        String selected = storage.get(KEY_SELECTED, "");
        List<ConnectionShortcut> shortcuts = list();
        for (ConnectionShortcut shortcut : shortcuts) {
            if (shortcut.getId().equals(selected)) return shortcut;
        }
        return shortcuts.isEmpty() ? null : shortcuts.get(0);
    }

    private void persist(List<ConnectionShortcut> shortcuts) {
        JSONArray array = new JSONArray();
        for (ConnectionShortcut shortcut : shortcuts) {
            JSONObject item = new JSONObject();
            try {
                item.put("id", shortcut.getId());
                item.put("name", shortcut.getName());
                item.put("type", shortcut.getType().name());
                item.put("host", shortcut.getHost());
                item.put("user", shortcut.getUser());
            } catch (Exception impossible) {
                throw new IllegalStateException("Unable to encode shortcut", impossible);
            }
            array.put(item);
        }
        storage.put(KEY_ITEMS, array.toString());
    }

    private static final class SharedPreferencesStorage implements Storage {
        private final SharedPreferences preferences;
        private SharedPreferencesStorage(SharedPreferences preferences) { this.preferences = preferences; }
        @Override public String get(String key, String defaultValue) {
            return preferences.getString(key, defaultValue);
        }
        @Override public void put(String key, String value) {
            preferences.edit().putString(key, value).apply();
        }
    }
}
