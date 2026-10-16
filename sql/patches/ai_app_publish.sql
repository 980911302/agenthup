-- ----------------------------
-- 应用发布(ai_app_publish)
--
-- 「发布」= 把应用构建产物(app/dist)复制到发布根目录,由网关域名直接对外
-- 提供静态服务(见 docs/应用模块.md §「发布」)。本表只存发布台账:
-- 域名 → 应用 的映射(静态服务按 Host 反查本表)、发布快照与探测结论。
--
-- 域名规则:只允许「前缀」(英文小写字母/数字/连字符),平台补固定后缀,
-- 完整域名写入 domain 列;一个应用至多一个已发布域名(重新发布=覆盖或换名)。
--
-- ⚠️ 本脚本只能执行一次(除 create table if not exists 外无其他幂等保护)。
--    已有环境用本脚本;全新环境用 sql/init/19_ai_app_publish.sql。
-- ----------------------------
create table if not exists ai_app_publish (
  publish_id    bigint(20)    not null auto_increment comment '发布ID',
  app_id        bigint(20)    not null                comment '应用ID(ai_app.app_id)',
  owner_user_id bigint(20)    not null                comment '发布人(应用属主,冗余便于鉴权与配额统计)',
  domain        varchar(253)  not null                comment '完整域名,如 demo.zhanglinlin.top',
  subdomain     varchar(63)   not null                comment '域名前缀,如 demo',
  status        varchar(20)   not null default 'SUCCEEDED' comment '状态:SUCCEEDED/FAILED',
  entry_url     varchar(500)  default null            comment '对外访问地址,如 https://demo.zhanglinlin.top/',
  root_path     varchar(200)  default null            comment '发布目录(相对发布根,通常等于域名)',
  app_version   varchar(50)   default null            comment '发布时 app/version.json 的版本快照',
  file_count    int(11)       default '0'             comment '发布文件数',
  total_bytes   bigint(20)    default '0'             comment '发布文件总字节数',
  verify_status varchar(20)   default null            comment '可达性校验:OK/FAILED/SKIPPED',
  message       varchar(1000) default null            comment '失败原因或校验结论(给用户看的原话)',
  publish_time  datetime      default null            comment '最近一次发布时间',
  create_by     varchar(64)   default ''              comment '创建者',
  create_time   datetime                              comment '创建时间',
  update_by     varchar(64)   default ''              comment '更新者',
  update_time   datetime                              comment '更新时间',
  remark        varchar(500)  default null            comment '备注',
  primary key (publish_id),
  unique key uk_ai_app_publish_domain (domain),
  unique key uk_ai_app_publish_app (app_id),
  key idx_ai_app_publish_owner (owner_user_id)
) engine=innodb auto_increment=100 comment = '应用发布表(域名 → 应用映射与发布台账)';
