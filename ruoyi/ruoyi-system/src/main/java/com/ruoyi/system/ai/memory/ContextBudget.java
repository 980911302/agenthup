package com.ruoyi.system.ai.memory;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 按 {@code ai_model.context_window} / {@code max_output_tokens} 算上下文预算。
 *
 * <p><b>分母为什么是 contextWindow − maxOutputTokens 而不是 contextWindow</b>:
 * contextWindow 通常是输入+输出的总额度。假设 128K 窗口、maxOutputTokens=32K,
 * 直接对 128K 取线再加输出 32K 就<b>溢出</b>了。先扣掉输出预留才安全。
 *
 * <p><b>绝对预留式,不是比例制</b>(2026-10-18 改,对标 pi 的 {@code shouldCompact}):
 * pi 判定的是 {@code contextTokens > contextWindow − reserveTokens},压缩后保留最近
 * {@code keepRecentTokens} 的完整历史 —— 两个都是绝对值,不随窗口缩放。
 * 比例制在超大窗口上会把触发线推到荒谬的绝对值(1M 窗口 × 60% = 52 万),而
 * 「该留多少上下文才够模型继续工作」与窗口多大无关,是个绝对量。
 *
 * <p><b>触发线与压缩幅度是一对,不能单看其中一个</b>:pi 敢在 ~98% 触发,是因为它压得狠
 * (压完只剩 2 万 token 的近期历史 + 一份摘要),一次释放几乎整个窗口。比例制那套
 * 「60% 触发、压到 40%」每次只腾出 20%,很快又涨回去,压缩调用频繁得多 —— 每次都要花
 * 一次 LLM 的钱。要减少压缩次数就压低 {@code keep-recent-tokens},不是抬高触发线。
 *
 * <p><b>代价要清楚</b>:触发线贴近预算上限意味着压缩介入前每轮重发的 prompt 很大
 * (deepseek 的 inputBudget 87.2 万,触发线 85.6 万),而且压缩失败时留给
 * {@code ContextOverflowGuard} 的余地只有 reserveTokens 这点。pi 是个人 CLI
 * (自己付钱、实时可见、随时 Ctrl+C),平台场景下这是用成本换上下文完整性的取舍。
 *
 * <p><b>配套约束</b>:触发线必须低于 {@code ai.chat.tool.soft-token-ratio × inputBudget},
 * 否则工具预算先判 PROMPT_TOKENS 耗尽、让模型收尾,压缩一次都轮不到。绝对预留式把触发线
 * 推到 ~98%,所以那两个比例必须跟着提到 0.99 / 0.995。{@code ContextBudgetTest} 钉住这条。
 */
@Component
public class ContextBudget {

    /**
     * {@code ai_model.context_window} 没配时的兜底窗口。
     *
     * <p>取 256K:当前主流模型的窗口最低都在这一档。<b>但它只是兜底,不是替代</b> ——
     * 真实窗口小于这个数的模型(本地小模型)若没配 {@code ai_model.context_window},
     * 触发线会高到压缩永不触发,请求直接撑爆上游窗口。正确做法仍是把 ai_model 表配准。
     */
    private static final int DEFAULT_WINDOW = 262144;

    /** pi 的 {@code reserveTokens} 默认值。 */
    private static final int DEFAULT_RESERVE_TOKENS = 16384;

    /** pi 的 {@code keepRecentTokens} 默认值。 */
    private static final int DEFAULT_KEEP_RECENT_TOKENS = 20000;

    /**
     * 字段默认值与 @Value 兜底保持一致(本项目既有约定,见 ToolPreservePolicy)。
     *
     * <p>这根线此前是断的:本字段注入后全仓没有读取点,实际兜底一直是
     * {@link #DEFAULT_WINDOW} —— 改 yml 不起作用。现由 {@link #resolveWindow} 接上。
     */
    @Value("${ai.chat.default-context-window:262144}")
    private int defaultWindow = DEFAULT_WINDOW;

    /**
     * 预算上限之上留给输出与估算误差的量,触发线 = {@code inputBudget − 这个数}。
     *
     * <p>语义同 pi 的 {@code reserveTokens}。注意本项目的 inputBudget <b>已经</b>扣过
     * {@code max_output_tokens},所以这里留的是摘要本身与 token 估算误差的余量,
     * 不是第二次输出预留。
     */
    @Value("${ai.chat.context.compact.reserve-tokens:16384}")
    private int reserveTokens = DEFAULT_RESERVE_TOKENS;

