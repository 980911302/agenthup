package com.ruoyi.system.ai.context;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.HashSet;
import java.util.Set;

/**
 * 「永不精简」的工具名单 —— 压缩层与溢出兜底层共用的唯一事实源。
 *
 * <p><b>为什么要单独一个组件</b>:两层都得认同一份名单。压缩层原文保留某个工具结果,
 * 兜底层却把它整轮丢掉,等于前一层白做 —— 模型仍会落进「以为自己加载过技能、规则却没了」。
 * 此前这份名单挂在轮内清理层上,两层都去问它;清理层删掉后名单必须自己站住,
 * 否则就会退化成各读一份配置、迟早漂移。
 *
 * <p><b>默认保住 {@code loadSkill}</b>:它返回的是技能的操作指令正文,不是可以复述大意的数据,
 * 也不是模型能自己再取一遍的东西。摘要成一句话后模型仍以为自己加载过技能,却拿不到规则 ——
 * 不是精度损失,是行为损坏。对标 OpenCode 硬编码的「skill 类工具永不 prune」。
 *
 * @author ruoyi
 */
@Component
public class ToolPreservePolicy
{
    /**
     * 逗号分隔的工具名。追加时保留 loadSkill,例如 {@code loadSkill,yourTool}。
     *
     * <p>字段默认值与 {@code @Value} 兜底保持一致:裸 {@code new} 出来的单测实例
     * 也得到生产同款名单,不会出现「单测过了、线上把技能规则摘掉了」。
     */
    @Value("${ai.chat.context.preserve-tools:loadSkill}")
    private String preserveToolsConfig = "loadSkill";

    /** 解析后的名单;配置为空时返回空集(等于不豁免任何工具)。 */
    public Set<String> preservedToolNames()
    {
        Set<String> set = new HashSet<>();
        if (preserveToolsConfig == null || preserveToolsConfig.isBlank())
        {
            return set;
        }
        for (String part : preserveToolsConfig.split(","))
        {
            String name = part.trim();
            if (!name.isEmpty())
            {
                set.add(name);
            }
        }
        return set;
    }
}
