package com.ruoyi.system.ai.appdata;

/**
 * 建表/加列时的字段定义(受限参数,由控制面校验后生成 DDL)。
 *
 * @param name         字段名,必须匹配 {@code [a-z][a-z0-9_]{0,62}}(服务端统一加引号使用)
 * @param type         类型语义名,白名单:text/int/bigint/numeric/bool/timestamptz/jsonb/uuid/date
 * @param nullable     是否可空;false 生成 {@code not null}
 * @param defaultValue 默认值,仅支持 {@code now()}、{@code gen_random_uuid()}、数字、true/false;
 *                     其他默认值由应用侧写入时提供(不接受任意 SQL 表达式)
 */
public record AppDataColumn(String name, String type, boolean nullable, String defaultValue)
{
}
