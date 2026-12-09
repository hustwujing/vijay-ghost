package com.termux.app.mobile.runtime;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class RuntimeManifest {

    public static final class RuntimeFile {
        private final String path;
        private final String sha256;
        private final boolean executable;

        private RuntimeFile(String path, String sha256, boolean executable) {
            this.path = path;
            this.sha256 = sha256;
            this.executable = executable;
        }

        public String getPath() { return path; }
        public String getSha256() { return sha256; }
        public boolean isExecutable() { return executable; }
    }

    private final int version;
    private final List<String> requiredPackages;
    private final List<RuntimeFile> files;

    private RuntimeManifest(int version, List<String> requiredPackages, List<RuntimeFile> files) {
        this.version = version;
        this.requiredPackages = Collections.unmodifiableList(requiredPackages);
        this.files = Collections.unmodifiableList(files);
    }

    public static RuntimeManifest parse(String json) {
        try {
            JSONObject root = new JSONObject(json);
            int version = root.getInt("version");
            if (version != 1) throw new IllegalArgumentException("Unsupported runtime manifest version");
            JSONArray packageArray = root.getJSONArray("requiredPackages");
            List<String> packages = new ArrayList<>();
            for (int index = 0; index < packageArray.length(); index++) {
                String packageName = packageArray.getString(index).trim();
                if (packageName.isEmpty()) throw new IllegalArgumentException("Empty required package");
                packages.add(packageName);
            }
            if (packages.isEmpty()) throw new IllegalArgumentException("Runtime package list is empty");

            JSONArray fileArray = root.getJSONArray("files");
            List<RuntimeFile> files = new ArrayList<>();
            Set<String> paths = new HashSet<>();
            for (int index = 0; index < fileArray.length(); index++) {
                JSONObject file = fileArray.getJSONObject(index);
                String path = file.getString("path");
                String checksum = file.getString("sha256").toLowerCase(java.util.Locale.ROOT);
                if (path.startsWith("/") || path.contains("..") || path.contains("\\") || !paths.add(path)) {
                    throw new IllegalArgumentException("Unsafe or duplicate runtime file path");
                }
                if (!checksum.matches("[0-9a-f]{64}")) {
                    throw new IllegalArgumentException("Invalid runtime file checksum");
                }
                files.add(new RuntimeFile(path, checksum, file.optBoolean("executable", false)));
            }
            if (files.isEmpty()) throw new IllegalArgumentException("Runtime file list is empty");
            return new RuntimeManifest(version, packages, files);
        } catch (IllegalArgumentException error) {
            throw error;
        } catch (Exception error) {
            throw new IllegalArgumentException("Invalid runtime manifest", error);
        }
    }

    public int getVersion() { return version; }
    public List<String> getRequiredPackages() { return requiredPackages; }
    public List<RuntimeFile> getFiles() { return files; }
}
