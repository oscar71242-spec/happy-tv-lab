"""發布前確認 GitHub 的保護設定；缺任何一項就停止。

用法：check_release_guard.py 環境名稱 標籤 負責人編號 環境.json 標籤規則.json 規則集.json

這只是提早發現設定錯誤。真正的權限邊界在 GitHub 平台：
環境的指定審核者、只允許當次標籤，以及只有負責人能建立標籤的規則集。
"""
import copy
import json
import sys


def problems(name: str, tag: str, owner: int, env: dict, policies: dict, rulesets: list) -> list[str]:
    found = []
    if env.get("name") != name:
        found.append(f"不是 {name} 環境")
    rules = [r for r in env.get("protection_rules") or [] if r.get("type") == "required_reviewers"]
    reviewers = [(p.get("type"), (p.get("reviewer") or {}).get("id")) for r in rules for p in r.get("reviewers") or []]
    if len(rules) != 1 or reviewers != [("User", owner)] or type(reviewers[0][1]) is not int:
        found.append(f"審核者必須只有負責人本人，目前是 {reviewers}")
    elif rules[0].get("prevent_self_review") is not False:
        found.append("「禁止核准自己」必須關閉，否則唯一的審核者無法核准")
    if env.get("can_admins_bypass") is not False:
        found.append("管理者可以略過核准")
    if (env.get("deployment_branch_policy") or {}).get("custom_branch_policies") is not True:
        found.append("沒有限制可以使用的標籤")
    allowed = [(p.get("type"), p.get("name")) for p in policies.get("branch_policies") or []]
    if allowed != [("tag", tag)]:
        found.append(f"只能允許這次的標籤 {tag}，目前是 {allowed}")

    def protects(r):
        ref = (r.get("conditions") or {}).get("ref_name") or {}
        return (r.get("target") == "tag" and r.get("enforcement") == "active" and not ref.get("exclude")
                and bool({"~ALL", f"refs/tags/{tag[0]}*"} & set(ref.get("include") or []))
                and {"creation", "update", "deletion"} <= {x.get("type") for x in r.get("rules") or []})
    if not any(protects(r) for r in rulesets):
        found.append("沒有規則集限制標籤的建立、移動與刪除")
    return found


def self_test():
    owner = 1001
    env = {"name": "release", "can_admins_bypass": False,
           "deployment_branch_policy": {"custom_branch_policies": True, "protected_branches": False},
           "protection_rules": [{"type": "branch_policy"}, {
               "type": "required_reviewers", "prevent_self_review": False,
               "reviewers": [{"type": "User", "reviewer": {"id": owner, "login": "owner"}}]}]}
    tags = {"branch_policies": [{"type": "tag", "name": "t2"}]}
    sets = [{"target": "tag", "enforcement": "active", "conditions": {"ref_name": {"include": ["refs/tags/t*"], "exclude": []}},
             "rules": [{"type": "creation"}, {"type": "update"}, {"type": "deletion"}]}]
    check = lambda e=env, p=tags, s=sets, n="release", t="t2": problems(n, t, owner, e, p, s)
    assert check() == [], check()
    count = 0

    def bad(label, **kwargs):
        nonlocal count
        count += 1
        assert check(**kwargs), f"沒有拒絕：{label}"

    def changed(source, edit):
        copied = copy.deepcopy(source)
        edit(copied)
        return copied

    review = lambda e: e["protection_rules"][1]
    person = {"type": "User", "reviewer": {"id": 2002, "login": "owner"}}
    bad("空環境", e={})
    bad("別的環境", n="rehearsal")
    bad("沒有審核", e=changed(env, lambda e: e["protection_rules"].pop()))
    bad("審核者是空的", e=changed(env, lambda e: review(e).update(reviewers=[])))
    bad("同名但不是本人", e=changed(env, lambda e: review(e).update(reviewers=[person])))
    bad("多一個人", e=changed(env, lambda e: review(e)["reviewers"].append(person)))
    bad("團隊", e=changed(env, lambda e: review(e)["reviewers"][0].update(type="Team")))
    bad("沒有編號", e=changed(env, lambda e: review(e)["reviewers"][0].update(reviewer={"login": "owner"})))
    bad("只有類型", e=changed(env, lambda e: review(e).update(reviewers=[{"type": "User"}])))
    bad("編號是文字", e=changed(env, lambda e: review(e)["reviewers"][0]["reviewer"].update(id=str(owner))))
    bad("會鎖死", e=changed(env, lambda e: review(e).update(prevent_self_review=True)))
    bad("可略過", e=changed(env, lambda e: e.update(can_admins_bypass=True)))
    bad("略過設定不明", e=changed(env, lambda e: e.pop("can_admins_bypass")))
    bad("不限制標籤", e=changed(env, lambda e: e.update(deployment_branch_policy=None)))
    for label, names in {"萬用標籤": [("tag", "t*")], "舊標籤": [("tag", "t1")], "分支": [("branch", "t2")], "沒有": [],
                         "多一個": [("tag", "t2"), ("branch", "main")]}.items():
        bad(label, p={"branch_policies": [{"type": a, "name": b} for a, b in names]})
    bad("沒有規則集", s=[])
    bad("規則集未啟用", s=changed(sets, lambda s: s[0].update(enforcement="evaluate")))
    bad("規則集只管分支", s=changed(sets, lambda s: s[0].update(target="branch")))
    bad("規則集有例外標籤", s=changed(sets, lambda s: s[0]["conditions"]["ref_name"].update(exclude=["refs/tags/t2"])))
    bad("規則集不含這類標籤", s=changed(sets, lambda s: s[0]["conditions"]["ref_name"].update(include=["refs/tags/r*"])))
    for index, label in enumerate(("建立", "移動", "刪除")):
        bad(f"規則集沒有限制{label}", s=changed(sets, lambda s: s[0]["rules"].pop(index)))
    return count


if __name__ == "__main__":
    total = self_test()
    if len(sys.argv) == 1:
        print(f"通過：發布保護檢查工具的正例與 {total} 個反例")
        sys.exit()
    name, tag, owner, *files = sys.argv[1:]
    env, policies, rulesets = (json.load(open(f, encoding="utf-8")) for f in files)
    result = problems(name, tag, int(owner), env, policies, rulesets)
    print("\n".join(f"不通過：{x}" for x in result) or
          f"通過：{name} 只能由負責人核准、不能略過、只限標籤 {tag}，而且標籤受規則集保護")
    sys.exit(bool(result))
