"""把已經測試過的 APK 改用另一把金鑰簽章，並確認內容完全沒有改變。

用法：
  resign.py sign 測試過的.apk 輸出.apk 金鑰.pfx 預期指紋   （密碼由環境變數 KEY_PASSWORD 提供）
  resign.py compare 測試過的.apk 公開的.apk
"""
import os
import re
import subprocess
import sys
import zipfile
from pathlib import Path


def tool(name):
    versions = sorted(Path(os.environ["ANDROID_HOME"], "build-tools").iterdir(),
                      key=lambda p: [int(x) for x in re.findall(r"\d+", p.name)])
    return str(versions[-1] / name)


def contents(apk):
    """每個檔案的名稱、壓縮方式與完整內容；順序也要相同。"""
    with zipfile.ZipFile(apk) as z:
        names = z.namelist()
        assert names and len(names) == len(set(names)), "APK 是空的或有重複檔名"
        assert not [n for n in names if re.match(r"META-INF/.*\.(SF|RSA|DSA|EC)$", n)], "不預期的舊式簽章檔"
        return [(i.filename, i.compress_type, z.read(i)) for i in z.infolist()]


def compare(tested, other):
    a, b = contents(tested), contents(other)
    if a != b:
        sys.exit("不通過：簽章前後的內容不同")
    print(f"通過：{len(a)} 個檔案的內容完全相同")


def fingerprint(apk):
    out = subprocess.run([tool("apksigner"), "verify", "--print-certs", apk], check=True, capture_output=True, text=True).stdout
    found = re.findall(r"certificate SHA-256 digest: ([0-9a-f]{64})", out)
    if len(set(found)) != 1:
        sys.exit(f"不通過：簽章憑證數量不是 1：{len(set(found))}")
    return found[0]


def sign(tested, output, key, expected):
    if not re.fullmatch(r"[0-9a-f]{64}", expected):
        sys.exit("不通過：沒有正確的預期指紋")
    subprocess.run([tool("apksigner"), "sign", "--ks", key, "--ks-type", "PKCS12", "--ks-pass", "env:KEY_PASSWORD",
                    "--v1-signing-enabled", "false", "--v2-signing-enabled", "true", "--v3-signing-enabled", "true",
                    "--v4-signing-enabled", "false", "--out", output, tested], check=True)
    if fingerprint(output) != expected:
        Path(output).unlink()
        sys.exit("不通過：不是預期的金鑰")
    if fingerprint(tested) == expected:
        sys.exit("不通過：測試版不應該使用固定金鑰")
    compare(tested, output)


if __name__ == "__main__":
    {"sign": sign, "compare": compare}[sys.argv[1]](*sys.argv[2:])
