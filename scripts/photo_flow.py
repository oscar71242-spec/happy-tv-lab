"""模擬電視上的照片匯入與輪播流程。照片全部由程式產生，不使用任何私人照片。"""
import re
import subprocess
import time
from pathlib import Path

from PIL import Image

BLUE, GREEN, PURPLE = (40, 90, 170), (60, 140, 70), (120, 60, 140)
REMOTE = "/data/local/tmp/happytv"
SPOT = (1500, 300)  # 右上方，不受左側與下方漸層影響
LANDSCAPE = None


def make_files(folder: Path):
    folder.mkdir(exist_ok=True)
    exif = Image.Exif()
    exif[0x010E] = "SECRET-LOCATION"
    exif.get_ifd(0x8825)[1] = "N"
    Image.new("RGB", (1920, 1080), BLUE).save(folder / "blue.jpg", exif=exif)
    Image.new("RGB", (4032, 3024), GREEN).save(folder / "green.jpg")
    Image.new("RGB", (900, 1600), PURPLE).save(folder / "purple.png")
    Image.new("1", (12000, 12000)).save(folder / "bomb.png")
    (folder / "fake.jpg").write_bytes(b"this is not a picture" * 100)
    (folder / "cut.jpg").write_bytes((folder / "green.jpg").read_bytes()[:9000])
    (folder / "empty").write_bytes(b"")


class Tools:
    """t 是 tv_test 模組，提供遙控器、截圖與判斷工具；套件名稱以 t.PKG 為準。"""

    def __init__(self, t):
        self.t = t
        self.tokens = []
        self.folder = Path("test-photos")
        t.adb("shell", "rm", "-rf", REMOTE)
        t.adb("push", str(self.folder), REMOTE)
        t.expect("模擬電視有 nc", "nc" in t.adb("shell", "command -v nc || true"))
        self.uid = re.search(r"uid:(\d+)", t.adb("shell", "pm", "list", "packages", "-U", t.PKG))[1]

    def color(self):
        return self.t.capture().getpixel(SPOT)

    def near(self, a, b):
        return sum(abs(x - y) for x, y in zip(a, b)) < 40

    def wait_color(self, label, wanted, seconds=8):
        end = time.time() + seconds
        while not self.near(self.color(), wanted) and time.time() < end:
            time.sleep(.5)
        self.t.expect(label, self.near(self.color(), wanted), f"{self.color()} 應為 {wanted}")

    def sockets(self):
        """本 App 目前的 TCP 連線（本機位址, 狀態）；讀不到就失敗。這是當下快照，不是流量監看。"""
        found = []
        for name in ("tcp", "tcp6"):
            rows = self.t.adb("shell", "cat", f"/proc/net/{name}").splitlines()
            assert rows and "local_address" in rows[0], "讀不到連線清單"
            found += [(r.split()[1], r.split()[3]) for r in rows[1:] if r.split()[7] == self.uid]
        return found

    def restart(self):
        self.t.adb("shell", "am", "force-stop", self.t.PKG)
        self.t.start()

    def open_album(self):
        self.t.go_to(5, 0)
        self.t.keys("DPAD_CENTER")
        self.t.keys("DPAD_RIGHT")
        self.t.expect_focus("設定頁向右", "照片與輪播", 3)
        self.t.keys("DPAD_CENTER")
        self.t.expect_focus("照片頁", "匯入照片")

    def open_import(self):
        t = self.t
        t.keys("DPAD_CENTER")
        time.sleep(1)
        t.expect_focus("匯入頁", "停止並返回", 1)
        t.capture().save("qr.png")
        result = subprocess.run(["zbarimg", "-q", "--raw", "qr.png"], capture_output=True, text=True)
        Path("qr.png").unlink()
        m = re.fullmatch(r"http://(10\.0\.2\.\d+:\d+)/#([\w-]{22})", result.stdout.strip())
        t.expect("QR Code 掃得到，內容是區域網址", bool(m))
        self.tokens.append(m[2])
        listening = self.sockets()
        t.expect("只有一個接收埠，綁定區域 IPv4",
                 len(listening) == 1 and listening[0][1] == "0A" and re.fullmatch(
                     r"(0{16}FFFF0{4})?[0-9A-F]{2}02000A:[0-9A-F]{4}", listening[0][0]) is not None, str(listening))
        return m[1], m[2]

    def head(self, host, token, size, path="/photo", origin=None, host_header=None):
        return (f"POST {path} HTTP/1.1\r\nHost: {host_header or host}\r\nOrigin: {origin or 'http://' + host}\r\n"
                f"X-Happy-Token: {token}\r\nContent-Length: {size}\r\n\r\n")

    def push_head(self, text):
        head = Path("request-head")
        head.write_bytes(text.encode())
        self.t.adb("push", str(head), f"{REMOTE}/head")
        head.unlink()

    def request(self, host, raw_head, file):
        """從模擬電視內部直接送出一個 HTTP 請求；回傳（狀態碼, 內容, nc 結束碼）。"""
        self.push_head(raw_head)
        ip, port = host.split(":")
        out = self.t.adb("shell", f"cd {REMOTE}; cat head {file} > request; nc -w 5 {ip} {port} < request > reply 2>&1; "
                                  f"echo \"exit $?\"; cat reply")
        exit_line, _, reply = out.partition("\n")
        m = re.match(r"HTTP/1\.1 (\d{3}) ", reply)
        return int(m[1]) if m else 0, reply, int(exit_line.split()[1])

    def send(self, host, token, path="/photo", file="empty", origin=None, host_header=None, length=None):
        size = (self.folder / file).stat().st_size if length is None else length
        return self.request(host, self.head(host, token, size, path, origin, host_header), file)

    def expect_closed(self, label, host, token):
        time.sleep(1)
        code, reply, status = self.send(host, token)
        self.t.expect(f"{label}：連線埠已關閉", status != 0 and "refused" in reply.lower() and not self.sockets(),
                      f"{code} {status} {reply[:200]} {self.sockets()}")

    def import_files(self, *names):
        """從照片頁開始，匯入後回到照片頁。"""
        host, token = self.open_import()
        for name in names:
            code, reply, _ = self.send(host, token, file=name)
            self.t.expect(f"收到 {name}", code == 200, reply[-200:])
        self.t.expect("完成", self.send(host, token, "/done")[0] == 200)
        self.t.keys("DPAD_CENTER")
        self.t.expect_focus("回到照片頁", "匯入照片")

    def shot_without_qr(self, name):
        """公開的截圖不保留 QR Code，即使代碼早已失效。"""
        self.t.shot(name, hide=(1180, 180, 1860, 900))


