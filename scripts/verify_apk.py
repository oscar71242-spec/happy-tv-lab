"""檢查建置完成的 APK 是否符合階段 A2 的安全範圍。

原則：看不懂、缺少或不明確，一律視為不通過。
用法：verify_apk.py manifest.txt package
"""
import re
import sys
from dataclasses import dataclass, field

ANDROID = "http://schemas.android.com/apk/res/android:"
ACTIVITY = "io.github.oscar71242spec.happytv.MainActivity"
MAIN = "android.intent.action.MAIN"
LAUNCHERS = {"android.intent.category.LAUNCHER", "android.intent.category.LEANBACK_LAUNCHER"}
COMPONENTS = {"activity", "activity-alias", "service", "receiver", "provider"}
# 只接受認得的標籤；出現新標籤時要先由人確認。
APP_CHILDREN = COMPONENTS | {"meta-data", "uses-library"}
ROOT_CHILDREN = {"uses-sdk", "uses-feature", "uses-permission", "permission", "queries", "application"}
INTERNET = "android.permission.INTERNET"  # 唯一允許的使用者權限，只供匯入照片


@dataclass
class Node:
    tag: str
    attrs: dict = field(default_factory=dict)
    children: list = field(default_factory=list)

    def walk(self):
        yield self
        for child in self.children:
            yield from child.walk()

    def named(self, tag):
        return [c for c in self.children if c.tag == tag]


def parse(text: str) -> Node:
    """解析 aapt2 dump xmltree；任何不認得的行都會丟出錯誤。"""
    root, stack = None, []
    for number, line in enumerate(text.splitlines(), 1):
        if not line.strip() or re.match(r"\s*N: \w+=\S+ \(line=\d+\)$", line):
            continue
        indent = len(line) - len(line.lstrip())
        m = re.match(r"\s*E: ([\w.-]+) \(line=\d+\)$", line)
        if m:
            node = Node(m[1])
            while stack and stack[-1][0] >= indent:
                stack.pop()
            if stack:
                stack[-1][1].children.append(node)
            elif root is None:
                root = node
            else:
                raise ValueError(f"第 {number} 行：有兩個根節點")
            stack.append((indent, node))
            continue
        m = re.match(r"\s*A: (?:" + re.escape(ANDROID) + r")?(\w+)(?:\(0x[0-9a-f]{8}\))?=(.+)$", line)
        if not m or not stack:
            raise ValueError(f"第 {number} 行看不懂：{line.strip()[:120]}")
        quoted = re.match(r'"([^"]*)"(?: \(Raw: "[^"]*"\))?$', m[2])
        attrs = stack[-1][1].attrs
        if m[1] in attrs:
            raise ValueError(f"第 {number} 行：屬性重複 {m[1]}")
        attrs[m[1]] = quoted[1] if quoted else m[2].strip()
    if root is None or root.tag != "manifest":
        raise ValueError("讀不到 manifest")
    return root


def number(value) -> int | None:
    try:
        return int(value, 0)
    except (TypeError, ValueError):
        return None


def check(text: str, package: str) -> list[str]:
    try:
        root = parse(text)
    except ValueError as error:
        return [str(error)]
    errors = []

    def need(ok, message):
        if not ok:
            errors.append(message)

    need(root.attrs.get("package") == package, f"package 不符：{root.attrs.get('package')}")
    need("sharedUserId" not in root.attrs, "使用了 sharedUserId")
    for child in root.children:
        need(child.tag in ROOT_CHILDREN, f"未確認的標籤：{child.tag}")
    sdk = root.named("uses-sdk")
    need(len(sdk) == 1 and (number(sdk[0].attrs.get("targetSdkVersion")) or 0) >= 31,
         "targetSdkVersion 缺少或低於 31")

    # AndroidX 自動加入、只供 App 自己使用的保護性宣告，不是使用者權限。
    internal = f"{package}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
    used = [use.attrs.get("name") for use in root.named("uses-permission")]
    for name in used:
        need(name in {internal, INTERNET}, f"不允許的權限：{name}")
    need(used.count(INTERNET) == 1, "INTERNET 必須剛好宣告一次")
    declared = root.named("permission")
    for item in declared:
        need(item.attrs.get("name") == internal, f"不明的權限宣告：{item.attrs.get('name')}")
        level = item.attrs.get("protectionLevel")
        need(level == "signature" or number(level) == 2, f"內部權限不是 signature：{level}")
    need(len(declared) == used.count(internal) <= 1, "內部權限的宣告與使用不一致")

    # 只允許查詢「有沒有內建檔案選擇器」，不能列出其他 App。
    queries = [(n.tag, n.attrs) for q in root.named("queries") for n in q.walk()]
    need(queries == [("queries", {}), ("intent", {}),
                     ("action", {"name": "android.intent.action.OPEN_DOCUMENT"}),
                     ("data", {"mimeType": "image/*"})], f"查詢範圍不符：{queries}")

    apps = root.named("application")
    if len(apps) != 1:
        return errors + [f"application 數量不是 1：{len(apps)}"]
    app = apps[0]
    need(app.attrs.get("allowBackup") == "false", "allowBackup 必須明確為 false")
    need(app.attrs.get("usesCleartextTraffic") == "false", "usesCleartextTraffic 必須明確為 false")
    need(app.attrs.get("debuggable", "false") == "false", "release 版可偵錯")
    need(app.attrs.get("testOnly", "false") == "false", "標記為 testOnly")
    for child in app.children:
        need(child.tag in APP_CHILDREN, f"未確認的標籤：{child.tag}")

    exported = []
    for node in app.walk():
        name = node.attrs.get("name", "")
        if node.tag in COMPONENTS:
            value = node.attrs.get("exported")
            need(bool(name), f"{node.tag} 沒有名稱")
            need(value in {"true", "false"}, f"exported 未明確設定：{name}＝{value}")
            if value != "false":
                exported.append((node.tag, name))
        if node.tag == "category":
            need(name in LAUNCHERS, f"不允許的 category：{name}")
        if node.tag == "action" and name != MAIN:
            errors.append(f"不允許的 action：{name}")
    need(exported == [("activity", ACTIVITY)], f"對外元件不符：{exported}")

    filters = [f for a in app.named("activity") if a.attrs.get("name") == ACTIVITY
               for f in a.named("intent-filter")]
    need(any({c.attrs.get("name") for c in f.named("action")} == {MAIN}
             and {c.attrs.get("name") for c in f.named("category")} == LAUNCHERS for f in filters),
         "缺少電視與一般啟動入口")
    return errors


if __name__ == "__main__":
    with open(sys.argv[1], encoding="utf-8") as source:
        problems = check(source.read(), sys.argv[2])
    print("\n".join(f"不通過：{p}" for p in problems) or
          "通過：package 正確、使用者權限只有 INTERNET、不可偵錯、不可備份、只有啟動入口對外、非主畫面、不自動啟動")
    sys.exit(bool(problems))
