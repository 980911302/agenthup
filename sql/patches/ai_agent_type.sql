-- 智能体用途标记 agent_type（MySQL 5.7+，幂等）
--
-- normal       普通智能体（默认，进入聊天选单/子智能体候选等所有常规入口）
-- app_builder  应用搭建：在应用项目会话里改代码
-- app_runtime  应用内助手：应用页面里的助手，**内部用途**
--
-- ⚠️ app_runtime 绝不能出现在用户的智能体选单、子智能体候选、给模型看的
--    listAvailableAgents 里。加完这一列后必须同步下列排除点（见各文件注释）：
--      AiAgentMapper.xml selectAiAgentList / selectChildAgentsByAgentId
--      AgentContextFactory.resolveSubAgents
--      AgentMetaTools.listAvailableAgents
--      AiAgentController /options 与详情
--    但 selectAiAgentById **必须保持不过滤** —— 装配缓存靠它取行，
--    一旦过滤，应用内助手装配时直接抛「智能体不存在」。
--
-- 历史数据一律 normal；app_runtime 只由「新建应用」流程写入，不手工造。
set @agent_type_ddl = (
  select if(
    exists(
      select 1 from information_schema.columns
       where table_schema = database()
         and table_name = 'ai_agent'
         and column_name = 'agent_type'
    ),
    'select 1',
    'alter table ai_agent add column agent_type varchar(20) not null default ''normal'' comment ''用途(normal普通 app_builder应用搭建 app_runtime应用内助手)'' after is_public'
  )
);
prepare agent_type_stmt from @agent_type_ddl;
execute agent_type_stmt;
deallocate prepare agent_type_stmt;

update ai_agent
   set agent_type = 'normal'
 where agent_type is null or agent_type = '';
