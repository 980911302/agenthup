# 应用发布:网关一次性配置

把「`{前缀}.{域名后缀}` → 平台后端的已发布站点」这条链路在网关(nginx + nginxWebUI)上配好。
**只做一次**;之后每次发布只复制文件,不动 nginx、不签证书、不加解析。

- 契约与设计见 [docs/应用模块.md](../../docs/应用模块.md) §6
- 脚本 [setup.sh](setup.sh):自动做「泛解析 + 泛证书 + 泛域名站点 + 验收」,幂等
- 平台侧(建表/开关/权限点)不在本目录,见文末

## 0. 拓扑(以现网为例)

```
公网 39.101.73.180  →  10.72.121.209(阿里云 ECS:nginx + nginxWebUI 容器,host 网络)
                            └─ *.zhanglinlin.top  →  http://10.72.121.9:8280/prod-api/ai/app/site/
                                                      (平台前端 nginx → 后端 /ai/app/site/**,按 Host 反查站点)
```

## 1. 前置

| 需要 | 说明 |
|---|---|
| Cloudflare API Token | 权限 **Zone:DNS:Edit + Zone:Zone:Read**,限定该 zone。用于加泛解析 + 让 acme.sh 走 DNS-01 签泛证书 |
| nginxWebUI 管理员口令 | 并需打开「接口调用权限」(管理员管理 → 编辑 → 勾选;或 `update admin set api=1`) |
| 公网 IP / 网关 IP / 平台地址 | 如 `39.101.73.180` / `10.72.121.209` / `10.72.121.9:8280` |

```bash
NGUI_BASE=http://10.72.121.209:8888 NGUI_USER=admin NGUI_PASS='...' \
CF_TOKEN='...' DOMAIN_SUFFIX=zhanglinlin.top PUBLIC_IP=39.101.73.180 \
GATEWAY_IP=10.72.121.209 PLATFORM_HOST=10.72.121.9 PLATFORM_PORT=8280 \
bash deploy/publish-gateway/setup.sh
```

脚本会:加 `*` A 记录(DNS only)→ 建/签 `*.{后缀}` 泛证书并开自动续签 → 建/更新泛域名站点
(443 ssl + http2 + 80→443,location `/` 动态代理到 `…/prod-api/ai/app/site/`,Host 透传)→
`nginx -t` + reload → 用一个未发布域名打网关,应落到平台后端的 404 页。

## 2. 泛证书:nginxWebUI 的 3 分钟超时(重要)

nginxWebUI 的「申请」是**同步**执行 acme.sh 的,内部硬上限 **3 分钟**;从这台机器访问
`acme-v02.api.letsencrypt.org` 单次约 9 秒,整个 DNS-01 流程很容易超时,报
`命令执行超时退出`(**这不是配置错误,证书可能已经签好或差最后一步**)。

兜底做法(绕开它的超时,结果落在同一目录,后续仍由 nginxWebUI 续签):

```bash
# 1) 直接签发(HOME 必须指向 nginxWebUI 的 acme.sh 安装目录)
docker exec -e CF_Token=<TOKEN> practical_turing sh -c \
  'HOME=/home/nginxWebUI sh /home/nginxWebUI/.acme.sh/acme.sh --issue --dns dns_cf \
     -d "*.zhanglinlin.top" --keylength ec-256 --server letsencrypt --dnssleep 20'

# 2) 安装到 nginxWebUI 的证书目录,并登记「续签后自动部署 + reload」
docker exec practical_turing sh -c \
  'HOME=/home/nginxWebUI sh /home/nginxWebUI/.acme.sh/acme.sh --install-cert -d "*.zhanglinlin.top" --ecc \
     --key-file       /home/nginxWebUI/cert/wildcard.zhanglinlin.top.key \
     --fullchain-file /home/nginxWebUI/cert/wildcard.zhanglinlin.top.pem \
     --reloadcmd      "nginx -c /home/nginxWebUI/nginx.conf -s reload"'
```

然后让 nginxWebUI 的证书记录指向这两个文件(否则界面显示的路径与实际不符、续签也不会部署):

