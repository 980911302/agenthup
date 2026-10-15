# 应用数据层(自托管 Supabase 精简栈)

给平台生成的应用提供数据读写能力的自托管数据层。只使用 **Postgres(supabase/postgres 镜像)+ PostgREST** 两个组件:

- **认证**:不使用 GoTrue。应用令牌由 AgentHub 后端用共享密钥(HS256)签发,PostgREST 校验后按 `role` claim 切换数据库角色。
- **隔离**:每个应用一个 schema + 一个角色(`app_<id>` / `app_<id>_owner`),客户端通过 `Accept-Profile` / `Content-Profile` 头选择。
- **动态建表**:DDL 由平台后端执行;镜像自带事件触发器会让 PostgREST 自动刷新 schema 缓存。

设计细节见 [docs/应用数据层设计.md](../../docs/应用数据层设计.md)。

## 1. 启动

```bash
cd deploy/supabase
cp .env.example .env
# 编辑 .env:POSTGRES_PASSWORD 与 APP_DATA_JWT_SECRET 用 `openssl rand -hex 24` 生成,两者都改
docker compose up -d
docker compose ps
```

首次启动(空数据卷)时会自动执行 `init/` 下两个脚本:设置 `authenticator` 角色密码、创建平台级对象(`postgrest.pre_config()`、`app_utils.jwt()`)。

> Apple Silicon 若拉取不到 arm64 镜像,Docker Desktop 会以 amd64 模拟运行,属预期现象。

## 2. 初始化与验证(手工示例)

正式供给由后端完成(见设计文档 §6),手工验证按下面步骤:

```bash
# 1) 建一个应用数据空间(schema + 角色 + 授权 + 表)
docker compose exec -T db psql -U postgres -d postgres <<'SQL'
create schema app_5;
create role app_5_owner nologin;

grant usage on schema app_5 to app_5_owner;
grant all on all tables in schema app_5 to app_5_owner;
grant all on all sequences in schema app_5 to app_5_owner;
alter default privileges for role postgres in schema app_5 grant all on tables to app_5_owner;
alter default privileges for role postgres in schema app_5 grant all on sequences to app_5_owner;
grant app_5_owner to authenticator;

create table app_5.notes (
  id bigint generated always as identity primary key,
  content text not null,
  created_at timestamptz not null default now()
);

notify pgrst, 'reload config';
notify pgrst, 'reload schema';
SQL

# 2) 签发一个测试令牌(脚本内使用同一个 APP_DATA_JWT_SECRET)
export APP_DATA_JWT_SECRET='与 .env 中一致'
TOKEN="$(bash mint-token.sh app_5_owner 5 1024)"

# 3) 读:Accept-Profile 选 schema
curl -s http://127.0.0.1:3100/notes \
  -H "Authorization: Bearer $TOKEN" -H "Accept-Profile: app_5"

# 4) 写:Content-Profile 选 schema,Prefer 拿回写入结果
curl -s -X POST http://127.0.0.1:3100/notes \
  -H "Authorization: Bearer $TOKEN" \
  -H "Content-Profile: app_5" \
  -H "Content-Type: application/json" \
  -H "Prefer: return=representation" \
  -d '{"content":"hello"}'
```

隔离验证:再建一个 `app_6`,用 `app_5` 的令牌请求 `Accept-Profile: app_6` 应返回权限错误(`42501`)——安全边界是 schema 授权,不是请求头。

## 3. 接入

**nginx(平台前端同源反代)**:

```nginx
location /app-data/ {
    proxy_pass http://127.0.0.1:3100/;
    proxy_set_header Host $host;
    proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
}
```

**后端 / 运维连接 Postgres**:

- 本机:`postgres://postgres:<POSTGRES_PASSWORD>@127.0.0.1:5433/postgres`
- 若后端跑在容器里:把两边加入同一 docker network(在 compose 中声明 `networks` + `external: true`),或使用 `host.docker.internal`(Linux 需 `extra_hosts: ["host.docker.internal:host-gateway"]`)。

## 4. 备份与恢复

```bash
# 备份:全库(含所有 app schema)+ 配置卷
docker compose exec -T db pg_dump -U postgres -d postgres -Fc > "app-data-$(date +%F).dump"

# 恢复
cat app-data-2026-10-13.dump | docker compose exec -T db pg_restore -U postgres -d postgres --clean --if-exists

# 恢复后让 PostgREST 重新加载
docker compose restart rest
```

注意:`db-config` 卷保存 pgsodium/vault 的解密密钥,卷级备份时要一并保留,否则相关加密数据不可恢复。

## 5. 升级

1. 改 `docker-compose.yml` 中镜像 tag(参考上游 `docker/versions.md` 的配套版本)。
2. 先备份,再 `docker compose pull && docker compose up -d`。
3. 检查 `docker compose ps` 与 `curl -s -o /dev/null -w '%{http_code}\n' http://127.0.0.1:3100/`。

## 6. 排查

| 现象 | 原因 / 处理 |
| --- | --- |
| 401 Invalid JWT | 令牌与 `APP_DATA_JWT_SECRET` 不一致,或已过期;确认签发端与堆栈同一密钥 |
| `PGRST106` schema 不存在于列表 | 新 schema 未被暴露:执行 `notify pgrst, 'reload config'; notify pgrst, 'reload schema';` |
| 只暴露 public,`app_*` 全报 `PGRST106` | `PGRST_DB_PRE_CONFIG` 未生效:确认 compose 里该变量存在(rest 容器重建后生效),且 `authenticator` 有 `postgrest` schema 的 USAGE |
| `42501` 权限不足 | 角色缺少 schema `USAGE` 或表授权;检查供给 SQL 是否完整执行 |
| 新表查不到 | schema 缓存未刷新;镜像触发器通常已处理,必要时手动 `notify pgrst, 'reload schema';` |
| PostgREST 起不来 | `docker compose logs rest`;常见为连接串密码不匹配或 db 未就绪 |
