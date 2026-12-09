"""floorgit 用: CardForge の Gradle ユニットテストを走らせ、結果を1本の JUnit XML にまとめる。

使い方（.floorgit.toml の [checks] test から）:
  test:      {python} tools/floorgit/card_junit.py {junit}
  typecheck: {python} tools/floorgit/card_junit.py --compile

- 古い結果フォルダを消してから走らせる（前の試行の XML が混ざらないように）。
- 環境変数 FLOORGIT_ONLY_TESTS_FILE（1行に1つ "classname::name"）があれば、そのクラスだけに絞る。
- ANDROID_HOME が無く local.properties も無ければ、/opt/android-sdk（setup.sh の入れ先）を使う。
  floorgit の worktree には local.properties（git 管理外）が無いため。
- 終了コードは Gradle のものを返す。
"""
import os
import shutil
import subprocess
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

RESULT_DIR = "app/build/test-results/testDebugUnitTest"
TASK = ":app:testDebugUnitTest"


def gradlew_cmd(cwd: Path) -> list:
    return ["cmd", "/c", str(cwd / "gradlew.bat")] if sys.platform == "win32" else [str(cwd / "gradlew")]


def fix_env(cwd: Path) -> None:
    if os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or (cwd / "local.properties").is_file():
        return
    for cand in ("/opt/android-sdk", str(Path.home() / "Android" / "Sdk")):
        if Path(cand, "platforms").is_dir():
            os.environ["ANDROID_HOME"] = cand
            return


def main() -> int:
    cwd = Path.cwd()
    fix_env(cwd)
    if sys.argv[1:2] == ["--compile"]:
        return subprocess.run([*gradlew_cmd(cwd), ":app:compileDebugUnitTestKotlin", "--no-daemon", "-q"], cwd=cwd).returncode
    if len(sys.argv) < 2:
        print("usage: card_junit.py OUT.xml [extra gradle args...]", file=sys.stderr)
        return 2
    out = Path(sys.argv[1])
    shutil.rmtree(cwd / RESULT_DIR, ignore_errors=True)
    args = [TASK, "--no-daemon", "-q", *sys.argv[2:]]
    only = os.environ.get("FLOORGIT_ONLY_TESTS_FILE")
    if only and Path(only).is_file():
        classes = sorted({ln.split("::", 1)[0].strip() for ln in Path(only).read_text(encoding="utf-8").splitlines() if ln.strip()})
        for c in classes:
            args += ["--tests", c]
    code = subprocess.run([*gradlew_cmd(cwd), *args], cwd=cwd).returncode
    root = ET.Element("testsuites")
    n = 0
    for f in sorted((cwd / RESULT_DIR).glob("TEST-*.xml")):
        try:
            t = ET.parse(f).getroot()
        except ET.ParseError:
            continue
        for s in ([t] if t.tag == "testsuite" else list(t.iter("testsuite"))):
            for junk in s.findall("system-out") + s.findall("system-err"):
                s.remove(junk)
            root.append(s)
            n += len(s.findall("testcase"))
    if n:
        out.parent.mkdir(parents=True, exist_ok=True)
        ET.ElementTree(root).write(out, encoding="utf-8", xml_declaration=True)
    print(f"card_junit: {n} testcases -> {out} (gradle exit {code})")
    return code


if __name__ == "__main__":
    sys.exit(main())