    /**
     * 压缩后保留的近期历史量,语义同 pi 的 {@code keepRecentTokens}。
     *
     * <p>绝对值、不随窗口缩放:2 万 token 够模型接着干活,这一点与窗口多大无关。
     * 调小=压得更狠、压缩次数更少;调大=保留更多上下文、压缩更频繁。
     */
    @Value("${ai.chat.context.compact.keep-recent-tokens:20000}")
    private int keepRecentTokens = DEFAULT_KEEP_RECENT_TOKENS;

    /**
     * 触发线的绝对上限,与预留线取小。{@code <=0} 关闭(绝对预留式的默认)。
     *
     * <p>这是一道<b>成本闸</b>,与 pi 的理念相反:开着它等于说「窗口再大也不要把 prompt
     * 堆过这个数」。1M 窗口的模型按预留式算触发线是 85.6 万,每轮重发的代价很高;
     * 设成 20 万能把成本压到约四分之一,代价是长任务更早被压缩、更依赖摘要质量。
     * 默认 0(严格照 pi),按真实成本数据决定要不要开。
     */
    @Value("${ai.chat.context.compact.trigger-max-tokens:0}")
    private int triggerMaxTokens;

    /** 输入可用预算 = 总窗口 − 输出预留(防御:不低于窗口一半)。 */
    public int inputBudget(Integer window, Integer maxOutput) {
        return computeInputBudget(resolveWindow(window), maxOutput);
    }

    /** 超过即触发压缩。 */
    public int threshold(Integer window, Integer maxOutput) {
        return thresholdOf(inputBudget(window, maxOutput));
    }

    /** 压缩后要降到这条线以下。 */
    public int target(Integer window, Integer maxOutput) {
        return targetOf(inputBudget(window, maxOutput));
    }

    /**
     * 已知输入预算时的触发线 —— 工具循环内压缩用。
     *
     * <p>{@code AgentToolLoopSpec} 只带算好的 {@code inputBudget},拿不到 contextWindow
     * 与 maxOutputTokens,所以有这条路。与 {@link #threshold(Integer, Integer)} 同源:
     * 两条路必须算出同一条线,否则上下文行为会随触发位置跳变。
     */
    public int thresholdOf(int inputBudget) {
        int byReserve = inputBudget - Math.max(reserveTokens, 0);
        // 防御:reserve 配得接近或超过预算时,不让触发线掉到一半以下 ——
        // 那会让小窗口模型每轮都在压缩,表现像「压缩坏了」
        int line = Math.max(byReserve, inputBudget / 2);
        return triggerMaxTokens > 0 ? Math.min(line, triggerMaxTokens) : line;
    }

    /**
     * 已知输入预算时的压缩目标线。
     *
     * <p>取 {@code keepRecentTokens} 这个绝对值,但<b>必须明显低于触发线</b>:
     * 压完立刻又超线的话,{@code findBoundary} 每轮都压到只剩最后一轮却仍判超线,
     * 变成每轮都在花钱压缩。小 inputBudget(本地小模型)会撞上这条,故取触发线的一半兜底。
     */
    public int targetOf(int inputBudget) {
        int half = thresholdOf(inputBudget) / 2;
        return Math.max(Math.min(Math.max(keepRecentTokens, 0), half), 1);
    }

    /**
     * null 窗口换成配置的兜底值。
     *
     * <p>静态计算方法要保持纯函数(单测直接调),所以在实例入口这一层解析配置。
     * 配置非正数时退回常量,不让一个写错的 yml 把 inputBudget 算成 0。
     */
    private Integer resolveWindow(Integer window) {
        if (window != null) {
            return window;
        }
        return defaultWindow > 0 ? defaultWindow : DEFAULT_WINDOW;
    }

    /**
     * 纯计算:输入预算。maxOutput 没配时按窗口的 1/8 预留。
     *
     * <p>名字与实例方法 {@link #inputBudget(Integer, Integer)} 刻意不同 ——
     * 同签名的静态与实例方法在同一个类里无法共存。
     */
    static int computeInputBudget(Integer window, Integer maxOutput) {
        int w = window != null ? window : DEFAULT_WINDOW;
        int reserved = maxOutput != null ? maxOutput : w / 8;
        return Math.max(w - reserved, w / 2);
    }
}
