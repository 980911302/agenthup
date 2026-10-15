-- 首次初始化时执行:为 PostgREST 的连接角色设置密码(与 POSTGRES_PASSWORD 一致)
-- 角色本身由 supabase/postgres 镜像初始化创建,这里只补密码
\set pgpass `echo "$POSTGRES_PASSWORD"`
ALTER USER authenticator WITH PASSWORD :'pgpass';
