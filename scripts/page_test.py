"""用真正的 Chrome 操作手機匯入頁：選檔、成功、失敗重試、超過張數、完成、代碼清除。

用法：page_test.py classpath（內含 PhotoServer 與 PageHarness）；CHROMEDRIVER 可指定位置。
"""
import base64
import http.server
import json
import os
import socket
import subprocess
import sys
import tempfile
import threading
import time
import urllib.request
from pathlib import Path

DRIVER_PORT = 9517
FILE_KEY = "element-6066-11e4-a52e-4f735466cecf"


def call(method, path, body=None):
    request = urllib.request.Request(
        f"http://127.0.0.1:{DRIVER_PORT}{path}", method=method,
        data=None if body is None else json.dumps(body).encode(), headers={"Content-Type": "application/json"})
    with urllib.request.build_opener(urllib.request.ProxyHandler({})).open(request, timeout=60) as r:
        return json.load(r)["value"]


def lan_address():
    """本機的區域位址；找不到時才用 127.0.0.1。"""
    for line in subprocess.run(["hostname", "-I"], capture_output=True, text=True).stdout.split():
        if line.startswith(("10.", "192.168.", "172.")):
            return line
    return "127.0.0.1"


class Outside:
    """可以連到的第三方網站替身，記錄收到幾次請求。"""

    def __init__(self):
        outer = self
        self.hits = 0
        pixel = base64.b64decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==")

        class Handler(http.server.BaseHTTPRequestHandler):
            def do_GET(self):
                if self.path.startswith(("/x.png", "/y")):
                    outer.hits += 1
                body = pixel if self.path.startswith("/x.png") else b"<title>x</title>"
                self.send_response(200)
                self.send_header("Content-Type", "image/png" if self.path.startswith("/x.png") else "text/html")
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)

            def log_message(self, *args):
                pass

        server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.port = server.server_port
        threading.Thread(target=server.serve_forever, daemon=True).start()


class Page:
    def __init__(self, classpath):
        env = {k: v for k, v in os.environ.items() if k != "JAVA_TOOL_OPTIONS"}
        self.app = subprocess.Popen(
            ["java", "-cp", classpath, "io.github.oscar71242spec.happytv.PageHarness", lan_address()],
            stdout=subprocess.PIPE, text=True, env=env)
        self.link = self.app.stdout.readline().split()[1]
        self.host, self.token = self.link.removeprefix("http://").split("/#")
        options = {"args": ["--headless=new", "--no-sandbox", "--no-proxy-server", "--window-size=390,844"]}
        if os.environ.get("CHROME"):
            options["binary"] = os.environ["CHROME"]
        self.id = call("POST", "/session", {"capabilities": {"alwaysMatch": {
            "browserName": "chrome", "goog:chromeOptions": options}}})["sessionId"]
        call("POST", f"/session/{self.id}/url", {"url": self.link})

    def js(self, code):
        return call("POST", f"/session/{self.id}/execute/sync", {"script": f"return {code}", "args": []})

    def text(self, name):
        return self.js(f"document.getElementById('{name}').innerText")

    def hidden(self, name):
        return self.js(f"document.getElementById('{name}').hidden")

    def element(self, name):
        return call("POST", f"/session/{self.id}/element", {"using": "css selector", "value": f"#{name}"})[FILE_KEY]

    def pick(self, *files):
        value = "\n".join(map(str, files))
        call("POST", f"/session/{self.id}/element/{self.element('pick')}/value", {"text": value})

    def click(self, name):
        call("POST", f"/session/{self.id}/element/{self.element(name)}/click", {})

    def wait(self, label, test):
        for _ in range(100):
            if test():
                print(f"通過｜{label}", flush=True)
                return
            time.sleep(.1)
        print(f"不通過｜{label}｜{self.text('state')}｜{self.text('list')}", flush=True)
        sys.exit(1)

    def finish(self):
        call("DELETE", f"/session/{self.id}")
        try:
            lines = self.app.communicate(timeout=5)[0].split("\n")
        except subprocess.TimeoutExpired:
            self.app.kill()
            lines = self.app.communicate()[0].split("\n")
        return [x for x in lines if x]


