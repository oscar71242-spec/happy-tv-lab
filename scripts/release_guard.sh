#!/usr/bin/env bash
# 讀取 GitHub 目前的保護設定並檢查。用法：release_guard.sh 環境名稱
set -euo pipefail
API="repos/$GITHUB_REPOSITORY"
D=$(mktemp -d)
gh api "$API/environments/$1" > "$D/env.json"
gh api "$API/environments/$1/deployment-branch-policies" > "$D/policies.json"
for id in $(gh api "$API/rulesets" -q '.[] | select(.target == "tag") | .id'); do gh api "$API/rulesets/$id"; done | jq -s . > "$D/rulesets.json"
python3 scripts/check_release_guard.py "$1" "$GITHUB_REF_NAME" "$GITHUB_REPOSITORY_OWNER_ID" "$D"/{env,policies,rulesets}.json
{
  echo "## 核准前請核對"
  echo "- 標籤：\`$GITHUB_REF_NAME\`"
  echo "- 版本（commit）：\`$GITHUB_SHA\`"
  echo "- 執行編號：\`$GITHUB_RUN_ID\`"
  echo "- 工作流程：\`$GITHUB_WORKFLOW_REF\`"
  echo
  echo "版本必須和 ChatGPT 複審通過的完全相同。不同就按拒絕。"
} >> "$GITHUB_STEP_SUMMARY"
