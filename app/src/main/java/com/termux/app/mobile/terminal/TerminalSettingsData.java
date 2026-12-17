package com.termux.app.mobile.terminal;

/** Validated, portable terminal settings. Commands contain no terminal control characters. */
public final class TerminalSettingsData {
    public static final String DEFAULT_KEYS = "ESC,CTRL,ALT,LEFT,DOWN,UP,RIGHT,KEYBOARD,TAB";
    public final int fontSize;
    public final String shortcutKeys, commands, commandNames;
    public final boolean remoteTmux;
    public TerminalSettingsData(int fontSize, String shortcutKeys, String commands, boolean remoteTmux) {
        this(fontSize, shortcutKeys, commands, remoteTmux, "");
    }
    public TerminalSettingsData(int fontSize, String shortcutKeys, String commands, boolean remoteTmux, String names) {
        if (fontSize < 8 || fontSize > 32) throw new IllegalArgumentException("字号范围为 8–32");
        if (shortcutKeys == null || shortcutKeys.length() > 160 || !shortcutKeys.matches("(?:ESC|TAB|CTRL|ALT|LEFT|DOWN|UP|RIGHT|HOME|END|PGUP|PGDN|KEYBOARD|DRAWER)(?:,(?:ESC|TAB|CTRL|ALT|LEFT|DOWN|UP|RIGHT|HOME|END|PGUP|PGDN|KEYBOARD|DRAWER))*"))
            throw new IllegalArgumentException("快捷键请使用支持的名称，以英文逗号分隔");
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (String key : shortcutKeys.split(",")) if (!seen.add(key)) throw new IllegalArgumentException("快捷键不能重复");
        if (commands == null || commands.length() > 10020) throw new IllegalArgumentException("常用命令过长");
        String[] lines = commands.isEmpty() ? new String[0] : commands.split("\n", -1);
        if (lines.length > 20) throw new IllegalArgumentException("最多保存 20 条命令");
        for (String line : lines) {
            if (line.length() > 500) throw new IllegalArgumentException("每条命令最多 500 字符");
            for (int i=0;i<line.length();i++) if (Character.isISOControl(line.charAt(i)) || line.charAt(i)=='\u2028' || line.charAt(i)=='\u2029')
                throw new IllegalArgumentException("命令不能包含控制字符");
        }
        if (!names.isEmpty()) {
            String[] labels = names.split("\n", -1);
            if (labels.length != lines.length) throw new IllegalArgumentException("显示名称与命令数量不符");
            for (String label : labels) {
                if (label.length() > 500 || label.matches(".*[\\p{Cc}\\p{Zl}\\p{Zp}].*"))
                    throw new IllegalArgumentException("显示名称限单行，最多 500 字符");
            }
        }
        this.commandNames = names;
        this.fontSize=fontSize; this.shortcutKeys=shortcutKeys; this.commands=commands; this.remoteTmux=remoteTmux;
    }
    public String[] keys() { return shortcutKeys.split(","); }
    public String[] commandList() { return commands.isEmpty() ? new String[0] : commands.split("\n", -1); }
    public String[] names() {
        if (!commandNames.isEmpty()) return commandNames.split("\n", -1);
        String[] names = new String[commandList().length];
        java.util.Arrays.fill(names, "");
        return names;
    }
}
