"""使用測試建置（可用 run-as 讀取私有資料）檢查：隱私、當機復原、完整逾時、斷網、輪播計時、完整相簿、對外流量。

測試建置與公開版使用相同程式，只有套件名稱與可偵錯設定不同，不會公開。
"""
import re
import subprocess
import time
from pathlib import Path

import scenes
import photo_flow
from photo_flow import BLUE, PURPLE, REMOTE, Tools


def run(t):
    landscape = photo_flow.LANDSCAPE
    adb, keys, expect, focus, shot = t.adb, t.keys, t.expect, t.expect_focus, t.shot
    scenes.make(Path("test-photos"))
    k = Tools(t)

    def private(command):
        return adb("shell", f"run-as {t.PKG} sh -c '{command}'")

    def stored():
        return private("ls files/photos").split()

    def raw(name):
        return adb("exec-out", f"run-as {t.PKG} cat files/photos/{name}", binary=True)

    def incoming():
        return private("find cache/incoming -type f 2>/dev/null || true").split()

    def wait(label, test, seconds=10):
        end = time.time() + seconds
        while not test() and time.time() < end:
            time.sleep(.5)
        expect(label, test())

    def texts():
        return t.texts(t.screen())

    # 一、原創測試圖：三種位置與真正的首頁預覽
    source = (k.folder / "scene43.jpg").read_bytes()
    expect("對照：原始檔確實含附加資訊", b"SECRET" in source and b"Exif" in source)
    k.open_album()
    k.import_files("scene43.jpg", "scene169.jpg", "portrait.jpg", "bright43.jpg")
    files = stored()
    expect("存檔是四張隨機名稱的 jpg", len(files) == 4 and all(re.fullmatch(r"[0-9a-f]{32}\.jpg", x) for x in files), str(files))
    data = [raw(x) for x in files]
    expect("存檔不含拍攝地點等附加資訊", all(x[:2] == b"\xff\xd8" and b"SECRET" not in x and b"Exif" not in x for x in data))
    expect("傳完後沒有留下原始暫存檔", not incoming(), str(incoming()))
    print("存檔大小：" + "、".join(f"{len(x) // 1024} KB" for x in data), flush=True)

    def preview(number, name, places):
        keys("DPAD_DOWN")
        for _ in range(number - 1):
            keys("DPAD_RIGHT")
        keys("DPAD_CENTER")
        for index, place in enumerate(places):
            if index:
                keys("DPAD_CENTER")
            focus(f"{name}{place}", f"位置：{place}", 5)
            keys("DPAD_RIGHT", "DPAD_RIGHT")
            keys("DPAD_CENTER")
            focus(f"{name}{place}的首頁預覽", "寵物", 6)
            expect("預覽和首頁有相同的品牌", "幸福電視" in texts() and "HAPPY TV" in texts())
            shot(f"3{number}-{'abc'[index]}-preview")
            keys("BACK" if index % 2 else "DPAD_CENTER")
            focus("結束預覽", "首頁預覽", 5)
            keys("DPAD_LEFT", "DPAD_LEFT")
        keys("BACK")
        focus("返回照片頁停在同一張", f"照片 {number}" + ("・預設" if number == 1 else ""))
        keys("DPAD_UP")
        keys(*["DPAD_LEFT"] * 4)
        focus("回到第一個按鈕", "匯入照片")

    preview(1, "4:3 ", ["置中", "偏左", "偏右"])
    preview(2, "16:9 ", ["置中"])
    preview(3, "直式 ", ["偏右", "置中", "偏左"])  # 直式照片預設偏右
    preview(4, "最亮背景 ", ["置中", "偏左", "偏右"])

    # 二、補滿 20 張：導航、上限、刪除確認
    k.import_files(*["blue.jpg"] * 16)
    host, token = k.open_import()
    code, reply, _ = k.send(host, token, file="green.jpg")
    expect("第 21 張會說明相簿已滿", code == 409 and "已滿" in reply, reply[-100:])
    keys("BACK")
    expect("拒絕後仍是 20 張", len(stored()) == 20)
    keys("DPAD_DOWN")
    for number in range(2, 21):
        keys("DPAD_RIGHT")
        if number in (2, 7, 13, 20):
            focus(f"完整相簿第 {number} 張", f"照片 {number}")
    shot("35-album-full")
    keys("DPAD_CENTER")
    keys("DPAD_RIGHT", "DPAD_RIGHT", "DPAD_RIGHT")
    focus("第 20 張的刪除", "刪除", 5)
    keys("DPAD_CENTER")
    focus("第 20 張刪除確認", "再按一次刪除", 5)
    shot("36-delete-confirm")
    keys("DPAD_CENTER")
    wait("檔案真的刪除", lambda: len(stored()) == 19)
    focus("刪除後", "匯入照片")
    keys("DPAD_RIGHT", "DPAD_RIGHT", "DPAD_RIGHT")
    keys("DPAD_CENTER")
    focus("全部刪除確認", "再按一次全部刪除")
    keys("DPAD_CENTER")
    wait("全部檔案真的刪除", lambda: not stored())

    # 三、傳到一半：離開、強制關閉、立即重開
    def half_upload(host, token):
        """送出一半後保持連線。"""
        k.push_head(k.head(host, token, 900_000))
        ip, port = host.split(":")
        p = subprocess.Popen(["adb", "shell", f"cd {REMOTE}; (cat head fake.jpg; sleep 40) | nc -w 5 {ip} {port}"],
                             stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        wait("對照：傳輸中確實有暫存檔", lambda: len(incoming()) == 1)
        return p

    focus("準備匯入", "匯入照片")
    host, token = k.open_import()
    p = half_upload(host, token)
    keys("BACK")
    wait("傳到一半離開後，暫存檔清除", lambda: not incoming())
    expect("傳到一半離開後，沒有新照片", not stored())
    p.kill()
    host, token = k.open_import()
    p = half_upload(host, token)
    adb("shell", "am", "force-stop", t.PKG)
    expect("對照：強制關閉會留下暫存檔", len(incoming()) == 1, str(incoming()))
    p.kill()
    t.start()
    wait("重新開啟後，上次的暫存檔已清除", lambda: not incoming())
    k.open_album()
    k.import_files("blue.jpg", "green.jpg", "purple.png")

    # 四、完整 5 分鐘逾時
    host, token = k.open_import()
    began = time.time()
    while k.sockets() and time.time() - began < 330:
        time.sleep(2)
    lasted = time.time() - began
    expect("滿 5 分鐘自動停止", 285 < lasted < 312, f"{lasted:.0f} 秒")
    print(f"逾時實測：約 {lasted:.0f} 秒", flush=True)
    expect("畫面說明時間到", "時間到，已停止接收" in texts())
    k.expect_closed("逾時後", host, token)
    keys("DPAD_CENTER")

    # 五、網路改變
    host, token = k.open_import()
    name = re.search(r"\d+: (\w+)\s+inet " + re.escape(host.split(":")[0]) + "/", adb("shell", "ip -o -4 addr"))
    print(f"接收使用的介面：{name and name[1]}", flush=True)
    if name and name[1].startswith("wlan"):
        adb("shell", "svc", "wifi", "disable")
        wait("Wi-Fi 中斷後自動停止", lambda: "網路已改變，已停止接收" in texts(), 20)
        expect("Wi-Fi 中斷後沒有接收埠", not k.sockets())
        keys("DPAD_RIGHT")
        keys("DPAD_CENTER")
        print("沒有 Wi-Fi 時再匯入：" + ("找不到家中網路" if "找不到家中網路" in texts() else "改用其他有線介面"), flush=True)
        adb("shell", "svc", "wifi", "enable")
        time.sleep(10)
    else:
        print("未測｜網路中斷（模擬器不是使用 Wi-Fi 介面）", flush=True)
    k.restart()

    # 六、輪播計時：首頁才切換，離開、桌面、待機都停止
    def slides():
        return adb("logcat", "-d", "-s", "HappyTvSlide:D").count("next")

    k.open_album()
    keys("DPAD_RIGHT")
    keys("DPAD_CENTER")
    focus("開啟輪播", "輪播：30 秒")
    keys("BACK")
    keys("BACK")
    memory = []
    for round_ in range(4):
        start = slides()
        time.sleep(95)
        expect(f"首頁第 {round_ + 1} 輪有切換三次", slides() - start == 3, str(slides() - start))
        memory.append(int(re.search(r"TOTAL(?: PSS)?:?\s+(\d+)", adb("shell", "dumpsys", "meminfo", t.PKG))[1]) // 1024)
    print(f"測試建置四輪記憶體：{memory} MB", flush=True)
    expect("多輪後記憶體沒有持續增加", memory[-1] < memory[0] + 30, str(memory))

    def expect_stopped(label):
        time.sleep(2)
        start = slides()
        time.sleep(65)
        expect(f"{label}期間 65 秒沒有解碼或切換", slides() == start, str(slides() - start))

    keys("DPAD_CENTER")
    expect_stopped("設定頁")
    keys("BACK")
    keys("HOME")
    expect_stopped("系統桌面")
    t.start()
    keys("SLEEP")
    expect_stopped("待機")
    keys("WAKEUP")
    k.restart()
    start = slides()
    time.sleep(35)
    expect("對照：回到首頁後恢復輪播", slides() > start)

    # 七、損壞
    main = re.search(r"(?m)^main (\w+)", private("cat files/album.txt"))[1]
    order = re.findall(r"(?m)^photo (\w+)", private("cat files/album.txt"))
    private(f"echo broken > files/photos/{order[1]}.jpg")
    k.restart()
    k.wait_color("先顯示預設照片", BLUE)
    k.wait_color("輪播跳過壞掉的第二張", PURPLE, 45)
    private(f"echo broken > files/photos/{main}.jpg")
    k.restart()
    k.wait_color("預設照片損壞時改用下一張", PURPLE)
    private(f"echo garbage > files/album.txt")
    k.restart()
    expect("索引損壞時照片檔都還在", len(stored()) == 3)
    k.open_album()
    expect("索引損壞後相簿仍有三張", any(x.startswith("共 3 張") for x in texts()))
    for x in stored():
        private(f"echo broken > files/photos/{x}")
    k.restart()
    k.wait_color("全部損壞時回到替代背景", landscape)

    # 八、對外流量：系統統計的每個 App 網路用量
    adb("shell", "ping -c 3 -W 2 10.0.2.2 || true")
    adb("shell", "dumpsys netstats --poll > /dev/null 2>&1 || true")
    usage, uid = {}, None
    for line in adb("shell", "dumpsys", "netstats", "detail").splitlines():
        m = re.search(r"\buid=(-?\d+) .*\btag=0x0\b", line)
        if m:
            uid = m[1]
        elif re.match(r"\s*(ident|\S.*:$)", line) and "NetworkStatsHistory" not in line:
            uid = None
        n = re.search(r"\brb=(\d+) .*\btb=(\d+)", line)
        if n and uid:
            usage[uid] = usage.get(uid, 0) + int(n[1]) + int(n[2])
    print(f"系統流量統計：{len(usage)} 個使用者編號有紀錄；本 App "
          + (f"{usage[k.uid]} 位元組" if k.uid in usage else "沒有任何紀錄（不等於完整證明）"), flush=True)
    expect("對照：統計抓得到其他程式的流量", any(v > 0 for v in usage.values()))
    expect("系統統計中沒有本 App 的流量", usage.get(k.uid, 0) == 0, str(usage.get(k.uid)))
    log = adb("logcat", "-d")
    expect("測試建置的紀錄也沒有代碼", not any(x in log for x in k.tokens))
    adb("shell", "rm", "-rf", REMOTE)