def check(label, ok, detail=""):
    print(("通過" if ok else "不通過") + f"｜{label}" + ("" if ok else f"｜{detail}"), flush=True)
    if not ok:
        sys.exit(1)


def main(classpath):
    folder = Path(tempfile.mkdtemp())
    good = [folder / f"{i:02d}.jpg" for i in range(23)]
    for path in good:
        path.write_bytes(b"photo" * 2000)
    fake = folder / "fake.jpg"
    fake.write_bytes(b"FAKE" * 100)
    big = folder / "big.jpg"
    big.write_bytes(b"\0" * (21 * 1024 * 1024))

    page = Page(classpath)
    check("網址列已清除代碼", page.js("location.href") == f"http://{page.host}/", page.js("location.href"))
    check("頁面內容不含代碼", page.token not in page.js("document.documentElement.outerHTML"))
    check("有未加密提醒", "沒有加密" in page.js("document.body.innerText"))
    check("有 JPEG 說明", "JPEG" in page.js("document.body.innerText"))
    # 對照服務確實連得到：沒有安全規則的頁面能載入，手機頁面不能，而且對照服務完全沒收到請求。
    outside = Outside()
    load = ("new Promise(r=>{var i=new Image();i.onload=()=>r('載入');i.onerror=()=>r('擋下');"
            f"i.src='http://127.0.0.1:{outside.port}/x.png?'+Math.random()}})")
    fetch = f"fetch('http://127.0.0.1:{outside.port}/y').then(()=>'載入',()=>'擋下')"
    results = [page.js(load), page.js(fetch)]
    check("安全規則擋下第三方圖片與連線", results == ["擋下", "擋下"] and outside.hits == 0, f"{results} {outside.hits}")
    call("POST", f"/session/{page.id}/window/new", {"type": "tab"})
    tabs = call("GET", f"/session/{page.id}/window/handles")
    call("POST", f"/session/{page.id}/window", {"handle": tabs[1]})
    call("POST", f"/session/{page.id}/url", {"url": f"http://127.0.0.1:{outside.port}/"})
    outside.hits = 0
    results = [page.js(load), page.js(fetch)]
    check("對照：沒有安全規則時載得到", results == ["載入", "載入"] and outside.hits == 2, f"{results} {outside.hits}")
    call("DELETE", f"/session/{page.id}/window")
    call("POST", f"/session/{page.id}/window", {"handle": tabs[0]})
    page.pick(good[0], fake, big)
    page.wait("部分失敗時逐張說明，並可重選或完成", lambda: "2 張沒有成功" in page.text("state")
              and not page.hidden("choose") and not page.hidden("done"))
    lines = page.text("list").split("\n")
    check("逐張結果正確", "已存到電視" in lines[0] and "JPEG" in lines[1] and "太大" in lines[2], str(lines))
    page.pick(good[1])
    page.wait("重試全部成功後自動完成", lambda: page.text("state").startswith("完成") and page.hidden("choose"))
    out = page.finish()
    check("電視端存兩張後關閉", out == ["saved 1", "saved 2", "closed DONE 2"], str(out))

    page = Page(classpath)
    page.pick(*good)
    page.wait("超過 20 張會明確說明", lambda: "你選了 23 張" in page.text("list") and "3 張不會傳" in page.text("list"))
    page.wait("傳完 20 張後等使用者決定", lambda: not page.hidden("done"))
    page.click("done")
    page.wait("按完成後結束", lambda: page.text("state").startswith("完成"))
    out = page.finish()
    check("電視端剛好存 20 張", out[-1] == "closed DONE 20", str(out[-2:]))

    page = Page(classpath)
    page.app.terminate()
    page.app.wait()
    page.pick(good[0])
    page.wait("電視已離開時顯示連線中斷", lambda: "連線中斷" in page.text("list") and not page.hidden("choose"))
    page.finish()


if __name__ == "__main__":
    driver = subprocess.Popen([os.environ.get("CHROMEDRIVER", "chromedriver"), f"--port={DRIVER_PORT}"],
                              stdout=subprocess.DEVNULL)
    try:
        for _ in range(50):
            with socket.socket() as s:
                if s.connect_ex(("127.0.0.1", DRIVER_PORT)) == 0:
                    break
            time.sleep(.2)
        main(sys.argv[1])
    finally:
        driver.terminate()
