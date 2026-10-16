#!/usr/bin/env bash
#
# 应用发布用的一次性网关配置:泛域名 DNS 记录 + 泛域名证书 + 泛域名站点。
#
# 背景见 docs/应用模块.md §6.4:发布本身只复制文件,网关侧只需一次性配好
# 「*.{域名后缀} → 平台后端 /ai/app/site/」这一条链路,之后每次发布不再动 nginx。
#
# 用法(凭据只从环境变量读,不要写进仓库):
#   NGUI_BASE=http://10.72.121.209:8888 \
#   NGUI_USER=admin NGUI_PASS='...' \
#   CF_TOKEN='...' DOMAIN_SUFFIX=zhanglinlin.top PUBLIC_IP=39.101.73.180 \
#   GATEWAY_IP=10.72.121.209 PLATFORM_HOST=10.72.121.9 PLATFORM_PORT=8280 \
#   bash deploy/publish-gateway/setup.sh
#
# 幂等:重复执行只补缺失的步骤(解析/证书/站点各自先查后建)。
# 前置:nginxWebUI 里给该管理员打开「接口调用权限」(管理员管理 → 编辑)。
#
set -uo pipefail

NGUI_BASE=${NGUI_BASE:?需要 nginxWebUI 地址,如 http://10.72.121.209:8888}
NGUI_USER=${NGUI_USER:?需要 nginxWebUI 管理员用户名}
NGUI_PASS=${NGUI_PASS:?需要 nginxWebUI 管理员口令}
CF_TOKEN=${CF_TOKEN:?需要 Cloudflare API Token(Zone:DNS:Edit + Zone:Zone:Read)}
DOMAIN_SUFFIX=${DOMAIN_SUFFIX:?需要域名后缀,如 zhanglinlin.top}
PUBLIC_IP=${PUBLIC_IP:?需要公网 IP(DNS 记录指向),如 39.101.73.180}
GATEWAY_IP=${GATEWAY_IP:?需要网关 IP(验收探测用),如 10.72.121.209}
PLATFORM_HOST=${PLATFORM_HOST:-10.72.121.9}
PLATFORM_PORT=${PLATFORM_PORT:-8280}
SITE_PATH=${SITE_PATH:-/prod-api/ai/app/site/}
WILDCARD="*.${DOMAIN_SUFFIX}"
PROXY_TARGET="http://${PLATFORM_HOST}:${PLATFORM_PORT}${SITE_PATH}"

say() { printf '\n\033[1m== %s\033[0m\n' "$1"; }
fail() { printf '\033[31m✗ %s\033[0m\n' "$1" >&2; exit 1; }

# 从 stdin 的 JSON 里取一个下标路径(如 ['obj']['token']);取不到就输出空串,不报错
jget() {
  python3 -c '
import json, sys
try:
    d = json.load(sys.stdin)
    v = eval("d" + sys.argv[1])
    print("" if v is None else v)
except Exception:
    print("")
' "$1"
}
# 布尔判断(供 `cmd | jtrue "['success']"` 用)
jtrue() { [ "$(jget "$1")" = "True" ]; }

command -v curl >/dev/null 2>&1 || fail "需要 curl"
command -v python3 >/dev/null 2>&1 || fail "需要 python3(解析 JSON)"

# ---------------------------------------------------------------- 1. DNS 泛解析
say "1/5 Cloudflare 泛解析 ${WILDCARD} → ${PUBLIC_IP}(DNS only)"
zone_id=$(curl -sS -H "Authorization: Bearer ${CF_TOKEN}" \
  "https://api.cloudflare.com/client/v4/zones?name=${DOMAIN_SUFFIX}" | jget "['result'][0]['id']")
[ -n "$zone_id" ] || fail "Cloudflare 里找不到 zone ${DOMAIN_SUFFIX}(Token 需要 Zone:Zone:Read)"
echo "zone_id=${zone_id}"

rec_id=$(curl -sS -H "Authorization: Bearer ${CF_TOKEN}" \
  "https://api.cloudflare.com/client/v4/zones/${zone_id}/dns_records?type=A&name=${WILDCARD}" \
  | jget "['result'][0]['id']")
if [ -n "$rec_id" ]; then
  echo "A 记录已存在(id=${rec_id}),改为指向 ${PUBLIC_IP}"
  curl -sS -X PUT -H "Authorization: Bearer ${CF_TOKEN}" -H 'Content-Type: application/json' \
    "https://api.cloudflare.com/client/v4/zones/${zone_id}/dns_records/${rec_id}" \
    --data "{\"type\":\"A\",\"name\":\"*\",\"content\":\"${PUBLIC_IP}\",\"proxied\":false,\"ttl\":1}" \
    | jtrue "['success']" || fail "更新 A 记录失败(Token 需要 Zone:DNS:Edit)"
else
  echo "新建 A 记录"
  curl -sS -X POST -H "Authorization: Bearer ${CF_TOKEN}" -H 'Content-Type: application/json' \
    "https://api.cloudflare.com/client/v4/zones/${zone_id}/dns_records" \
    --data "{\"type\":\"A\",\"name\":\"*\",\"content\":\"${PUBLIC_IP}\",\"proxied\":false,\"ttl\":1}" \
    | jtrue "['success']" || fail "新建 A 记录失败(Token 需要 Zone:DNS:Edit)"
fi

# ------------------------------------------------------- 2. nginxWebUI 接口凭据
say "2/5 取 nginxWebUI 接口 token(要求已开「接口调用权限」)"
login=$(curl -sS -X POST "${NGUI_BASE}/token/getToken" \
  --data-urlencode "name=${NGUI_USER}" --data-urlencode "pass=${NGUI_PASS}")
token=$(printf '%s' "$login" | jget "['obj']['token']")
if [ -z "$token" ]; then
  printf '%s\n' "$login" | head -3
  fail "取 token 失败:核对用户名口令,以及「管理员管理 → 编辑 → 接口调用权限」是否已打开"
fi
echo "token 已获取(24 小时有效)"
ngui() { curl -sS -H "token: ${token}" "$@"; }

# ------------------------------------------------------------ 3. 泛域名证书
say "3/5 泛域名证书 ${WILDCARD}(DNS 方式 / Cloudflare)"
# 判据只看「nginxWebUI 的证书记录」:pem/key 非空 + endTime 未过期。
# 不要去 test -s 那个路径 —— 路径在网关容器里,跑脚本的机器上当然不存在,
# 拿本地文件存在性当判据会导致每次重跑都去重签(acme.sh 会回 Domains not changed 而失败)。
read_cert() {
  local page
  page=$(ngui "${NGUI_BASE}/api/cert/getPage?current=1&limit=100&keywords=${WILDCARD}")
  cert_id=$(printf '%s' "$page" | jget "['obj']['records'][0]['id']")
  cert_pem=$(printf '%s' "$page" | jget "['obj']['records'][0]['pem']")
  cert_key=$(printf '%s' "$page" | jget "['obj']['records'][0]['key']")
  cert_end=$(printf '%s' "$page" | jget "['obj']['records'][0]['endTime']")
}
cert_usable() {
  [ -n "$cert_pem" ] && [ -n "$cert_key" ] && [ -n "$cert_end" ] \
    && [ "$cert_end" -gt "$(python3 -c 'import time;print(int(time.time()*1000))')" ] 2>/dev/null
}
expire_text() {
  python3 -c 'import datetime,sys
try: print(datetime.datetime.fromtimestamp(int(sys.argv[1])/1000).strftime("%Y-%m-%d"))
except Exception: print("未知")' "$1"
}

cert_id=""; cert_pem=""; cert_key=""; cert_end=""
read_cert
if cert_usable; then
  echo "已有可用证书(到期 $(expire_text "$cert_end")):${cert_pem}"
else
  if [ -z "$cert_id" ]; then
    echo "新建证书记录(DNS 申请 / Cloudflare Token / ECC)"
    ngui -X POST "${NGUI_BASE}/api/cert/addOver" \
      --data-urlencode "domain=${WILDCARD}" \
      --data-urlencode "type=0" \
      --data-urlencode "dnsType=cfToken" \
      --data-urlencode "cfToken=${CF_TOKEN}" \
      --data-urlencode "encryption=ECC" \
      --data-urlencode "autoRenew=1" | jtrue "['success']" || fail "新增证书记录失败"
    read_cert
    [ -n "$cert_id" ] || fail "新增后仍查不到证书记录"
  fi
  echo "申请中(acme.sh + Cloudflare DNS,一般 10~60 秒)…"
  applied=$(ngui -X POST "${NGUI_BASE}/api/cert/apply" \
    --data-urlencode "id=${cert_id}" --data-urlencode "type=issue")
  if ! printf '%s' "$applied" | jtrue "['success']"; then
    # 常见且无害的一种:acme.sh 说「Domains not changed / 加 --force」——
    # 意思是这张证书还在有效期内,不需要重签。此时只要记录里已有可用证书就继续。
    read_cert
    if cert_usable; then
      echo "⚠ 申请接口报错,但记录里已有可用证书(到期 $(expire_text "$cert_end")),继续使用它"
    else
      printf '%s' "$applied" | head -c 1000; echo
      fail "证书申请失败(上面的 acme.sh 输出里有原因)"
    fi
  else
    ngui -X POST "${NGUI_BASE}/api/cert/setAutoRenew" \
      --data-urlencode "id=${cert_id}" --data-urlencode "autoRenew=1" >/dev/null
    read_cert
    echo "已签发并开启自动续签(到期 $(expire_text "$cert_end"))"
  fi
fi
[ -n "$cert_pem" ] && [ -n "$cert_key" ] || fail "证书 pem/key 为空,申请未成功"
echo "证书:${cert_pem}"
echo "私钥:${cert_key}"

# ------------------------------------------------------------ 4. 泛域名站点
say "4/5 泛域名站点 ${WILDCARD} → ${PROXY_TARGET}(Host 透传)"
find_server() {
  ngui "${NGUI_BASE}/api/server/getPage?current=1&limit=200&keywords=${DOMAIN_SUFFIX}" | python3 -c '
import json, sys
d = json.load(sys.stdin)
rows = (d.get("obj") or {}).get("records") or []
print(next((r["id"] for r in rows if r.get("serverName") == sys.argv[1]), ""))
' "$WILDCARD"
}
server_id=$(find_server)

payload=(
  --data-urlencode "serverName=${WILDCARD}"
  --data-urlencode "listen=443"
  --data-urlencode "ssl=1"
  --data-urlencode "pem=${cert_pem}"
  --data-urlencode "key=${cert_key}"
  --data-urlencode "rewrite=1"
  --data-urlencode "rewriteListen=80"
  --data-urlencode "http2=2"
  --data-urlencode "protocols=TLSv1 TLSv1.1 TLSv1.2 TLSv1.3"
  --data-urlencode "ipv6=0"
  --data-urlencode "def=0"
  --data-urlencode "enable=true"
  --data-urlencode "descr=AgentHub 应用发布(${WILDCARD})"
)
if [ -n "$server_id" ]; then
  echo "更新已有站点 id=${server_id}"
  payload+=(--data-urlencode "id=${server_id}")
else
  echo "新建站点"
fi
saved=$(ngui -X POST "${NGUI_BASE}/api/server/insertOrUpdate" "${payload[@]}")
printf '%s' "$saved" | jtrue "['success']" || { printf '%s' "$saved" | head -c 500; fail "站点保存失败"; }
[ -n "$server_id" ] || server_id=$(printf '%s' "$saved" | jget "['obj']['id']")
[ -n "$server_id" ] || server_id=$(find_server)
[ -n "$server_id" ] || fail "拿不到站点 id"
echo "server_id=${server_id}"

find_location() {
  ngui "${NGUI_BASE}/api/server/getLocationByServerId?serverId=${server_id}" | python3 -c '
import json, sys
d = json.load(sys.stdin)
rows = d.get("obj") or []
print(next((r["id"] for r in rows if r.get("path") == "/"), ""))
'
}
loc_id=$(find_location)
loc_payload=(
  --data-urlencode "serverId=${server_id}"
  --data-urlencode "path=/"
  --data-urlencode "type=0"
  --data-urlencode "value=${PROXY_TARGET}"
  --data-urlencode "header=1"
  --data-urlencode 'headerHost=$host'
  --data-urlencode "websocket=0"
  --data-urlencode "cros=0"
  --data-urlencode "enable=1"
  --data-urlencode "descr=AgentHub 已发布应用(平台按 Host 反查站点)"
)
if [ -n "$loc_id" ]; then
  echo "更新已有 location id=${loc_id}"
  loc_payload+=(--data-urlencode "id=${loc_id}")
else
  echo "新建 location /"
fi
ngui -X POST "${NGUI_BASE}/api/server/insertOrUpdateLocation" "${loc_payload[@]}" \
  | jtrue "['success']" || fail "location 保存失败"

say "生效:nginx 配置效验 + 重载"
ngui -X POST "${NGUI_BASE}/api/nginx/check" | jtrue "['success']" \
  || fail "nginx 配置效验失败(去 nginxWebUI「配置文件」页看错误)"
ngui -X POST "${NGUI_BASE}/api/nginx/reload" | jtrue "['success']" || fail "nginx 重载失败"

# ------------------------------------------------------------ 5. 验收
say "5/5 验收:打网关 IP + 一个未发布域名(应落到平台后端的 404 页 = 链路已通)"
probe="probe-$(date +%s).${DOMAIN_SUFFIX}"
body=$(curl -sk -m 8 "https://${GATEWAY_IP}/" -H "Host: ${probe}" || true)
if printf '%s' "$body" | grep -q "没有对应的应用站点"; then
  echo "✓ 网关 → 平台后端 → 站点解析 链路已通(${probe} 未发布,所以是 404 属正常)"
else
  printf '%s\n' "$body" | head -c 300; echo
  echo "⚠ 没拿到平台后端的 404 页:查 ${PROXY_TARGET} 是否可达、平台前端 nginx 是否代理 /prod-api/"
fi

cat <<EOF

网关侧完成。注意第 5 步的判据:要看到「这个地址没有对应的应用站点」才算链路打通 ——
若看到平台后端的 401(认证失败)或 nginxWebUI 的默认 404,说明**平台还没部署含发布功能的版本**,
先完成下面两件再回来看:
  1. 部署后端(含 ai_app_publish 表与 /ai/app/site/** 匿名路由):
     SQL 见 sql/patches/ai_app_publish.sql;开关默认已开,可用 AI_APP_PUBLISH_* 覆盖
  2. 「智能体管理」给搭建智能体勾上 appCreate / appPublish
然后:「我的应用」→ 发布 → 填前缀(如 demo)→ 打开 https://demo.${DOMAIN_SUFFIX}/
EOF
