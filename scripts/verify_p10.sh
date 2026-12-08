#!/usr/bin/env bash
# P10 联调：会话历史 / 文档列表与详情 / 问答日志 / 审计 / 健康 / 模型清单。
#
# 前置：MySQL 已建表（含 p09_chat.sql），Java 已启动，ADMIN 账号可用。
# 用法：
#   P08_ADMIN_USERNAME=admin P08_ADMIN_PASSWORD='Admin@12345' bash scripts/verify_p10.sh
#   bash scripts/verify_p10.sh --base http://127.0.0.1:8080
# 退出码：0 全通过；1 有失败；2 服务不可达。

set -uo pipefail

BASE="${P08_BASE:-http://127.0.0.1:8080}"
USERNAME="${P08_ADMIN_USERNAME:-admin}"
PASSWORD="${P08_ADMIN_PASSWORD:-}"

while [[ $# -gt 0 ]]; do
  case "$1" in
    --base) BASE="$2"; shift 2 ;;
    *) echo "未知参数: $1"; exit 1 ;;
  esac
done

PASS=0; FAIL=0
ok()   { echo "  ✅ $1"; PASS=$((PASS+1)); }
bad()  { echo "  ❌ $1"; FAIL=$((FAIL+1)); }
step() { echo; echo "=== $1 ==="; }
py()   { python3 -c "$@"; }

step "0. 服务可达性"
if ! curl -s -o /dev/null --max-time 3 "$BASE/api/auth/login" -X POST \
      -H 'Content-Type: application/json' -d '{}'; then
  echo "❌ 连不上 ${BASE}（先启动 Java）"; exit 2
fi
ok "服务可达：${BASE}"

step "1. 未登录探针（管理端全部 401）"
for path in /api/admin/documents /api/admin/chat-logs /api/admin/audit-logs /api/admin/health; do
  CODE=$(curl -s -o /dev/null -w '%{http_code}' "$BASE$path")
  [[ "$CODE" == "401" ]] && ok "$path → 401" || bad "$path 期望 401，实际 $CODE"
done

step "2. 管理员登录"
[[ -z "$PASSWORD" ]] && { echo "❌ 未设置 P08_ADMIN_PASSWORD"; exit 1; }
LOGIN=$(curl -s -X POST "$BASE/api/auth/login" -H 'Content-Type: application/json' \
  -d "{\"username\":\"$USERNAME\",\"password\":\"$PASSWORD\"}")
TOKEN=$(echo "$LOGIN" | py "import json,sys;print((json.load(sys.stdin).get('data') or {}).get('token',''))")
[[ -n "$TOKEN" ]] && ok "拿到 token（${#TOKEN} 字符）" || { bad "登录失败：$LOGIN"; exit 1; }
AUTH=(-H "Authorization: Bearer $TOKEN")

step "3. R-11 文档列表"
DOCS=$(curl -s "${AUTH[@]}" "$BASE/api/admin/documents?page=1&size=5")
TOTAL=$(echo "$DOCS" | py "import json,sys;print(json.load(sys.stdin)['data']['total'])")
[[ -n "$TOTAL" ]] && ok "列表可用，total=$TOTAL" || bad "列表异常：$DOCS"

step "4. R-12 详情 + 分块对账（有文档才跑）"
if [[ "${TOTAL:-0}" -gt 0 ]]; then
  DOC_ID=$(echo "$DOCS" | py "import json,sys;print(json.load(sys.stdin)['data']['items'][0]['docId'])")
  DETAIL=$(curl -s "${AUTH[@]}" "$BASE/api/admin/documents/$DOC_ID")
  echo "$DETAIL" | py "
import json,sys
d=json.load(sys.stdin)['data']
chunks=d['chunks']; count=d['chunkCount']
idx=[c['chunkIndex'] for c in chunks]
assert len(chunks)==count, f'分块条数 {len(chunks)} != chunkCount {count}'
assert idx==sorted(idx), f'chunkIndex 未升序: {idx}'
assert all('tokenCount' in c and 'sectionPath' in c for c in chunks), '分块字段缺失'
print(f'  ✅ {d[\"docId\"][:8]}… chunks={len(chunks)} 升序且字段齐全')
" || bad "详情/分块对账失败"
else
  echo "  ⏭️  库里没有文档，跳过分块对账（先走一次 R-10 上传）"
