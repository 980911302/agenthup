#!/usr/bin/env bash
# 生成测试用的应用令牌(HS256),用于本地验证 PostgREST 授权链路。
# 用法:APP_DATA_JWT_SECRET=xxx bash mint-token.sh <role> <app_id> [user_id] [ttl_seconds]
# 示例:APP_DATA_JWT_SECRET=xxx bash mint-token.sh app_5_owner 5 1024 7200
set -euo pipefail

role="${1:?用法: mint-token.sh <role> <app_id> [user_id] [ttl_seconds]}"
app="${2:?缺少 app_id}"
sub="${3:-0}"
ttl="${4:-7200}"
secret="${APP_DATA_JWT_SECRET:?请先导出 APP_DATA_JWT_SECRET}"

b64url() { openssl base64 -A | tr '+/' '-_' | tr -d '='; }

header="$(printf '%s' '{"alg":"HS256","typ":"JWT"}' | b64url)"
now="$(date +%s)"
payload="$(printf '{"role":"%s","app":"%s","sub":"%s","iat":%d,"exp":%d}' "$role" "$app" "$sub" "$now" "$((now + ttl))" | b64url)"
signature="$(printf '%s.%s' "$header" "$payload" | openssl dgst -sha256 -hmac "$secret" -binary | b64url)"

printf '%s.%s.%s\n' "$header" "$payload" "$signature"
