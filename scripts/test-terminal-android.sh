#!/bin/bash
# Run with an authorized device or emulator selected via ANDROID_SERIAL.
# Exercise the production parser with Android's ICU implementation. No app data.
set -euo pipefail
cd "$(dirname "$0")/.."
work=$(mktemp -d)
target="/data/local/tmp/vg-template-$$.dex"
trap 'adb shell rm -f "$target" >/dev/null 2>&1 || true; rm -rf "$work"' EXIT
python3 - "$work" <<'PY'
from pathlib import Path
import sys
source=Path("app/src/main/java/com/termux/app/mobile/terminal/TerminalProductivity.java").read_text()
method=source[source.index("    static Matcher parameters"):source.index("    private void fill")]
Path(sys.argv[1],"TemplateCheck.java").write_text("import java.util.regex.*; public class TemplateCheck {"+method+"""
public static void main(String[] args){
    Matcher m=parameters("{{文件}} {{branch_name}} {{bad key}}");
    if(!m.find()||!m.group(1).equals("文件")||!m.find()||m.find()||parameters("{{x}").find())
        throw new AssertionError();
    System.out.println("Android template parser passed");
}}
""")
PY
cd "$work"
javac --release 8 -encoding UTF-8 TemplateCheck.java
d8 --min-api 24 --output . TemplateCheck.class
adb push classes.dex "$target" >/dev/null
adb shell "chmod 444 $target && CLASSPATH=$target app_process /system/bin TemplateCheck"
