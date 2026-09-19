# SQL 脚本目录

| 路径 | 用途 |
| --- | --- |
| `init/` | 全新环境初始化脚本(历史增量已合并进 CREATE TABLE),按 [init/README.md](init/README.md) 的顺序执行 |
| `patches/` | 历史增量与补丁脚本(ALTER / 数据修复 / 运维清理),供已有环境升级使用,分组清单见 [patches/README.md](patches/README.md) |
| `ry_20260417.sql` / `quartz.sql` | RuoYi 原生基础表(用户/角色/权限、Quartz 调度表),建库时最先执行 |

新增表结构变更时:建新表/加菜单的脚本并入 `init/` 并更新其清单;仅针对已有环境的补丁放 `patches/`。
