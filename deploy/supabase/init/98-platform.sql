-- 应用数据层平台级对象(幂等)
-- 首次初始化由镜像执行;存量库可手动执行:
--   docker compose exec -T db psql -U postgres -d postgres < init/98-platform.sql

-- 1) 动态暴露 app_* schema
--    PostgREST 在加载配置前调用该函数计算 db-schemas;
--    新增应用后需执行 NOTIFY pgrst, 'reload config'; NOTIFY pgrst, 'reload schema';
create schema if not exists postgrest;

create or replace function postgrest.pre_config()
returns void as $$
  select set_config(
    'pgrst.db_schemas',
    coalesce(string_agg(nspname, ','), 'public'),
    true
  )
  from pg_namespace
  where nspname ~ '^app_[0-9]+$';
$$ language sql;

-- PostgREST 以 authenticator 角色调用该函数,需要 schema USAGE 与函数 EXECUTE
grant usage on schema postgrest to authenticator;
grant execute on function postgrest.pre_config() to authenticator;

-- 2) 令牌 claims 读取助手,供应用 schema 里的 RLS 策略/函数使用
--    app_utils 不在 db-schemas 中,不会暴露为 REST 端点
create schema if not exists app_utils;

create or replace function app_utils.jwt()
returns jsonb as $$
  select coalesce(nullif(current_setting('request.jwt.claims', true), ''), '{}')::jsonb
$$ language sql stable;

grant usage on schema app_utils to public;
grant execute on function app_utils.jwt() to public;
