"""在雲端模擬電視上，用遙控器按鍵操作 App 並截圖。只用於模擬器，不連接真實電視。"""
import io
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path

from PIL import Image

PKG = "io.github.oscar71242spec.happytv.lab"
ACTIVITY = f"{PKG}/io.github.oscar71242spec.happytv.MainActivity"
OUT = Path("tv-screens")
CARDS = ["影音", "音樂", "家庭", "寵物", "遊戲", "設定"]


def adb(*args, binary=False):
    r = subprocess.run(["adb", *args], capture_output=True, timeout=120, check=True)
    return r.stdout if binary else r.stdout.decode("utf-8", "replace")


def keys(*names):
    adb("shell", "input", "keyevent", *(f"KEYCODE_{n}" for n in names))
    time.sleep(1.2)


def start():
    adb("shell", "am", "start", "-W", "-n", ACTIVITY)
    time.sleep(4)


def screen():
    for _ in range(5):
        adb("shell", "rm", "-f", "/sdcard/ui.xml")
        adb("shell", "uiautomator dump /sdcard/ui.xml || true")
        xml = adb("shell", "cat /sdcard/ui.xml 2>/dev/null || true")
        if "<hierarchy" in xml:
            root = ET.fromstring(xml[xml.index("<hierarchy"):])
            texts = [n.get("text") for n in root.iter("node") if n.get("text")]
            focused = [
                m.get("text") for n in root.iter("node") if n.get("focused") == "true"
                for m in n.iter("node") if m.get("text")
            ]
            return texts, focused
        time.sleep(1)
    raise RuntimeError("讀不到畫面內容")


def shot(name):
    (OUT / f"{name}.png").write_bytes(adb("exec-out", "screencap", "-p", binary=True))


def expect(label, ok, detail=""):
    print(("通過" if ok else "不通過") + f"｜{label}" + (f"｜{detail}" if not ok else ""), flush=True)
    if not ok:
        shot("failure")
        sys.exit(1)


def expect_focus(label, name):
    _, focused = screen()
    expect(label, focused == [name], f"焦點在 {focused}")


def expect_visible_focus(label):
    """焦點按鈕周圍必須真的畫出琥珀色框，不能只有系統認為已選取。"""
    screen()
    root = ET.fromstring(adb("shell", "cat /sdcard/ui.xml").strip())
    nodes = [n for n in root.iter("node") if n.get("focused") == "true"]
    expect(f"{label}：只有一個焦點", len(nodes) == 1, str(len(nodes)))
    x0, y0, x1, y1 = map(int, re.findall(r"\d+", nodes[0].get("bounds")))
    image = Image.open(io.BytesIO(adb("exec-out", "screencap", "-p", binary=True))).convert("RGB")
    area = image.crop((max(x0 - 10, 0), max(y0 - 10, 0), x1 + 10, y1 + 10))
    amber = sum(abs(r - 255) + abs(g - 198) + abs(b - 109) < 30 for r, g, b in area.getdata())
    needed = (x1 - x0 + y1 - y0) * 2  # 框寬 4px，至少要看到一半
    expect(f"{label}：看得到琥珀色框", amber >= needed * 2, f"{amber} 點，至少 {needed * 2}")


def foreground():
    m = re.search(r"mResumedActivity.*|topResumedActivity.*", adb("shell", "dumpsys", "activity", "activities"))
    return m[0] if m else ""


OUT.mkdir(exist_ok=True)
adb("install", "app/build/outputs/apk/release/app-release.apk")
adb("logcat", "-c")
start()
texts, _ = screen()
expect("首頁有六張卡片", all(c in texts for c in CARDS), str(texts))
expect_focus("開啟時焦點在影音", "影音")
expect_visible_focus("首頁")
shot("1-home")
keys("DPAD_LEFT")
expect_focus("最左邊再按左不越界", "影音")
keys("DPAD_UP")
expect_focus("按上焦點不消失", "影音")
keys("DPAD_DOWN")
expect_focus("按下焦點不消失", "影音")
for card in CARDS[1:]:
    keys("DPAD_RIGHT")
    expect_focus(f"向右移到{card}", card)
keys("DPAD_RIGHT")
expect_focus("最右邊再按右不越界", "設定")
shot("2-focus-right")

keys("DPAD_CENTER")
texts, _ = screen()
expect("設定頁可開啟", "設定與測試" in texts, str(texts))
expect_visible_focus("設定頁")
keys("DPAD_RIGHT")
texts, focused = screen()
expect("按鍵測試有記錄", any("DPAD_RIGHT" in t for t in texts), str(texts))
expect("可移到離開按鈕", focused == ["離開幸福電視"], str(focused))
shot("3-settings")
keys("BACK")
expect_focus("返回後焦點回到設定", "設定")
expect_visible_focus("從設定返回首頁")

keys("DPAD_LEFT", "DPAD_LEFT")
keys("DPAD_CENTER")
texts, _ = screen()
expect("示範頁清楚標示", "示範頁面" in texts, str(texts))
expect_visible_focus("示範頁")
shot("4-demo")
keys("DPAD_CENTER")
expect_focus("用按鈕返回後焦點回到寵物", "寵物")
expect_visible_focus("從示範頁返回首頁")
shot("5-return-home")

keys(*["DPAD_RIGHT"] * 15, *["DPAD_LEFT"] * 15)
expect_focus("快速連按後焦點正常", "影音")
adb("shell", "input", "keyevent", "--longpress", "KEYCODE_DPAD_RIGHT")
time.sleep(1)
_, focused = screen()
expect("長按後焦點仍在卡片上", len(focused) == 1 and focused[0] in CARDS, str(focused))

keys("HOME")
expect("主畫面鍵回到系統桌面", PKG not in foreground(), foreground())
start()
_, focused = screen()
expect("回到 App 後焦點仍在", len(focused) == 1, str(focused))
expect_visible_focus("從系統桌面回到 App")
adb("shell", "am", "force-stop", PKG)
start()
expect_focus("完全關閉後可重新開啟", "影音")

keys(*["DPAD_RIGHT"] * 5)
keys("DPAD_CENTER")
keys("DPAD_RIGHT")
keys("DPAD_CENTER")
expect("離開按鈕有效", PKG not in foreground(), foreground())
crash = adb("logcat", "-d", "-b", "crash")
expect("沒有當機紀錄", PKG not in crash, crash[-1500:])
adb("uninstall", PKG)
expect("可完整移除", PKG not in adb("shell", "pm", "list", "packages"))
