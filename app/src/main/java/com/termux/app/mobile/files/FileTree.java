package com.termux.app.mobile.files;

import java.util.*;

/** Relative paths identify nodes. Directories always end in '/', except the home root. */
final class FileTree {
    final Set<String> expanded = new LinkedHashSet<>(Collections.singleton(""));
    final Set<String> selected = new LinkedHashSet<>();
    private final Map<String,List<SftpClient.Entry>> children = new HashMap<>();
    private final Map<String,String> errors = new HashMap<>();
    static final String TRANSFER = "Vijay-Transfer/";
    private final Set<String> denied = new HashSet<>();
    String folder = "";
    boolean showHidden;

    static String parent(String path) {
        return path.substring(0, path.lastIndexOf('/', path.length() - (path.endsWith("/") ? 2 : 1)) + 1);
    }

    static String leaf(String path) { return path.substring(parent(path).length()); }

    static final class Row {
        final String path, note;
        final int depth;
        final SftpClient.Entry entry;
        Row(String path, int depth, SftpClient.Entry entry, String note) {
            this.path = path;
            this.depth = depth;
            this.entry = entry;
            this.note = note;
        }
    }

    boolean ready(String path) { return children.containsKey(path); }
    boolean error(String path) { return errors.containsKey(path); }

    void collapse(String path) {
        if (folder.startsWith(path)) folder = parent(path);
        expanded.removeIf(p -> !p.isEmpty() && p.startsWith(path));
        children.keySet().removeIf(p -> !p.isEmpty() && p.startsWith(path));
        denied.removeIf(p -> p.startsWith(path));
        errors.keySet().removeIf(p -> !p.isEmpty() && p.startsWith(path));
    }

    boolean toggle(String path) {
        if (!path.endsWith("/")) {
            if (!selected.add(path)) selected.remove(path);
        } else if (expanded.contains(path)) {
            collapse(path);
        } else {
            expanded.add(path);
            folder = path;
            return true;
        }
        return false;
    }

    static boolean protectedFolder(String path) {
        return path.startsWith("Downloads/") || path.startsWith("Desktop/") || path.startsWith("Documents/");
    }

    boolean hasTransferFolder() {
        List<SftpClient.Entry> root = children.get("");
        if (root == null) return false;
        for (SftpClient.Entry entry : root)
            if (entry.dir() && TRANSFER.equals(entry.name + "/")) return true;
        return false;
    }

    boolean permissionDenied(String path) { return denied.contains(path); }

    void denied(String path) {
        if (!expanded.contains(path)) return;
        failed(path,"缺少访问权限");
        denied.add(path);
    }

    void loading(String path) {
        denied.remove(path);
        errors.remove(path);
        children.remove(path);
    }

    void failed(String path, String message) {
        if (!expanded.contains(path)) return;
        denied.remove(path);
        children.remove(path);
        errors.put(path, message);
    }

    void loaded(String path, List<SftpClient.Entry> entries) {
        if (!expanded.contains(path)) return;
        denied.remove(path);
        errors.remove(path);
        List<SftpClient.Entry> sorted = new ArrayList<>(entries);
        sorted.sort(Comparator.comparing((SftpClient.Entry e) -> !e.dir())
                .thenComparing(e -> e.name, String.CASE_INSENSITIVE_ORDER).thenComparing(e -> e.name));
        children.put(path, sorted);
        Set<String> present = new HashSet<>();
        for (SftpClient.Entry e : sorted) present.add(path + e.name + (e.dir() ? "/" : ""));
        for (String dir : new ArrayList<>(expanded)) {
            if (!dir.isEmpty() && parent(dir).equals(path) && !present.contains(dir)) collapse(dir);
        }
        selected.removeIf(p -> {
            if (!p.startsWith(path)) return false;
            int end = p.indexOf('/',path.length());
            return !present.contains(end < 0 ? p : p.substring(0,end+1));
        });
    }

    List<Row> rows() {
        List<Row> rows = new ArrayList<>();
        append(rows,"",0);
        return rows;
    }

    private void append(List<Row> rows, String path, int depth) {
        List<SftpClient.Entry> list = children.get(path);
        if (list == null) {
            rows.add(new Row(path,depth,null,errors.getOrDefault(path,"正在读取…")));
            return;
        }
        int before = rows.size();
        for (SftpClient.Entry e : list) {
            if (!showHidden && e.name.startsWith(".")) continue;
            String child = path + e.name + (e.dir() ? "/" : "");
            rows.add(new Row(child,depth,e,null));
            if (e.dir() && expanded.contains(child)) append(rows,child,depth+1);
        }
        if (rows.size() == before)
            rows.add(new Row(path,depth,null,list.isEmpty() ? "空文件夹" : "仅含隐藏项目"));
    }
}
