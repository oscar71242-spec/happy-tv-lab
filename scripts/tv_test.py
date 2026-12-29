"""在雲端模擬電視上，用遙控器按鍵操作 App 並截圖。只用於模擬器，不連接真實電視。

讀不到狀態時一律視為不通過。用法：tv_test.py 要測試的.apk 測試建置.apk 固定簽章第一版.apk 固定簽章下一版.apk
"""
import io
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path

from PIL import Image

import photo_flow
import private_flow
from focus_frame import has_any_edge, has_frame, side_coverage

PKG = "io.github.oscar71242spec.happytv.lab"
ACTIVITY = f"{PKG}/io.github.oscar71242spec.happytv.MainActivity"
OUT = Path("tv-screens")
CARDS = ["影音", "音樂", "家庭", "寵物", "遊戲", "設定"]
COMPONENT = r"([\w.]+/[\w.$]+)"
shots = []


def adb(*args, binary=False):
    r = subprocess.run(["adb", *args], capture_output=True, timeout=120, check=True)
    return r.stdout if binary else r.stdout.decode("utf-8", "replace")


def keys(*names):
    adb("shell", "input", "keyevent", *(f"KEYCODE_{n}" for n in names))
    time.sleep(1.2)


def capture():
    return Image.open(io.BytesIO(adb("exec-out", "screencap", "-p", binary=True))).convert("RGB")


def shot(name, hide=None):
    image = capture()
    if hide:
        image.paste((90, 90, 90), hide)
    image.save(OUT / f"{name}.jpg", quality=88)
    shots.append(image.resize((960, 540)))


def expect(label, ok, detail=""):
    print(("通過" if ok else "不通過") + f"｜{label}" + (f"｜{detail}" if not ok else ""), flush=True)
    if not ok:
        shot("failure")
        sys.exit(1)


def full_name(component):
    package, name = component.split("/")
    return f"{package}/{package + name if name.startswith('.') else name}"


def foreground():
    """目前最上層的畫面；讀不到就丟出錯誤，不當成已離開。"""
    for _ in range(10):
        text = adb("shell", "dumpsys", "activity", "activities")
        found = {full_name(c) for c in re.findall(
            r"(?:topResumedActivity|mResumedActivity)[=:]\s*ActivityRecord\{\S+ u\d+ " + COMPONENT, text)}
        if len(found) == 1:
            return found.pop()
        time.sleep(1)
    raise RuntimeError("讀不到前景畫面")


def wait_foreground(target):
    current = ""
    for _ in range(10):
        current = foreground()
        if current == target:
            break
        time.sleep(1)
    return current


def start():
    adb("shell", "am", "start", "-W", "-n", ACTIVITY)
    expect("App 在前景", wait_foreground(ACTIVITY) == ACTIVITY)
    time.sleep(3)


def screen():
    for _ in range(5):
        adb("shell", "rm", "-f", "/sdcard/ui.xml")
        adb("shell", "uiautomator dump /sdcard/ui.xml || true")
        xml = adb("shell", "cat /sdcard/ui.xml 2>/dev/null || true")
        if "<hierarchy" in xml:
            nodes = list(ET.fromstring(xml[xml.index("<hierarchy"):]).iter("node"))
            if any(n.get("package") == PKG for n in nodes):
                return nodes
        time.sleep(1)
    raise RuntimeError("讀不到 App 畫面內容")


def texts(nodes):
    return [n.get("text") for n in nodes if n.get("text")]


def label_of(node):
    return "".join(m.get("text") or "" for m in node.iter("node"))


def bounds(node):
    return tuple(map(int, re.findall(r"\d+", node.get("bounds"))))


def expect_focus(label, name, buttons=None):
    """系統焦點正確，四邊真的有亮框，而且其他按鈕都沒有框。"""
    nodes = screen()
    image = capture()
    focused = [n for n in nodes if n.get("focused") == "true"]
    expect(f"{label}：焦點在{name}", [label_of(n) for n in focused] == [name],
           str([label_of(n) for n in focused]))
    expect(f"{label}：四邊亮框", has_frame(image, bounds(focused[0])),
           f"{bounds(focused[0])} {side_coverage(image, bounds(focused[0]))}")
    others = [n for n in nodes if n.get("clickable") == "true" and n is not focused[0]]
    if buttons is not None:
        expect(f"{label}：按鈕數量正確", len(others) + 1 == buttons, str(len(others) + 1))
    wrong = [label_of(n) for n in others if has_any_edge(image, bounds(n))]
    expect(f"{label}：其他按鈕沒有框", not wrong, str(wrong))


def go_to(index, current):
    step = "DPAD_RIGHT" if index > current else "DPAD_LEFT"
    if index != current:
        keys(*[step] * abs(index - current))


apk = sys.argv[1]
OUT.mkdir(exist_ok=True)


import re as _re
PKG += ".debug"
ACTIVITY = f"{PKG}/io.github.oscar71242spec.happytv.MainActivity"
photo_flow.make_files(Path("test-photos"))
adb("install", sys.argv[2])
start()
k = photo_flow.Tools(sys.modules[__name__])
bad = 0
for i in range(16):
    k.restart()
    k.open_album()
    host, token = k.open_import()
    adb("shell", "svc", "wifi", "disable")
    began = time.time()
    for _ in range(14):
        try:
            now = [x for x in texts(screen())][:3]
        except Exception as e:
            now = repr(e)
        try:
            top = foreground()
        except Exception as e:
            top = repr(e)
        ip = " ".join(_re.findall(r"\d+: (\w+)\s+inet (\S+)", adb("shell", "ip -o -4 addr")) and [str(x) for x in _re.findall(r"\d+: (\w+)\s+inet (\S+)", adb("shell", "ip -o -4 addr"))])
        print(f"診斷 {i} {time.time()-began:.0f}s 畫面={now} 前景={top} 位址={ip} 接收={k.sockets()}", flush=True)
        if not k.sockets() and time.time() - began > 4:
            break
    adb("shell", "svc", "wifi", "enable")
    time.sleep(12)
