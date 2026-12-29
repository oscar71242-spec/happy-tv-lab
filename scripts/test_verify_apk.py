"""檢查工具的反向測試。設定 MANIFEST_DUMP 時，會改用真正 APK 的內容再測一次。"""
import os
import re
import unittest

from verify_apk import ACTIVITY, check

A = "http://schemas.android.com/apk/res/android:"
PKG = "io.github.oscar71242spec.happytv.lab"
INTERNAL = f"{PKG}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"


def a(name, value, raw=True):
    return f'A: {A}{name}(0x01010003)=' + (f'"{value}" (Raw: "{value}")' if raw else value)


SAMPLE = "\n".join([
    "N: android=http://schemas.android.com/apk/res/android (line=2)",
    "  E: manifest (line=2)",
    f'    A: package="{PKG}" (Raw: "{PKG}")',
    "      E: uses-sdk (line=7)",
    "        " + a("minSdkVersion", "26", False),
    "        " + a("targetSdkVersion", "36", False),
    "      E: permission (line=9)",
    "        " + a("name", INTERNAL),
    "        " + a("protectionLevel", "0x00000002", False),
    "      E: uses-permission (line=11)",
    "        " + a("name", INTERNAL),
    "      E: uses-permission (line=12)",
    "        " + a("name", "android.permission.INTERNET"),
    "      E: queries (line=13)",
    "          E: intent (line=14)",
    "              E: action (line=15)",
    "                " + a("name", "android.intent.action.OPEN_DOCUMENT"),
    "              E: data (line=16)",
    "                " + a("mimeType", "image/*"),
    "      E: application (line=17)",
    "        " + a("usesCleartextTraffic", "false", False),
    "        " + a("allowBackup", "false", False),
    "          E: activity (line=20)",
    "            " + a("name", ACTIVITY),
    "            " + a("exported", "true", False),
    "              E: intent-filter (line=24)",
    "                  E: action (line=25)",
    "                    " + a("name", "android.intent.action.MAIN"),
    "                  E: category (line=26)",
    "                    " + a("name", "android.intent.category.LAUNCHER"),
    "                  E: category (line=27)",
    "                    " + a("name", "android.intent.category.LEANBACK_LAUNCHER"),
    "",
])


def attr(text, name, value):
    """改掉第一個指定屬性；沒改到就讓測試失敗。value 為 None 時刪除整行。"""
    pattern = r"(?m)^(\s*A: (?:\S+:)?" + name + r"(?:\(0x[0-9a-f]+\))?=).*\n"
    new, count = re.subn(pattern, "" if value is None else rf"\g<1>{value}\n", text, count=1)
    assert count == 1, name
    return new


def inside_app(text, tag, *attrs):
    pad = re.search(r"(?m)^(\s*)E: application ", text)[1] + "    "
    return text.rstrip("\n") + f"\n{pad}E: {tag} (line=99)\n" + "".join(f"{pad}  {x}\n" for x in attrs)


def at_root(text, tag, *attrs):
    pad = re.search(r"(?m)^(\s*)E: application ", text)[1]
    return text.rstrip("\n") + f"\n{pad}E: {tag} (line=99)\n" + "".join(f"{pad}  {x}\n" for x in attrs)


def swap(text, old, new):
    assert old in text, old
    return text.replace(old, new)


def bad_cases(good):
    yield "空白", ""
    yield "看不懂的行", good + "  X: something\n"
    yield "錯誤 package", attr(good, "package", '"com.example.other" (Raw: "com.example.other")')
    yield "可備份", attr(good, "allowBackup", "true")
    yield "缺 allowBackup", attr(good, "allowBackup", None)
    yield "缺 application", good[:re.search(r"(?m)^\s*E: application ", good).start()]
    yield "兩個 application", at_root(good, "application", a("allowBackup", "false", False))
    yield "內部權限為 normal", attr(good, "protectionLevel", "0x00000000")
    yield "內部權限等級看不懂", attr(good, "protectionLevel", "unknown")
    yield "缺內部權限等級", attr(good, "protectionLevel", None)
    yield "內部權限名稱不同", swap(good, INTERNAL, INTERNAL + "2")
    yield "重複的網路權限", at_root(good, "uses-permission", a("name", "android.permission.INTERNET"))
    yield "缺網路權限", swap(good, "android.permission.INTERNET", INTERNAL)
    for extra in ("ACCESS_NETWORK_STATE", "ACCESS_FINE_LOCATION", "READ_EXTERNAL_STORAGE", "READ_MEDIA_IMAGES",
                  "CAMERA", "RECORD_AUDIO", "BLUETOOTH_CONNECT", "RECEIVE_BOOT_COMPLETED"):
        yield f"多了 {extra}", at_root(good, "uses-permission", a("name", f"android.permission.{extra}"))
    yield "查詢所有圖片以外的檔案", swap(good, "image/*", "*/*")
    yield "查詢其他動作", swap(good, "android.intent.action.OPEN_DOCUMENT", "android.intent.action.VIEW")
    yield "多一組查詢", at_root(good, "queries")
    yield "允許明碼對外連線", attr(good, "usesCleartextTraffic", "true")
    yield "缺明碼連線設定", attr(good, "usesCleartextTraffic", None)
    yield "sdk-23 權限", at_root(good, "uses-permission-sdk-23", a("name", "android.permission.CAMERA"))
    yield "可偵錯", swap(good, "allowBackup(", "debuggable(0x0101000f)=true\n        A: " + A + "allowBackup(")
    yield "多一個對外元件", inside_app(good, "receiver", a("name", "x.Y"), a("exported", "true", False))
    yield "元件缺 exported", inside_app(good, "service", a("name", "x.Y"))
    yield "exported 看不懂", inside_app(good, "service", a("name", "x.Y"), a("exported", "@0x7f010000", False))
    yield "啟動頁缺 exported", attr(good, "exported", None)
    yield "主畫面", swap(good, "android.intent.category.LEANBACK_LAUNCHER", "android.intent.category.HOME")
    yield "只剩一種啟動入口", swap(good, "android.intent.category.LEANBACK_LAUNCHER", "android.intent.category.LAUNCHER")
    yield "開機啟動", swap(good, "android.intent.action.MAIN", "android.intent.action.BOOT_COMPLETED")
    yield "targetSdk 過低", attr(good, "targetSdkVersion", "28")


class VerifyTest(unittest.TestCase):
    def run_all(self, good):
        self.assertEqual([], check(good, PKG))
        for name, text in bad_cases(good):
            with self.subTest(name):
                self.assertTrue(check(text, PKG), "應該拒絕，卻通過了")

    def test_sample(self):
        self.run_all(SAMPLE)

    @unittest.skipUnless("MANIFEST_DUMP" in os.environ, "沒有真正的 APK 內容")
    def test_real_apk(self):
        with open(os.environ["MANIFEST_DUMP"], encoding="utf-8") as source:
            self.run_all(source.read())


if __name__ == "__main__":
    unittest.main(verbosity=2)
