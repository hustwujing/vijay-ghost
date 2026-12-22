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
        default void saveAndSelect(String items, String selected) {
            put(KEY_ITEMS, items);
            put(KEY_SELECTED, selected);
        }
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
                result.add(ConnectionShortcut.fromStorage(item.getString("id"), item.getString("name"), type,
                    item.getString("host"), item.optString("user", ""), item.optBoolean("direct", false)));
            }
            return Collections.unmodifiableList(result);
        } catch (Exception invalid) {
            return Collections.emptyList();
        }
    }

    public void save(ConnectionShortcut shortcut) { save(shortcut, false); }

    public void saveAndSelect(ConnectionShortcut shortcut) { save(shortcut, true); }

    private void save(ConnectionShortcut shortcut, boolean select) {
        List<ConnectionShortcut> updated = new ArrayList<>(list());
        for (int index = 0; index < updated.size(); index++) {
            if (updated.get(index).getId().equals(shortcut.getId())) {
                updated.set(index, shortcut);
                persist(updated, select ? shortcut.getId() : null);
                return;
            }
        }
        updated.add(shortcut);
        persist(updated, select ? shortcut.getId() : null);
        if (!select && storage.get(KEY_SELECTED, "").isEmpty()) select(shortcut.getId());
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

    private void persist(List<ConnectionShortcut> shortcuts, String selected) {
        JSONArray array = new JSONArray();
        for (ConnectionShortcut shortcut : shortcuts) {
            JSONObject item = new JSONObject();
            try {
                item.put("id", shortcut.getId());
                item.put("name", shortcut.getName());
                item.put("type", shortcut.getType().name());
                item.put("host", shortcut.getHost());
                if (shortcut.isDirect()) item.put("direct", true);
                item.put("user", shortcut.getUser());
            } catch (Exception impossible) {
                throw new IllegalStateException("Unable to encode shortcut", impossible);
            }
            array.put(item);
        }
        if (selected == null) storage.put(KEY_ITEMS, array.toString());
        else storage.saveAndSelect(array.toString(), selected);
    }

    private static final class SharedPreferencesStorage implements Storage {
        private final SharedPreferences preferences;
        private SharedPreferencesStorage(SharedPreferences preferences) { this.preferences = preferences; }
        @Override public String get(String key, String defaultValue) {
            return preferences.getString(key, defaultValue);
        }
        @Override public void saveAndSelect(String items, String selected) {
            String previous = preferences.getString(KEY_ITEMS, null);
            String previousSelection = preferences.getString(KEY_SELECTED, null);
            if (preferences.edit().putString(KEY_ITEMS, items).putString(KEY_SELECTED, selected).commit()) return;
            // SharedPreferences publishes the new values to memory even when the disk write fails.
            preferences.edit().putString(KEY_ITEMS, previous).putString(KEY_SELECTED, previousSelection).commit();
            throw new IllegalStateException("Unable to persist machine");
        }
        @Override public void put(String key, String value) {
            preferences.edit().putString(key, value).apply();
        }
    }
}
