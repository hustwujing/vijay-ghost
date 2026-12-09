package com.termux.app.mobile.phonekey;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class ManagedPhoneKeyRepository {

    private static final String PREFERENCES = "mobile_relay_phone_keys";
    private static final String KEY_ITEMS = "items";
    private static final String KEY_SELECTED = "selected";

    public interface Storage {
        String get(String key, String defaultValue);
        void put(String key, String value);
    }

    private final Storage storage;

    public ManagedPhoneKeyRepository(Context context) {
        this(new SharedPreferencesStorage(context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)));
    }

    public ManagedPhoneKeyRepository(Storage storage) { this.storage = storage; }

    public List<ManagedPhoneKey> list() {
        try {
            JSONArray array = new JSONArray(storage.get(KEY_ITEMS, "[]"));
            List<ManagedPhoneKey> result = new ArrayList<>();
            for (int index = 0; index < array.length(); index++) {
                JSONObject item = array.getJSONObject(index);
                result.add(new ManagedPhoneKey(item.getString("id"), item.getString("name"),
                    item.getString("publicKey")));
            }
            return Collections.unmodifiableList(result);
        } catch (Exception invalid) {
            return Collections.emptyList();
        }
    }

    public void save(ManagedPhoneKey key) {
        List<ManagedPhoneKey> updated = new ArrayList<>(list());
        for (int index = 0; index < updated.size(); index++) {
            if (updated.get(index).getId().equals(key.getId())) {
                updated.set(index, key);
                persist(updated);
                return;
            }
        }
        updated.add(key);
        persist(updated);
        if (storage.get(KEY_SELECTED, "").isEmpty()) select(key.getId());
    }

    public void delete(String id) {
        List<ManagedPhoneKey> updated = new ArrayList<>(list());
        boolean removed = updated.removeIf(item -> item.getId().equals(id));
        if (!removed) throw new IllegalArgumentException("Unknown phone key");
        persist(updated);
        if (id.equals(storage.get(KEY_SELECTED, ""))) {
            storage.put(KEY_SELECTED, updated.isEmpty() ? "" : updated.get(0).getId());
        }
    }

    public void select(String id) {
        for (ManagedPhoneKey key : list()) {
            if (key.getId().equals(id)) {
                storage.put(KEY_SELECTED, id);
                return;
            }
        }
        throw new IllegalArgumentException("Unknown phone key");
    }

    public ManagedPhoneKey selected() {
        String id = storage.get(KEY_SELECTED, "");
        List<ManagedPhoneKey> keys = list();
        for (ManagedPhoneKey key : keys) if (key.getId().equals(id)) return key;
        return keys.isEmpty() ? null : keys.get(0);
    }

    private void persist(List<ManagedPhoneKey> keys) {
        JSONArray array = new JSONArray();
        for (ManagedPhoneKey key : keys) {
            JSONObject item = new JSONObject();
            try {
                item.put("id", key.getId());
                item.put("name", key.getName());
                item.put("publicKey", key.getPublicKey());
            } catch (Exception impossible) {
                throw new IllegalStateException("Unable to encode phone key", impossible);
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
