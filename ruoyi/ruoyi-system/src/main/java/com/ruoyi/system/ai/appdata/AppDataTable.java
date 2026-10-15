package com.ruoyi.system.ai.appdata;

import java.util.List;

/**
 * 应用数据表的结构信息(来自 information_schema,供控制面列表/排查与智能体查看)。
 *
 * @param name    表名
 * @param columns 列信息,按定义顺序
 */
public record AppDataTable(String name, List<AppDataTableColumn> columns)
{
    /**
     * @param name         列名
     * @param type         Postgres 类型名(如 text/timestamp with time zone)
     * @param nullable     是否可空
     * @param defaultValue 数据库侧默认值表达式(可能为 null)
     */
    public record AppDataTableColumn(String name, String type, boolean nullable, String defaultValue)
    {
    }
}