fi

step "5. R-14 问答日志 + 拒答筛选"
LOGS=$(curl -s "${AUTH[@]}" "$BASE/api/admin/chat-logs?page=1&size=20")
echo "$LOGS" | py "import json,sys;d=json.load(sys.stdin)['data'];print(f'  ✅ 问答日志 total={d[\"total\"]}')" \
  || bad "问答日志异常：$LOGS"
REFUSED=$(curl -s "${AUTH[@]}" "$BASE/api/admin/chat-logs?refused=true&size=20")
echo "$REFUSED" | py "
import json,sys
items=json.load(sys.stdin)['data']['items']
assert all(i['refused'] and i['status']=='REFUSED' for i in items), '筛出了非 REFUSED'
print(f'  ✅ refused=true 全部为 REFUSED（{len(items)} 条）')
" || bad "拒答筛选异常"

step "6. R-20 审计日志"
AUDIT=$(curl -s "${AUTH[@]}" "$BASE/api/admin/audit-logs?page=1&size=5")
echo "$AUDIT" | py "
import json,sys
d=json.load(sys.stdin)['data']
assert d['items'], '审计为空（至少要有一次登录记录）'
first=d['items'][0]
assert isinstance(first['detail'], (dict,type(None),str)), 'detail 类型异常'
print(f'  ✅ 审计 total={d[\"total\"]}，detail 类型={type(first[\"detail\"]).__name__}')
" || bad "审计日志异常：$AUDIT"

step "7. 健康检查"
H=$(curl -s "${AUTH[@]}" "$BASE/api/health")
echo "$H" | py "import json,sys;d=json.load(sys.stdin)['data'];assert d['status']=='UP';print(f'  ✅ R-09 UP, version={d[\"version\"]}')" \
  || bad "R-09 异常：$H"
AH=$(curl -s "${AUTH[@]}" "$BASE/api/admin/health?deep=true")
echo "$AH" | py "
import json,sys
d=json.load(sys.stdin)['data']
assert d['status'] in ('UP','DEGRADED'), d['status']
print(f'  ✅ R-19 status={d[\"status\"]} python={d[\"python\"][\"healthy\"]} deps={len(d[\"dependencies\"])}')
" || bad "R-19 异常：$AH"

step "8. R-25 模型清单"
M=$(curl -s "${AUTH[@]}" "$BASE/api/chat/models")
echo "$M" | py "
import json,sys
d=json.load(sys.stdin)['data']
assert d['models'], '模型清单为空（检查 config/models.yaml 是否打进 jar）'
raw=json.dumps(d)
assert 'api_key' not in raw and 'base_url' not in raw, '响应里出现了敏感字段'
print(f'  ✅ {len(d[\"models\"])} 个模型，default={d[\"defaultModel\"]}，无敏感字段')
" || bad "模型清单异常：$M"

step "9. R-05 白名单"
BAD=$(curl -s -o /tmp/p10_bad_model.json -w '%{http_code}' -X POST "$BASE/api/sessions" "${AUTH[@]}" \
  -H 'Content-Type: application/json' -d '{"modelId":"definitely-not-exist"}')
[[ "$BAD" == "400" ]] && ok "非法模型 → 400" || bad "非法模型期望 400，实际 $BAD"
grep -q '"code":1001' /tmp/p10_bad_model.json && ok "错误码 1001" || bad "错误码不符：$(cat /tmp/p10_bad_model.json)"

echo
echo "================ 结果 ================"
echo "通过 ${PASS} 个检查组，失败 ${FAIL} 个（组内子断言见上方各行的 ✅）"
[[ "$FAIL" -eq 0 ]] && exit 0 || exit 1
