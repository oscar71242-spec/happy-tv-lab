"""檢查建置完成的 APK 是否符合階段 A 的安全範圍。用法：verify_apk.py manifest.txt package"""
import re
import sys

ANDROID = r"http://schemas.android.com/apk/res/android:"


def check(tree: str, package: str) -> list[str]:
    errors = []
    elements = []
    for line in tree.splitlines():
        m = re.match(r"\s*E: (\S+)", line)
        if m:
            elements.append((m[1], {}))
            continue
        m = re.match(r"\s*A: (?:" + ANDROID + r")?([\w:]+)(?:\(0x[0-9a-f]+\))?=(.*)", line)
        if m and elements:
            q = re.match(r'"([^"]*)"', m[2])
            elements[-1][1][m[1]] = q[1] if q else m[2].strip()

    if not any(t == "manifest" for t, _ in elements):
        return ["讀不到 manifest"]

    # AndroidX 自動加入、只供 App 自己使用的保護性宣告，不是使用者權限。
    allowed = {f"{package}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"}
    exported = []
    for tag, attrs in elements:
        name = attrs.get("name", "")
        if tag.startswith("uses-permission") and name not in allowed:
            errors.append(f"不允許的權限：{name}")
        if tag == "application" and attrs.get("debuggable", "false") != "false":
            errors.append("release 版可偵錯")
        if tag in {"activity", "activity-alias", "service", "receiver", "provider"}:
            if attrs.get("exported", "false") != "false":
                exported.append(name)
        if tag == "category" and name.endswith(".HOME"):
            errors.append("註冊了主畫面")
        if tag == "action" and "BOOT_COMPLETED" in name:
            errors.append("註冊了開機啟動")
    if exported != ["io.github.oscar71242spec.happytv.MainActivity"]:
        errors.append(f"對外元件不符：{exported}")
    return errors


if __name__ == "__main__":
    problems = check(open(sys.argv[1], encoding="utf-8").read(), sys.argv[2])
    print("\n".join(problems) or "通過：無使用者權限、不可偵錯、只有啟動入口對外、非主畫面、不自動啟動")
    sys.exit(bool(problems))