```bash
curl -H "token: <NGUI_TOKEN>" -X POST "$NGUI_BASE/api/cert/addOver" \
  --data-urlencode "id=<certId>" --data-urlencode "domain=*.zhanglinlin.top" \
  --data-urlencode "type=0" --data-urlencode "dnsType=cfToken" --data-urlencode "cfToken=<TOKEN>" \
  --data-urlencode "encryption=ECC" --data-urlencode "autoRenew=1" \
  --data-urlencode "pem=/home/nginxWebUI/cert/wildcard.zhanglinlin.top.pem" \
  --data-urlencode "key=/home/nginxWebUI/cert/wildcard.zhanglinlin.top.key"
```

要点:
- `--reloadcmd` 必须带 `-c /home/nginxWebUI/nginx.conf`(容器默认 conf 不是 nginxWebUI 那份);
- 续签是否会自动部署,看 `~/.acme.sh/*.{后缀}_ecc/*.conf` 里的 `Le_RealFullChainPath` / `Le_RealKeyPath`
  是否已登记(`Le_RealCertPath` 为空是正常的 —— `--fullchain-file` 存在 `Le_RealFullChainPath`);
- `*.zhanglinlin.top` 不覆盖根域 `zhanglinlin.top`(需要就再签一张或写成多域名),根域站点不受影响。

## 3. 已知坑(现网真实踩到过)

| 坑 | 现象 | 处理 |
|---|---|---|
| location 的 `headerHost` 是 `\` 之类的脏值 | nginxWebUI「检查配置/替换」永远失败:`proxy_set_header Host \;` 非法;但线上文件是手改过的,所以站点看起来正常 | 把该 location 的 `header_host` 改回 `$host`(本次已修,库备份见下) |
| 线上 conf 与库漂移(有人直接改 `/home/nginxWebUI/nginx.conf`) | 一旦点「替换」,手改内容被库里内容覆盖(例如手加的 `location ^~ /.well-known/acme-challenge/` 会消失) | 替换前先 `diff` 线上 conf 与 `/home/nginxWebUI/temp/nginx.conf`(check 的产物),把差异补录进库再替换 |
| nginxWebUI 里 `api=1` | 开放接口可被持有口令者调用(8888 若对公网开放要注意) | 用完可关:`sqlite3 /home/nginxWebUI/sqlite.db "update admin set api=0 where name='admin';"` |
| Cloudflare Token 会被存进 nginxWebUI 的 `cert.cf_token` | 为了让 nginxWebUI 能自动续签,这是它的机制 | 不接受就用「手动上传泛证书」模式(每次续签手动换) |
| 泛解析是 `DNS only` | 走了 Cloudflare 代理(橙云)会让源站证书/回源行为变复杂,且 Cloudflare 会用自己的证书 | 记录保持 **DNS only** |

本次操作留下的回退点(ECS 上):
```
/home/nginxWebUI/sqlite.db.bak-apppublish-20261016220839       # 开 api 开关前
/home/nginxWebUI/sqlite.db.bak-apppublish-fix-20261016221022  # 修 headerHost、补录 acme location 前
/home/nginxWebUI/acme-issue.log                                # acme.sh 签发日志
```

## 4. 平台侧(不在本目录,发布功能还有这几步)

1. 部署含发布功能的后端(应用 `sql/patches/ai_app_publish.sql`);
2. 打开开关(env 覆盖,不必改 jar 里的 yml):
   `AI_APP_PUBLISH_ENABLED=true`、`AI_APP_PUBLISH_VERIFY_BASE_URL=https://10.72.121.209`;
3. 执行 `sql/patches/ai_app_publish.sql`(建表)与 `sql/patches/ai_skill_app_builder_publish.sql`(技能流程);
4. 「智能体管理」给搭建智能体勾上 `appCreate` / `appPublish`。

验收(发布前先用未发布域名打网关,应返回平台后端的 404 页而不是 nginxWebUI 的 404):

```bash
curl -s https://<网关IP>/ -H 'Host: probe-123.zhanglinlin.top'   # 期望: "这个地址没有对应的应用站点"
```
