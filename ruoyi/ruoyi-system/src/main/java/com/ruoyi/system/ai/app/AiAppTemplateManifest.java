package com.ruoyi.system.ai.app;

import java.util.List;

/**
 * 模版包清单(agenthub.template.json)的规范化模型。
 *
 * <p>清单必须位于 zip 根目录;这里只保留平台认识的字段,包内多余字段忽略(向前兼容)。
 * 模版不绑定智能体:这里没有 agent 相关字段是刻意的。
 *
 * @param code          模版编码,{@code [a-z][a-z0-9-]{1,63}},创建后不可变
 * @param name          模版名称,缺省取 code
 * @param description   模版描述,可空
 * @param version       版本,形如 {@code 1.0.0}
 * @param platformFiles 平台文件/目录(智能体不得修改;创建应用时按此清单标记)
 * @param appConfigFile 运行期配置文件(创建应用时由平台写入,只读),默认 agenthub.app.json
 */
public record AiAppTemplateManifest(
        String code,
        String name,
        String description,
        String version,
        List<String> platformFiles,
        String appConfigFile)
{
}
