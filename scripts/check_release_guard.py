"""發布前確認 GitHub 的 release 環境真的有保護；缺任何一項就停止。

用法：check_release_guard.py 環境.json 標籤規則.json
"""
import json
import sys


def problems(env: dict, policies: dict) -> list[str]:
    found = []
    rules = env.get("protection_rules") or []
    reviewers = [r for r in rules if r.get("type") == "required_reviewers" and r.get("reviewers")]
    if env.get("name") != "release":
        found.append("不是 release 環境")
    if len(reviewers) != 1:
        found.append("沒有設定必須由誰核准")
    if env.get("can_admins_bypass") is not False:
        found.append("管理者可以略過核准")
    if (env.get("deployment_branch_policy") or {}).get("custom_branch_policies") is not True:
        found.append("沒有限制可以發布的標籤")
    allowed = [(p.get("type"), p.get("name")) for p in policies.get("branch_policies") or []]
    if allowed != [("tag", "t*")]:
        found.append(f"只能允許 t* 標籤，目前是 {allowed}")
    return found


def self_test():
    env = {"name": "release", "can_admins_bypass": False,
           "deployment_branch_policy": {"custom_branch_policies": True, "protected_branches": False},
           "protection_rules": [{"type": "required_reviewers", "reviewers": [{"type": "User"}]}, {"type": "branch_policy"}]}
    tags = {"branch_policies": [{"type": "tag", "name": "t*"}]}
    assert problems(env, tags) == []
    for bad in ({}, {**env, "name": "other"}, {**env, "can_admins_bypass": True}, {**env, "protection_rules": []},
                {**env, "protection_rules": [{"type": "required_reviewers", "reviewers": []}]},
                {**env, "deployment_branch_policy": None}):
        assert problems(bad, tags), bad
    for bad in ({}, {"branch_policies": []}, {"branch_policies": [{"type": "branch", "name": "t*"}]},
                {"branch_policies": [{"type": "tag", "name": "*"}]},
                {"branch_policies": [{"type": "tag", "name": "t*"}, {"type": "branch", "name": "main"}]}):
        assert problems(env, bad), bad


if __name__ == "__main__":
    self_test()
    if len(sys.argv) == 1:
        print("通過：發布保護檢查工具的正反例")
        sys.exit()
    with open(sys.argv[1]) as a, open(sys.argv[2]) as b:
        result = problems(json.load(a), json.load(b))
    print("\n".join(f"不通過：{x}" for x in result) or "通過：發布環境需要核准、不能略過，而且只限 t* 標籤")
    sys.exit(bool(result))