def run(t):
    """開始與結束時，焦點都在首頁「影音」。"""
    adb, keys, expect, focus, shot = t.adb, t.keys, t.expect, t.expect_focus, t.shot
    make_files(Path("test-photos"))
    k = Tools(t)
    tokens = k.tokens
    color, near, wait_color, sockets, restart = k.color, k.near, k.wait_color, k.sockets, k.restart
    open_album, open_import, request, send, expect_closed = k.open_album, k.open_import, k.request, k.send, k.expect_closed

    # 沒有照片
    global LANDSCAPE
    LANDSCAPE = color()
    open_album()
    expect("沒有照片時有說明", any("還沒有照片" in x for x in t.texts(t.screen())))
    shot("20-album-empty")

    # 匯入：先試各種應該被拒絕的情況
    host, token = open_import()
    k.shot_without_qr("21-import")
    code, page, _ = request(host, f"GET / HTTP/1.1\r\nHost: {host}\r\n\r\n", "empty")
    expect("手機頁面可開啟，且不含代碼", code == 200 and "傳照片到幸福電視" in page and token not in page, page[:200])
    for label, wanted, args in (
        ("錯誤代碼", 403, dict(token="x" * 22, file="blue.jpg")),
        ("其他網站來源", 403, dict(token=token, file="blue.jpg", origin="http://evil.example")),
        ("錯誤 Host", 403, dict(token=token, file="blue.jpg", host_header="evil.example")),
        ("假圖片", 415, dict(token=token, file="fake.jpg")),
        ("不完整的圖片", 415, dict(token=token, file="cut.jpg")),
        ("超大檔案", 413, dict(token=token, length=21 * 1024 * 1024)),
        ("像素過大", 413, dict(token=token, file="bomb.png")),
    ):
        code = send(host, **args)[0]
        expect(f"拒絕{label}", code == wanted, str(code))
    expect("被拒絕的都沒有計入", "已收到 0 張" in t.texts(t.screen()))
    for number, name in enumerate(("blue.jpg", "green.jpg", "purple.png"), 1):
        code = send(host, token, file=name)[0]
        expect(f"收到 {name}", code == 200, str(code))
        expect(f"電視顯示第 {number} 張", f"已收到 {number} 張" in t.texts(t.screen()))
    expect("完成", send(host, token, "/done")[0] == 200)
    expect("畫面顯示匯入完成", "匯入完成" in t.texts(t.screen()))
    focus("匯入完成頁", "返回照片", 2)
    shot("22-import-done")
    expect_closed("傳完後", host, token)
    keys("DPAD_CENTER")
    focus("回到照片頁", "匯入照片")
    names = [x for x in t.texts(t.screen()) if x.startswith("照片 ")]
    expect("相簿有三張，第一張是預設", names == ["照片 1・預設", "照片 2", "照片 3"], str(names))
    time.sleep(1)
    shot("23-album")

    # 首頁、重新開啟、覆蓋安裝
    keys("BACK")
    keys("BACK")
    focus("回到首頁", "設定", 6)
    wait_color("首頁顯示預設照片", BLUE)
    shot("24-home-photo")

    restart()
    wait_color("完全關閉後重開，照片還在", BLUE)
    adb("install", "-r", t.apk)
    t.start()
    wait_color("覆蓋安裝後，照片還在", BLUE)

    # 單張設定
    open_album()
    keys("DPAD_DOWN")
    focus("往下到照片", "照片 1・預設")
    keys("DPAD_RIGHT")
    focus("往右到照片", "照片 2")
    keys("DPAD_CENTER")
    focus("單張照片頁", "位置：置中", 5)
    keys("DPAD_CENTER", "DPAD_CENTER")
    focus("切換位置", "位置：偏右", 5)
    image = t.capture()
    expect("偏右時照片在右側，左側是底色",
           near(image.getpixel(SPOT), GREEN) and sum(image.getpixel((100, 60))) < 120, str(image.getpixel((100, 60))))
    shot("25-photo-right")
    keys("DPAD_RIGHT")
    keys("DPAD_CENTER")
    focus("設為預設", "已是預設照片", 5)
    keys("BACK")
    focus("返回照片頁停在同一張", "照片 2・預設")

    # 輪播：在首頁操作遙控器時照常切換
    keys("DPAD_UP")
    for _ in range(4):
        if any(n.get("focused") == "true" and t.label_of(n).startswith("輪播") for n in t.screen()):
            break
        keys("DPAD_LEFT")
    focus("到輪播按鈕", "輪播：關")
    keys("DPAD_CENTER")
    focus("開啟輪播", "輪播：30 秒")
    keys("BACK")
    keys("BACK")
    wait_color("首頁先顯示新的預設照片", GREEN)

    def memory():
        return int(re.search(r"TOTAL(?: PSS)?:?\s+(\d+)", adb("shell", "dumpsys", "meminfo", t.PKG))[1]) // 1024

    before = memory()
    for wanted, name in ((PURPLE, "第三張"), (BLUE, "第一張"), (GREEN, "回到第二張")):
        keys("DPAD_LEFT")
        keys("DPAD_RIGHT")
        wait_color(f"輪播到{name}", wanted, 45)
        focus("輪播中焦點正常", "設定", 6)
        if wanted is PURPLE:
            shot("26-home-portrait")
    after = memory()
    print(f"記憶體：輪播前 {before} MB，一輪後 {after} MB", flush=True)
    expect("輪播沒有持續增加記憶體", after < before + 60, f"{before} -> {after}")
    # 離開、待機、多次錯誤都要關閉
    restart()
    open_album()
    host, token = open_import()
    keys("BACK")
    expect_closed("按返回後", host, token)
    focus("返回照片頁", "匯入照片")
    host, token = open_import()
    keys("HOME")
    expect_closed("切到系統桌面後", host, token)
    t.start()
    focus("回來後沒有自動重新接收", "返回照片", 2)
    expect("沒有自動重新接收", not sockets())
    keys("DPAD_CENTER")
    host, token = open_import()
    keys("SLEEP")
    expect_closed("待機後", host, token)
    keys("WAKEUP")
    restart()
    open_album()
    host, token = open_import()
    for _ in range(5):
        send(host, "wrong")
    expect_closed("錯誤 5 次後", host, token)

    # 刪除
    restart()
    open_album()
    keys("DPAD_DOWN")
    keys("DPAD_CENTER")
    for _ in range(3):
        keys("DPAD_RIGHT")
    focus("到刪除按鈕", "刪除", 5)
    keys("DPAD_CENTER")
    focus("刪除要再按一次", "再按一次刪除", 5)
    keys("DPAD_CENTER")
    focus("刪除後回照片頁", "匯入照片")
    expect("剩下兩張", any(x.startswith("共 2 張") for x in t.texts(t.screen())))
    for _ in range(3):
        keys("DPAD_RIGHT")
    focus("到全部刪除", "全部刪除")
    keys("DPAD_LEFT")
    keys("DPAD_RIGHT")
    keys("DPAD_CENTER")
    focus("全部刪除要再按一次", "再按一次全部刪除")
    keys("DPAD_CENTER")
    focus("全部刪除後", "匯入照片")
    expect("相簿已清空", any("還沒有照片" in x for x in t.texts(t.screen())))
    keys("BACK")
    keys("BACK")
    wait_color("首頁回到替代背景", LANDSCAPE)

    log = adb("logcat", "-d")
    expect("代碼沒有出現在系統紀錄", not any(x in log for x in tokens))
    adb("shell", "rm", "-rf", REMOTE)
    restart()
