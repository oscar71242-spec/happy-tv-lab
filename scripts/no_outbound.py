"""確認 App 原始碼沒有主動連線的程式。只有 PhotoServer.kt 可以使用網路，而且只能接收。"""
import re
import sys
from pathlib import Path

SOURCE = Path(__file__).parent.parent / "app/src/main/java"
# 主動連線的常見寫法；PhotoServer 也不可以使用。
OUTBOUND = (r"\bURL\(|openConnection|openStream|HttpURLConnection|OkHttp|WebView|DownloadManager|DatagramSocket|"
            r"MulticastSocket|SocketChannel|\bSocket\(|SocketFactory|\.connect\(|loadUrl|getByName|ACTION_VIEW")
NETWORK = r"java\.net\.|java\.nio\.channels|android\.net\."


def problems(files: dict[str, str]) -> list[str]:
    found = []
    for name, text in files.items():
        found += [f"{name}：主動連線 {m}" for m in re.findall(OUTBOUND, text)]
        if name != "PhotoServer.kt":
            found += [f"{name}：使用網路 {m}" for m in re.findall(NETWORK, text)]
    return found


if __name__ == "__main__":
    # 先確認檢查工具抓得到，再檢查真正的程式。
    for bad in ("val s = Socket(host, 80)", "java.net.URL(x).openStream()", "webView.loadUrl(x)"):
        assert problems({"PhotoServer.kt": bad}), bad
    assert problems({"Other.kt": "import java.net.ServerSocket"})
    sources = {p.name: p.read_text(encoding="utf-8") for p in SOURCE.rglob("*.kt")}
    assert "PhotoServer.kt" in sources
    result = problems(sources)
    print("\n".join(result) or f"通過：{len(sources)} 個檔案都沒有主動連線的程式")
    sys.exit(bool(result))
