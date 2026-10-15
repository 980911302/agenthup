-- ----------------------------
-- 1、应用模版表(ai_app_template)
--
-- 模版 = 生成应用的脚手架包(zip),不绑定智能体:智能体由应用创建流程/工具装配决定。
-- 包规范(清单字段/必需文件/大小限制/校验规则)见 docs/应用模版管理.md;
-- 包体本身落磁盘 {ruoyi.ai.app.template-root}/{templateId}/package.zip,本表只存元数据。
--
-- ⚠️ 本脚本只能执行一次(除 create table if not exists 外无其他幂等保护)。
--    已有环境用本脚本;全新环境用 sql/init/17_ai_app_template.sql。
-- ----------------------------
create table if not exists ai_app_template (
  template_id    bigint(20)      not null auto_increment    comment '模版ID',
  template_code  varchar(100)    not null                   comment '模版编码(来自包内清单,创建后不可变,唯一)',
  template_name  varchar(100)    not null                   comment '模版名称(默认取清单,可改)',
  description    varchar(500)    default null               comment '模版描述',
  version        varchar(50)     not null                   comment '版本(来自包内清单)',
  file_name      varchar(255)    not null                   comment '包原始文件名',
  file_md5       varchar(32)     not null                   comment '包 MD5',
  file_size      bigint(20)      not null                   comment '包字节数',
  manifest       text            not null                   comment '规范化后的清单 JSON(code/name/description/version/platformFiles/appConfigFile)',
  is_default     char(1)         default '0'                comment '是否默认模版(0否 1是,全表至多一个)',
  sort           int(4)          default 0                  comment '显示顺序',
  status         char(1)         default '0'                comment '状态(0正常 1停用)',
  create_by      varchar(64)     default ''                 comment '创建者',
  create_time    datetime                                   comment '创建时间',
  update_by      varchar(64)     default ''                 comment '更新者',
  update_time    datetime                                   comment '更新时间',
  remark         varchar(500)    default null               comment '备注',
  del_flag       char(1)         default '0'                comment '删除标志(0代表存在 2代表删除)',
  primary key (template_id),
  unique key uk_ai_app_template_code (template_code),
  key idx_ai_app_template_default (is_default)
) engine=innodb auto_increment=100 comment = '应用模版表(生成应用的脚手架包)';
