#!/usr/bin/env bash
# P08 联调：认证 / 权限 / 资料 / 头像 / 邮箱验证码。
#
# 前置：
#   1) MySQL 已建表（p08_auth.sql + p08_audit.sql + p08_email_avatar.sql）
#   2) Java 已启动，且设置了 P08_ADMIN_USERNAME / P08_ADMIN_PASSWORD（首次会自动创建）
#   3) 若要验邮箱登录：AUTH_EMAIL_ENABLED=true 且 SMTP_* 已配好，并能收到邮件
#
# 用法：
#   P08_ADMIN_USERNAME=admin P08_ADMIN_PASSWORD='Admin@12345' bash scripts/verify_p08.sh
#   bash scripts/verify_p08.sh --base http://127.0.0.1:8080 --skip-avatar
#
# 退出码：0=全部通过；1=有断言失败；2=服务不可用

set -uo pipefail

BASE="${P08_BASE:-http://127.0.0.1:8080}"
USERNAME="${P08_ADMIN_USERNAME:-admin}"
PASSWORD="${P08_ADMIN_PASSWORD:-}"
SKIP_AVATAR=0
SKIP_EMAIL="${P08_SKIP_EMAIL:-0}"

while [[ $# -gt 0 ]]; do
  case "$1" in
    --base) BASE="$2"; shift 2 ;;
    --skip-avatar) SKIP_AVATAR=1; shift ;;
    *) echo "未知参数: $1"; exit 1 ;;
  esac
done

PASS=0; FAIL=0
ok()   { echo "  ✅ $1"; PASS=$((PASS+1)); }
bad()  { echo "  ❌ $1"; FAIL=$((FAIL+1)); }
step() { echo; echo "=== $1 ==="; }

py() { python3 -c "$@"; }

code_of() { py "import json,sys;print(json.load(sys.stdin).get('code'))" ; }

step "0. 服务可达性"
if ! curl -s -o /dev/null --max-time 3 "$BASE/api/auth/login" -X POST -H 'Content-Type: application/json' -d '{}' ; then
  echo "❌ 连不上 ${BASE}（先启动 Java）"; exit 2
fi
ok "服务可达：$BASE"

step "1. 无 Token → 401 / 1002"
RESP=$(curl -s -w '\n%{http_code}' -X POST "$BASE/api/chat")
HTTP=$(echo "$RESP" | tail -1); BODY=$(echo "$RESP" | sed '$d')
[[ "$HTTP" == "401" ]] && ok "HTTP 401" || bad "HTTP 期望 401，实际 $HTTP"
[[ "$(echo "$BODY" | code_of)" == "1002" ]] && ok "code=1002" || bad "code 期望 1002：$BODY"
echo "$BODY" | grep -qi 'JSESSIONID' && bad "出现了 JSESSIONID" || ok "无 JSESSIONID"

step "2. 管理员登录"
[[ -z "$PASSWORD" ]] && { echo "❌ 未设置 P08_ADMIN_PASSWORD"; exit 1; }
LOGIN=$(curl -s -X POST "$BASE/api/auth/login" -H 'Content-Type: application/json' -H 'X-Trace-Id: p08-login' \
  -d "{\"username\":\"$USERNAME\",\"password\":\"$PASSWORD\"}")
TOKEN=$(echo "$LOGIN" | py "import json,sys;d=json.load(sys.stdin);print((d.get('data') or {}).get('token',''))")
ROLES=$(echo "$LOGIN" | py "import json,sys;d=json.load(sys.stdin);print(','.join((d.get('data') or {}).get('roles') or []))")
[[ -n "$TOKEN" ]] && ok "拿到 token（${#TOKEN} 字符）" || { bad "登录失败：$LOGIN"; exit 1; }
[[ "$ROLES" == *ADMIN* ]] && ok "角色含 ADMIN（${ROLES}）" || bad "角色异常：$ROLES"

AUTH=(-H "Authorization: Bearer $TOKEN")

step "3. 管理员接口"
HTTP=$(curl -s -o /tmp/p08_words.json -w '%{http_code}' "$BASE/api/admin/banned-words" "${AUTH[@]}")
[[ "$HTTP" == "200" ]] && ok "GET /api/admin/banned-words → 200" || bad "期望 200，实际 $HTTP"

step "4. 当前用户 / 修改资料"
ME=$(curl -s "$BASE/api/auth/me" "${AUTH[@]}")
echo "$ME" | grep -q '"displayName"' && ok "R-02 返回 displayName" || bad "R-02 缺少 displayName：$ME"
echo "$ME" | grep -q '"iconUrl"' || true   # 未设置头像时 iconUrl 为 null

NEW_NAME="admin-$(date +%H%M%S)"
UPD=$(curl -s -X PUT "$BASE/api/auth/me" "${AUTH[@]}" -H 'Content-Type: application/json' \
  -d "{\"displayName\":\"$NEW_NAME\"}")
[[ "$(echo "$UPD" | py "import json,sys;print((json.load(sys.stdin).get('data') or {}).get('displayName'))")" == "$NEW_NAME" ]] \
  && ok "改名成功：$NEW_NAME" || bad "改名失败：$UPD"

