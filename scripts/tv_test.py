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

# 安裝前先獨立查出系統桌面，並確認按主畫面鍵真的會到那裡。
resolved = re.findall(rf"(?m)^{COMPONENT}\s*$", adb(
    "shell", "cmd", "package", "resolve-activity", "--brief",
    "-a", "android.intent.action.MAIN", "-c", "android.intent.category.HOME"))
expect("查得到系統桌面", len(resolved) == 1, str(resolved))
home = full_name(resolved[0])
print(f"系統桌面：{home}", flush=True)
expect("系統桌面不是本 App", not home.startswith(PKG))
keys("HOME")
now = wait_foreground(home)
expect("安裝前主畫面鍵到系統桌面", now == home, now)

adb("install", apk)
adb("logcat", "-c")
start()
expect("首頁有六張卡片", all(c in texts(screen()) for c in CARDS))
expect_focus("首次開啟", "影音", 6)
shot("01-home-left")
for key in ("DPAD_LEFT", "DPAD_UP", "DPAD_DOWN"):
    keys(key)
    expect_focus(f"最左邊按 {key}", "影音", 6)
for card in CARDS[1:]:
    keys("DPAD_RIGHT")
    expect_focus("向右移動", card, 6)
keys("DPAD_RIGHT")
expect_focus("最右邊再向右", "設定", 6)
shot("02-home-right")

keys("DPAD_CENTER")
expect("設定頁可開啟", "設定與測試" in texts(screen()))
expect_focus("設定頁", "返回首頁", 3)
print([x for x in texts(screen()) if "有（" in x or x == "沒有"], "← 檔案選擇器（模擬器）")
shot("03-settings")
keys("DPAD_RIGHT")
expect("按鍵測試有記錄", any("DPAD_RIGHT" in t for t in texts(screen())))
expect_focus("設定頁向右", "照片與輪播", 3)
keys("DPAD_RIGHT")
expect_focus("設定頁再向右", "離開幸福電視", 3)
shot("04-settings-exit")
keys("BACK")
expect_focus("從設定返回", "設定", 6)

position = 5
for index, card in reversed(list(enumerate(CARDS[:5]))):
    go_to(index, position)
    position = index
    keys("DPAD_CENTER")
    page = texts(screen())
    expect(f"{card}示範頁內容正確", "示範頁面" in page and card in page, str(page))
    expect_focus(f"{card}示範頁", "返回首頁", 1)
    shot(f"{9 - index:02d}-demo-{['video', 'music', 'family', 'pets', 'games'][index]}")
    keys("BACK" if index % 2 else "DPAD_CENTER")
    expect_focus(f"從{card}返回", card, 6)
shot("10-return-home")

keys(*["DPAD_RIGHT"] * 15, *["DPAD_LEFT"] * 15)
expect_focus("快速連按後", "影音", 6)
adb("shell", "input", "keyevent", "--longpress", "KEYCODE_DPAD_RIGHT")
time.sleep(1)
name = next((label_of(n) for n in screen() if n.get("focused") == "true"), "")
expect("長按後焦點仍在卡片上", name in CARDS, name)
expect_focus("長按後", name, 6)

keys("HOME")
now = wait_foreground(home)
expect("主畫面鍵回到系統桌面", now == home, now)
start()
expect_focus("從系統桌面回來", name, 6)
adb("shell", "am", "force-stop", PKG)
now = wait_foreground(home)
expect("強制關閉後回到系統桌面", now == home, now)
start()
expect_focus("完全關閉後重開", "影音", 6)

photo_flow.run(sys.modules[__name__])

go_to(5, 0)
keys("DPAD_CENTER")
keys("DPAD_RIGHT")
keys("DPAD_RIGHT")
keys("DPAD_CENTER")
now = wait_foreground(home)
expect("離開按鈕回到系統桌面", now == home, now)
crash = adb("logcat", "-d", "-b", "crash")
expect("沒有當機紀錄", PKG not in crash, crash[-1500:])
expect("安裝紀錄存在", f"package:{PKG}" in adb("shell", "pm", "list", "packages").split())
adb("uninstall", PKG)
expect("可完整移除", f"package:{PKG}" not in adb("shell", "pm", "list", "packages").split())

# 演練固定簽章的更新：不同金鑰裝不上去；同一把金鑰的下一版可以直接覆蓋，照片還在。
def version_code():
    return re.search(r"versionCode=(\d+)", adb("shell", "dumpsys", "package", PKG))[1]


adb("install", apk)
blocked = subprocess.run(["adb", "install", "-r", sys.argv[3]], capture_output=True, text=True, timeout=120)
expect("不同金鑰不能覆蓋安裝", "INSTALL_FAILED_UPDATE_INCOMPATIBLE" in blocked.stdout + blocked.stderr, blocked.stdout + blocked.stderr)
adb("uninstall", PKG)
adb("install", sys.argv[3])
start()
tools = photo_flow.Tools(sys.modules[__name__])
tools.open_album()
tools.import_files("blue.jpg")
expect("更新前是第 2 版", version_code() == "2", version_code())
adb("install", "-r", sys.argv[4])
expect("更新後是第 3 版", version_code() == "3", version_code())
start()
tools.wait_color("覆蓋更新到下一版後，照片還在", photo_flow.BLUE)
adb("uninstall", PKG)

# 以下改用套件名稱不同、不會公開的測試建置，檢查 App 私有資料與實際計時。
PKG += ".debug"
ACTIVITY = f"{PKG}/io.github.oscar71242spec.happytv.MainActivity"
adb("logcat", "-c")
adb("install", sys.argv[2])
start()
private_flow.run(sys.modules[__name__])
crash = adb("logcat", "-d", "-b", "crash")
expect("測試建置沒有當機紀錄", PKG not in crash, crash[-1500:])
adb("uninstall", PKG)

sheet = Image.new("RGB", (1920, 540 * ((len(shots) + 1) // 2)))
for i, image in enumerate(shots):
    sheet.paste(image, ((i % 2) * 960, i // 2 * 540))
sheet.save(OUT / "all.jpg", quality=80)
