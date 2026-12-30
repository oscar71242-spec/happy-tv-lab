"""用本機假網站測公開後核對的正反例。用法：test_release_check.py 測試版 固定簽章版 下一版 指紋檔"""
import functools
import http.server
import json
import shutil
import sys
import tempfile
import threading
from pathlib import Path

import release_check as rc

tested, signed, later, pin = map(Path, sys.argv[1:])
lab = Path(tempfile.mkdtemp())
site = lab / "site"
site.mkdir()


class Quiet(http.server.SimpleHTTPRequestHandler):
    def log_message(self, *args):
        pass


server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), functools.partial(Quiet, directory=site))
threading.Thread(target=server.serve_forever, daemon=True).start()
facts = rc.report(tested / "report.txt")
RUN = {"id": int(facts["run"]), "run_attempt": int(facts["attempt"]), "head_sha": facts["commit"], "path": rc.WORKFLOW,
       "head_branch": rc.BRANCH, "event": "push", "status": "completed", "conclusion": "success"}
ASSETS = [{"name": "tv.apk"}, {"name": "report.txt"}]
number = 0


def attempt(edit=None, run=RUN, assets=ASSETS, commit=facts["commit"], pinned=pin, base=tested):
    """把檔案放上假網站、下載，再核對；回傳拒絕原因，通過則為 None。"""
    global number
    number += 1
    for old in site.iterdir():
        old.unlink()
    for name in rc.FILES:
        shutil.copy(signed / name, site / name)
    if edit:
        edit()
    try:
        folder = lab / f"get{number}"
        rc.fetch(f"http://127.0.0.1:{server.server_port}", folder, tries=1)
        rc.check(folder, base, run, assets, commit, pinned)
    except rc.Refused as e:
        return str(e)


def rewrite(old, new):
    p = site / "report.txt"
    text = p.read_text(encoding="utf-8")
    assert old in text, old
    p.write_text(text.replace(old, new), encoding="utf-8")


def replace_apk(source, fix_report):
    shutil.copy(source, site / "tv.apk")
    if fix_report:
        mine = rc.report(site / "report.txt")
        rewrite(f"\napk-sha256: {mine['apk-sha256']}", f"\napk-sha256: {rc.sha(source)}")
        rewrite(f"\nsize: {mine['size']}", f"\nsize: {Path(source).stat().st_size}")


wrong_pin = lab / "wrong.txt"
wrong_pin.write_text("0" * 64)
result = attempt()
assert result is None, result
print("通過｜正例：內容、來源與指紋都正確")
CASES = {
    "少了 APK": (dict(edit=lambda: (site / "tv.apk").unlink()), "下載不到"),
    "少了報告": (dict(edit=lambda: (site / "report.txt").unlink()), "下載不到"),
    "多一個附件": (dict(assets=ASSETS + [{"name": "other.apk"}]), "附件"),
    "換成同一把金鑰的其他版本": (dict(edit=lambda: replace_apk(later / "tv.apk", False)), "SHA-256"),
    "換成其他版本並改報告": (dict(edit=lambda: replace_apk(later / "tv.apk", True)), "內容"),
    "換成沒有固定簽章的測試版": (dict(edit=lambda: replace_apk(tested / "tv.apk", True)), "指紋"),
    "指紋不符": (dict(pinned=wrong_pin), "指紋"),
    "沒有登記指紋": (dict(pinned=lab / "none"), "指紋"),
    "其他 commit": (dict(commit="0" * 40), "commit"),
    "報告重複欄位": (dict(edit=lambda: rewrite("commit: ", "commit: x\ncommit: ")), "重複"),
    "報告改執行編號": (dict(edit=lambda: rewrite(f"run: {facts['run']}", "run: 1")), "執行編號"),
    "執行次數不同": (dict(run={**RUN, "run_attempt": 99}), "執行次數"),
    "測試失敗的建置": (dict(run={**RUN, "conclusion": "failure"}), "沒有全部通過"),
    "其他分支": (dict(run={**RUN, "head_branch": "claude/other"}), "來源"),
    "其他流程": (dict(run={**RUN, "path": ".github/workflows/x.yml"}), "來源"),
    "建置的 commit 不同": (dict(run={**RUN, "head_sha": "0" * 40}), "commit"),
}
for label, (options, reason) in CASES.items():
    result = attempt(**options)
    assert result and reason in result, f"{label}：{result}"
    print(f"通過｜拒絕：{label}（{result}）")
