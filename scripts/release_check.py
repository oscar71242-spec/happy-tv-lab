"""公開後核對：只讀取，不需要金鑰，也不能修改任何東西。

用法：
  release_check.py fetch 公開網址 資料夾                      下載 tv.apk 與 report.txt
  release_check.py run 資料夾                                 印出報告記錄的執行編號
  release_check.py check 公開資料夾 測試資料夾 執行.json 附件.json commit 指紋檔
"""
import hashlib
import json
import os
import re
import subprocess
import sys
import time
import urllib.error
import urllib.request
import zipfile
from pathlib import Path

import verify_apk

PACKAGE = "io.github.oscar71242spec.happytv.lab"
BRANCH, WORKFLOW = "claude/stage-a2", ".github/workflows/build.yml"
FILES = ("tv.apk", "report.txt")


class Refused(Exception):
    pass


def need(ok, message):
    if not ok:
        raise Refused(message)


def tool(name):
    versions = sorted(Path(os.environ["ANDROID_HOME"], "build-tools").iterdir(),
                      key=lambda p: [int(x) for x in re.findall(r"\d+", p.name)])
    return str(versions[-1] / name)


def sha(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


def report(path):
    """報告裡的「名稱: 值」；同一個名稱出現兩次就拒絕。"""
    found = {}
    for line in Path(path).read_text(encoding="utf-8").splitlines():
        m = re.fullmatch(r"([a-z0-9-]+): (.+)", line)
        if m and m[1] in {"commit", "run", "attempt", "package", "version", "size", "apk-sha256", "tested-apk-sha256", "cert-sha256"}:
            need(m[1] not in found, f"報告的 {m[1]} 重複")
            found[m[1]] = m[2]
    return found


def contents(apk):
    """每個檔案的名稱、壓縮方式與完整內容；順序也要相同。"""
    with zipfile.ZipFile(apk) as z:
        names = z.namelist()
        need(names and len(names) == len(set(names)), "APK 是空的或有重複檔名")
        need(not [n for n in names if re.match(r"META-INF/.*\.(SF|RSA|DSA|EC)$", n)], "不預期的舊式簽章檔")
        return [(i.filename, i.compress_type, z.read(i)) for i in z.infolist()]


def fingerprint(apk, schemes=("v2",)):
    """用較低的系統版本驗證，apksigner 才會同時檢查 v2 與 v3。"""
    done = subprocess.run([tool("apksigner"), "verify", "--verbose", "--print-certs", "--min-sdk-version", "24", str(apk)],
                          capture_output=True, text=True)
    need(done.returncode == 0, "簽章驗證沒有通過")
    need("Number of signers: 1" in done.stdout.splitlines(), "簽章者不是剛好一位")
    for v in schemes:
        need(re.search(rf"^Verified using {v} scheme .*: true$", done.stdout, re.M), f"沒有有效的 {v} 簽章")
    found = set(re.findall(r"certificate SHA-256 digest: ([0-9a-f]{64})", done.stdout))
    need(len(found) == 1, "簽章憑證的數量不對")
    return found.pop()


def fetch(base, folder, tries=6, wait=10):
    folder = Path(folder)
    folder.mkdir(parents=True)
    for name in FILES:
        for attempt in range(tries):
            try:
                with urllib.request.urlopen(f"{base}/{name}", timeout=60) as r:
                    (folder / name).write_bytes(r.read())
                break
            except (urllib.error.URLError, OSError) as e:
                if attempt == tries - 1:
                    raise Refused(f"下載不到 {name}：{e}")
                time.sleep(wait)


def check(public, tested, run, assets, commit, pin):
    public, tested = Path(public), Path(tested)
    r, t = report(public / "report.txt"), report(tested / "report.txt")
    need(sorted(a["name"] for a in assets) == sorted(FILES), f"附件必須剛好是 {FILES}")
    need(r.get("commit") == commit == t.get("commit"), "commit 不符")
    need(run.get("head_sha") == commit, "建置紀錄不是這個 commit")
    need(run.get("path") == WORKFLOW and run.get("head_branch") == BRANCH and run.get("event") == "push", "建置來源不符")
    need(run.get("status") == "completed" and run.get("conclusion") == "success", "建置或測試沒有全部通過")
    need(r.get("run") == str(run.get("id")) == t.get("run"), "執行編號不符")
    need(r.get("attempt") == str(run.get("run_attempt")) == t.get("attempt"), "執行次數不符")
    need(r.get("package") == PACKAGE == t.get("package") and r.get("version") and r["version"] == t.get("version"), "套件或版本不符")
    apk = public / "tv.apk"
    need(sha(tested / "tv.apk") == t.get("apk-sha256") == r.get("tested-apk-sha256"), "測試版的 SHA-256 不符")
    need(sha(apk) == r.get("apk-sha256"), "公開 APK 的 SHA-256 不符")
    need(str(apk.stat().st_size) == r.get("size"), "公開 APK 的大小不符")
    need(contents(tested / "tv.apk") == contents(apk), "公開 APK 的內容和測試版不同")
    expected = Path(pin).read_text().strip() if Path(pin).exists() else ""
    need(re.fullmatch(r"[0-9a-f]{64}", expected), "專案還沒有登記固定簽章指紋")
    need(fingerprint(apk, ("v2", "v3")) == expected == r.get("cert-sha256"), "簽章指紋不符")
    need(fingerprint(tested / "tv.apk") != expected, "測試版不應該使用固定金鑰")
    dump = subprocess.run([tool("aapt2"), "dump", "xmltree", "--file", "AndroidManifest.xml", str(apk)],
                          check=True, capture_output=True, text=True).stdout
    need(not verify_apk.check(dump, PACKAGE), "權限或元件檢查沒有通過")
    return r


def main(command, *args):
    if command == "fetch":
        fetch(*args)
    elif command == "run":
        number = report(Path(args[0]) / "report.txt").get("run", "")
        need(re.fullmatch(r"[0-9]+", number), "報告沒有執行編號")
        print(number)
    elif command == "check":
        public, tested, run, assets, commit, pin = args
        r = check(public, tested, json.loads(Path(run).read_text()), json.loads(Path(assets).read_text()), commit, pin)
        print("通過：公開下載的檔案與測試版內容相同，來源、權限與固定簽章指紋都正確")
        print(f"- 公開 APK SHA-256：{r['apk-sha256']}\n- 簽章指紋：{r['cert-sha256']}\n- commit：{commit}")
        print("請和桌電簽章時顯示的兩行核對；完全相同才可以安裝。")


if __name__ == "__main__":
    try:
        main(*sys.argv[1:])
    except Refused as e:
        sys.exit(f"不通過：{e}。請勿安裝。")
