package com.ruoyi.system.ai.memory;

import com.ruoyi.common.core.text.Convert;
import com.ruoyi.system.service.ISysConfigService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 按 {@code ai_model.context_window} / {@code max_output_tokens} 算上下文预算(§4.7)。
 *
 * <p><b>分母为什么是 contextWindow − maxOutputTokens 而不是 contextWindow</b>:
 * contextWindow 通常是输入+输出的总额度。假设 128K 窗口、maxOutputTokens=32K,
 * 直接对 128K 取 80% = 102.4K,再加输出 32K = 134K,<b>溢出</b>。
 * 先扣掉输出预留才安全:(128K − 32K) × 0.8 = 76.8K。
 *
 * <p><b>静态方法做纯计算</b>(便于单测),{@code @Component} 实例方法包装从 {@code sys_config} 读比例
 * (比例走配置便于上线后调,见 §4.10)。{@link ISysConfigService#selectConfigByKey} 走 RuoYi 的 Redis 缓存,
 * 不会每轮打库。
 *
 * <p>本段(任务 B 第一段)只实现计算,不触发压缩;触发在第二段 {@code ContextCompactor}。
 */
@Component
public class ContextBudget {

    /**
     * 压缩触发比例默认值(历史 token 占输入预算的百分比)。
     *
     * <p><b>必须低于 {@code ai.chat.tool.soft-token-ratio}(0.75)</b>:工具预算在
     * {@code inputBudget × 0.75} 就判定 PROMPT_TOKENS 耗尽、让模型收尾
     * ({@code ToolBudget} 第 5 条软闸)。压缩线若定在它之后,工具密集的 run 会先被
     * 工具预算终止,压缩一次都轮不到 —— 等于上下文收敛整体失效。
     *
     * <p>取 60 而不是更高,是为了给压缩后的 run 留下继续跑的空间:压到 target(40%)
     * 之后还有 35% 的余量才碰到工具预算那条线。
     *
     * <p>改造前这条约束由已删除的轮内清理层隐式满足(它的线是 60% 与 6 万取小)。
     */
    private static final int DEFAULT_THRESHOLD_PCT = 60;
    /** 压缩目标比例默认值(压到这个百分比以下,避免反复触发) */
    private static final int DEFAULT_TARGET_PCT = 40;
    /**
     * {@code ai_model.context_window} 没配时的兜底窗口。
     *
     * <p>取 256K:当前主流模型的窗口最低都在这一档。兜底值定低的代价很直接 ——
     * 旧值 32768 会把 threshold 算成 2.3 万,没配 context_window 的模型每轮都在压缩,
     * 表现像「压缩坏了」。
     *
     * <p><b>但它只是兜底,不是替代</b>:真实窗口小于这个数的模型(本地小模型)若没配
     * {@code ai_model.context_window},threshold 会高到压缩永不触发,请求直接撑爆上游窗口。
     * 正确做法仍是在 ai_model 表里把每个模型的窗口配准。
     */
    private static final int DEFAULT_WINDOW = 262144;

    @Autowired
    private ISysConfigService configService;

    /**
     * 字段默认值与 @Value 兜底保持一致(本项目既有约定,见 ToolPreservePolicy)。
     *
     * <p><b>这根线此前是断的</b>:本字段注入后全仓没有任何读取点,实际兜底一直是
     * {@link #DEFAULT_WINDOW} 静态常量 —— 改 yml 的 {@code ai.chat.default-context-window}
     * 不起任何作用。现由 {@link #resolveWindow} 在实例入口接上。
     */
    @Value("${ai.chat.default-context-window:262144}")
    private int defaultWindow = DEFAULT_WINDOW;

    /**
     * 触发压缩的 token 绝对上限,与比例线取小。{@code <=0} 关闭。
     *
     * <p><b>纯比例制在超大窗口模型上等于不设防</b>:1M 窗口、maxOutput 12.8 万的模型
     * inputBudget 是 87.2 万,60% 就是 52.3 万 —— 那之前每一轮都在重发五十多万 token 的
     * prompt。窗口是「能装多少」不是「该装多少」,计费按每次调用的 prompt 走,与窗口无关。
     *
     * <p>取 20 万:够一个写代码的会话用(对标 Claude Code 约 16 万的实践),又不至于让
     * 大窗口模型把每轮成本推到五十万以上。注意这个机制与被删掉的
     * {@code ai.chat.context.clean.trigger-max-tokens} 同源 —— 那个值的毛病是 6 万太低
     * (读五六个文件就到线),不是「不该有绝对上限」。
     */
    @Value("${ai.chat.context.compact.trigger-max-tokens:200000}")
    private int triggerMaxTokens = 200000;

    /** 输入可用预算 = 总窗口 − 输出预留(防御:不低于窗口一半)。 */
    public int inputBudget(Integer window, Integer maxOutput) {
        return inputBudget(resolveWindow(window), maxOutput,
                pct("ai.context.compactThreshold", DEFAULT_THRESHOLD_PCT),
                pct("ai.context.compactTarget", DEFAULT_TARGET_PCT));
    }

    /** 超过即触发压缩(比例线与绝对上限取小)。 */
    public int threshold(Integer window, Integer maxOutput) {
        return threshold(resolveWindow(window), maxOutput,
                pct("ai.context.compactThreshold", DEFAULT_THRESHOLD_PCT),
                pct("ai.context.compactTarget", DEFAULT_TARGET_PCT),
                triggerMaxTokens);
    }

    /** 压缩后要降到这条线以下。 */
    public int target(Integer window, Integer maxOutput) {
        return target(resolveWindow(window), maxOutput,
                pct("ai.context.compactThreshold", DEFAULT_THRESHOLD_PCT),
                pct("ai.context.compactTarget", DEFAULT_TARGET_PCT),
                triggerMaxTokens);
    }

    /**
     * null 窗口换成配置的兜底值。
     *
     * <p>静态计算方法要保持纯函数(单测直接调),所以在实例入口这一层解析配置 ——
     * 这也是把 {@link #defaultWindow} 这根断线接回来的地方。配置非正数时退回常量,
     * 不让一个写错的 yml 把 inputBudget 算成 0(那会让每轮都判定超线)。
     */
    private Integer resolveWindow(Integer window) {
        if (window != null) {
            return window;
        }
        return defaultWindow > 0 ? defaultWindow : DEFAULT_WINDOW;
    }

    /**
     * 已知输入预算时的触发线 —— 工具循环内压缩用。
     *
     * <p>{@code AgentToolLoopSpec} 只带算好的 {@code inputBudget},拿不到 contextWindow 与
     * maxOutputTokens。而 {@link #threshold(Integer, Integer)} 本身就是
     * {@code inputBudget × pct}，这里直接吃预算，口径与轮开始前那条线完全一致。
     */
    public int thresholdOf(int inputBudget) {
        int byRatio = inputBudget
                * clamp(pct("ai.context.compactThreshold", DEFAULT_THRESHOLD_PCT)) / 100;
        return triggerMaxTokens > 0 ? Math.min(byRatio, triggerMaxTokens) : byRatio;
    }

    /** 已知输入预算时的压缩目标线,口径同 {@link #target(Integer, Integer)}。 */
    public int targetOf(int inputBudget) {
        return scaleTarget(thresholdOf(inputBudget),
                pct("ai.context.compactThreshold", DEFAULT_THRESHOLD_PCT),
                pct("ai.context.compactTarget", DEFAULT_TARGET_PCT));
    }

    /**
     * 纯计算:输入预算。{@code thresholdPct}/{@code targetPct} 在 inputBudget 路径不使用,
     * 仅为与 {@link #threshold}/{@link #target} 保持一致的方法签名而保留。
     */
    static int inputBudget(Integer window, Integer maxOutput, int thresholdPct, int targetPct) {
        int w = window != null ? window : DEFAULT_WINDOW;
        int reserved = maxOutput != null ? maxOutput : w / 8;
        return Math.max(w - reserved, w / 2);
    }

    /** 不限绝对上限的纯比例计算(单测直接调;实例入口一律走下面的 5 参版)。 */
    static int threshold(Integer window, Integer maxOutput, int thresholdPct, int targetPct) {
        return threshold(window, maxOutput, thresholdPct, targetPct, 0);
    }

    static int threshold(Integer window, Integer maxOutput, int thresholdPct, int targetPct,
                         int maxTokens) {
        int byRatio = inputBudget(window, maxOutput, thresholdPct, targetPct)
                * clamp(thresholdPct) / 100;
        return maxTokens > 0 ? Math.min(byRatio, maxTokens) : byRatio;
    }

    static int target(Integer window, Integer maxOutput, int thresholdPct, int targetPct) {
        return target(window, maxOutput, thresholdPct, targetPct, 0);
    }

    /**
     * 目标线按触发线<b>等比</b>缩放,而不是独立地算 {@code inputBudget × targetPct}。
     *
     * <p>绝对上限生效时两者必须一起下来:threshold 被压到 20 万、target 仍是
     * {@code inputBudget × 40%}(大窗口模型可达 34 万)的话,target 比 threshold 还高 ——
     * 压缩边界永远满足不了,{@code findBoundary} 每轮都压到只剩最后一轮却仍判定超线,
     * 变成每轮都在花钱压缩。比例线生效时本式与旧式数学等价。
     */
    static int target(Integer window, Integer maxOutput, int thresholdPct, int targetPct,
                      int maxTokens) {
        return scaleTarget(threshold(window, maxOutput, thresholdPct, targetPct, maxTokens),
                thresholdPct, targetPct);
    }

    private static int scaleTarget(int threshold, int thresholdPct, int targetPct) {
        return (int) ((long) threshold * clamp(targetPct) / clamp(thresholdPct));
    }

    /** 参数越界兜回默认 80:0/100/负数都会让压缩失效或频繁触发,不能让配置错误把对话搞崩。 */
    private static int clamp(int pct) {
        return (pct > 0 && pct < 100) ? pct : DEFAULT_THRESHOLD_PCT;
    }

    private int pct(String key, int fallback) {
        int v = Convert.toInt(configService.selectConfigByKey(key), fallback);
        return (v > 0 && v < 100) ? v : fallback;
    }
}