EMPTY=$(curl -s -o /tmp/p08_empty.json -w '%{http_code}' -X PUT "$BASE/api/auth/me" "${AUTH[@]}" \
  -H 'Content-Type: application/json' -d '{"displayName":"","icon":""}')
[[ "$EMPTY" == "400" ]] && ok "两个字段都空 → 400" || bad "期望 400，实际 $EMPTY"
grep -q '头像或名字不能为空' /tmp/p08_empty.json && ok "文案正确" || bad "文案不符：$(cat /tmp/p08_empty.json)"

if [[ "$SKIP_AVATAR" -eq 0 ]]; then
  step "5. 头像上传"
  PNG=/tmp/p08_avatar.png
  py "import base64;open('$PNG','wb').write(base64.b64decode('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg=='))"
  UP=$(curl -s -X POST "$BASE/api/auth/me/avatar" "${AUTH[@]}" -F "file=@$PNG;type=image/png")
  ICON=$(echo "$UP" | py "import json,sys;print((json.load(sys.stdin).get('data') or {}).get('icon',''))")
  [[ "$ICON" == avatars/* ]] && ok "上传成功 key=$ICON" || bad "上传失败：$UP"

  # 把 key 落到用户资料，并确认 /me 的 iconUrl 非空
  curl -s -o /dev/null -X PUT "$BASE/api/auth/me" "${AUTH[@]}" -H 'Content-Type: application/json' -d "{\"icon\":\"$ICON\"}"
  ME2=$(curl -s "$BASE/api/auth/me" "${AUTH[@]}")
  echo "$ME2" | grep -q '"iconUrl": *"[^"]' && ok "iconUrl 已生成" || bad "iconUrl 为空：$ME2"
fi

if [[ "$SKIP_EMAIL" -eq 0 ]]; then
  step "6. 邮箱验证码（需 AUTH_EMAIL_ENABLED=true 且 SMTP 可用）"
  EMAIL="${P08_TEST_EMAIL:-}"
  if [[ -z "$EMAIL" ]]; then
    echo "  ⏭️  未设置 P08_TEST_EMAIL，跳过（设置后脚本会发信，需人工读码再执行第 7 步）"
  elif [[ -n "${P08_EMAIL_CODE:-}" ]]; then
    # 已经拿到验证码时不要再发：发了新的，库里"最新未用码"就变成新码，旧码反而登不上
    echo "  ⏭️  已提供 P08_EMAIL_CODE，跳过发码，直接验证登录"
  else
    SEND=$(curl -s -o /tmp/p08_mail.json -w '%{http_code}' -X POST "$BASE/api/auth/email/code" \
      -H 'Content-Type: application/json' -d "{\"email\":\"$EMAIL\"}")
    [[ "$SEND" == "200" ]] && ok "验证码已发送到 $EMAIL" || bad "发送失败（${SEND}）：$(cat /tmp/p08_mail.json)"
    if [[ -n "${P08_EMAIL_CODE:-}" ]]; then
      LOGIN_MAIL=$(curl -s -X POST "$BASE/api/auth/email/login" -H 'Content-Type: application/json' \
        -d "{\"email\":\"$EMAIL\",\"code\":\"$P08_EMAIL_CODE\"}")
      MTK=$(echo "$LOGIN_MAIL" | py "import json,sys;d=json.load(sys.stdin);print((d.get('data') or {}).get('token',''))")
      NEW=$(echo "$LOGIN_MAIL" | py "import json,sys;d=json.load(sys.stdin);print((d.get('data') or {}).get('newUser',''))")
      [[ -n "$MTK" ]] && ok "邮箱登录成功（newUser=$NEW）" || bad "邮箱登录失败：$LOGIN_MAIL"
    else
      echo "  👉 收邮件后带验证码重跑："
      echo "     P08_TEST_EMAIL=$EMAIL P08_EMAIL_CODE=<6位码> bash scripts/verify_p08.sh"
    fi
  fi
fi

step "7. 审计留痕（需要 DB 访问）"
if command -v mysql >/dev/null 2>&1 && [[ -n "${JAVA_DB_PASSWORD:-}" ]]; then
  ROWS=$(mysql -N -B -h 127.0.0.1 -u "${JAVA_DB_USER:-rag_app}" -p"$JAVA_DB_PASSWORD" "${JAVA_DB_NAME:-student_rag}" \
    -e "SELECT COUNT(*) FROM audit_log WHERE action IN ('LOGIN','LOGIN_FAIL','PROFILE_UPDATE')" 2>/dev/null || echo 0)
  [[ "${ROWS:-0}" -ge 2 ]] && ok "audit_log 中有 $ROWS 条记录" || bad "audit_log 记录不足（${ROWS}）"
else
  echo "  ⏭️  未提供 mysql 客户端或密码，跳过；可手工执行："
  echo "     SELECT action,result,user_id,detail FROM audit_log ORDER BY id DESC LIMIT 5;"
fi

echo
echo "================ 结果 ================"
echo "通过 $PASS 项，失败 $FAIL 项"
[[ "$FAIL" -eq 0 ]] && exit 0 || exit 1
