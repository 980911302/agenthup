-- ============================================================
-- Keycloak / OIDC 外部账号绑定表(sys_user_oauth_account)
--
-- 启用 OAUTH_LOGIN_ENABLED 时必需;此前只存在于根目录增量脚本,按 README 建的新库一开 OAuth 就会报表不存在。
-- 来源:sql/patches/oauth_keycloak.sql(本文件为其原样快照,内容保持一致;已有环境升级仍用 patches 那份)
-- ============================================================

-- Keycloak / OpenID Connect 外部账号绑定表
-- 使用 issuer + subject 作为身份唯一键，不能只以 email 作为账号绑定依据。
create table if not exists sys_user_oauth_account (
  oauth_id    bigint(20)   not null auto_increment comment '主键',
  user_id     bigint(20)   not null comment '本地用户 ID',
  provider    varchar(32)  not null comment '客户端注册名，例如 keycloak',
  issuer      varchar(255) not null comment 'OIDC issuer',
  subject     varchar(255) not null comment 'OIDC sub',
  user_name   varchar(100) default '' comment '最近一次外部用户名',
  email       varchar(255) default '' comment '最近一次外部邮箱',
  avatar      varchar(500) default '' comment '最近一次外部头像',
  create_time datetime     not null comment '创建时间',
  update_time datetime     not null comment '更新时间',
  primary key (oauth_id),
  unique key uk_sys_user_oauth_issuer_subject (issuer, subject),
  key idx_sys_user_oauth_user_id (user_id)
) engine=innodb comment='外部 OAuth/OIDC 账号绑定';
