package com.ruoyi.system.ai.memory;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 上下文预算:绝对预留式(对标 pi 的 shouldCompact / keepRecentTokens)。
 *
 * <p>分母是 contextWindow − maxOutputTokens;触发线 = inputBudget − reserveTokens;
 * 目标线 = keepRecentTokens(绝对值,不随窗口缩放)。
 */
class ContextBudgetTest {

    /** ai.chat.tool.soft-token-ratio 的默认值,与 ToolBudgetRegistry / ToolBudget 一致 */
    private static final double TOOL_SOFT_RATIO = 0.99;

    @Test
    void inputBudget_subtractsOutputReserve() {
        assertEquals(96_000, ContextBudget.computeInputBudget(128_000, 32_000));
    }

    @Test
    void inputBudget_maxOutputNull_defaultsToEighth() {
        // maxOutput 没配时默认预留窗口的 1/8
        assertEquals(112_000, ContextBudget.computeInputBudget(128_000, null));
    }

    @Test
    void inputBudget_reservesAtLeastHalfWhenOutputOverconfigured() {
        // 输出预留超过窗口一半时,防御性地保证输入至少占一半
        assertEquals(64_000, ContextBudget.computeInputBudget(128_000, 128_000));
    }

    /** 触发线 = inputBudget − reserveTokens,不是百分比。 */
    @Test
    void threshold_isInputBudgetMinusReserve() {
        ContextBudget budget = budgetWithDefaults();
        assertEquals(96_000 - 16_384, budget.threshold(128_000, 32_000));
        // deepseek-v4.1-flash:872,000 − 16,384
        assertEquals(855_616, budget.threshold(1_000_000, 128_000));
        // step 系列:229,376 − 16,384
        assertEquals(212_992, budget.threshold(262144, null));
    }

    /** 目标线是 keepRecentTokens 这个绝对值,不随窗口变。 */
    @Test
    void target_isAbsoluteKeepRecentTokens() {
        ContextBudget budget = budgetWithDefaults();
        assertEquals(20_000, budget.target(1_000_000, 128_000));
        assertEquals(20_000, budget.target(262144, null));
        assertEquals(20_000, budget.target(128_000, 32_000));
    }

    /**
     * <b>压缩必须早于工具预算喊停。</b>
     *
     * <p>ToolBudget 的第 5 条软闸是 {@code prompt > inputBudget × soft-token-ratio},
     * 命中后 exit-behavior=END 让模型收尾。压缩线落在它之后的话,工具密集的 run 会先被
     * 工具预算终止,压缩一次都轮不到 —— 表现只是「对话莫名提前结束」,极难归因。
     *
     * <p>绝对预留式把触发线推到了 ~98%(大窗口),所以 soft-token-ratio 必须跟着提到 0.99。
     * 这两个值是一对,改一个就要回来核这条线。
     */
    @Test
    void threshold_firesBeforeToolBudgetSoftCeiling() {
        // {contextWindow, maxOutputTokens};0 表示未配置
        final int[][] models = {
                {262144, 0},        // step 系列
                {1000000, 128000},  // deepseek-v4.1-flash
                {1024000, 0},       // step-5-preview
                {128000, 32000},
                {32768, 0},         // 小窗口兜底
        };
        ContextBudget budget = budgetWithDefaults();
        for (int[] m : models) {
            Integer window = m[0];
            Integer maxOut = m[1] > 0 ? m[1] : null;
            int inputBudget = budget.inputBudget(window, maxOut);
            int softCeiling = (int) (inputBudget * TOOL_SOFT_RATIO);
            int threshold = budget.threshold(window, maxOut);
            assertTrue(threshold < softCeiling,
                    "window=" + m[0] + " 的压缩线 " + threshold
                            + " 必须低于工具预算软上限 " + softCeiling);
            // 压缩后还得真能降下来,否则每轮都在花钱压缩却压不动
            assertTrue(budget.target(window, maxOut) < threshold,
                    "window=" + m[0] + " 的 target 必须低于 threshold");
        }
    }

    /**
     * 小预算模型:reserve 吃掉大半预算时,两道防御都要生效 ——
     * 触发线不低于预算一半,目标线不高于触发线一半。
     */
    @Test
    void smallBudget_clampsBothLines() {
        ContextBudget budget = budgetWithDefaults();
        // inputBudget = 32768 − 4096 = 28,672;28,672 − 16,384 = 12,288 低于一半,兜到 14,336
        assertEquals(14_336, budget.threshold(32768, null));
        // keepRecentTokens(20,000)比触发线还高,兜到触发线的一半
        assertEquals(7_168, budget.target(32768, null));
    }

    /**
     * 工具循环内只拿得到算好的 inputBudget(AgentToolLoopSpec 不带窗口与输出预留),
     * 所以有 thresholdOf/targetOf 这条路。两条路必须算出同一条线 ——
     * 否则上下文行为随触发位置跳变。
     */
    @Test
    void thresholdOf_matchesWindowBasedThreshold() {
        ContextBudget budget = budgetWithDefaults();
        for (int[] m : new int[][] {{1000000, 128000}, {262144, 0}, {32768, 0}}) {
            Integer window = m[0];
            Integer maxOut = m[1] > 0 ? m[1] : null;
            int inputBudget = budget.inputBudget(window, maxOut);
            assertEquals(budget.threshold(window, maxOut), budget.thresholdOf(inputBudget));
            assertEquals(budget.target(window, maxOut), budget.targetOf(inputBudget));
        }
    }

    /**
     * trigger-max-tokens 是可选的成本闸(与 pi 的理念相反,默认关)。
     * 开启后触发线被截断,但 target 不受影响 —— 它本来就是绝对值。
     */
    @Test
    void triggerMaxTokens_capsThresholdWhenEnabled() {
        ContextBudget budget = budgetWithDefaults();
        assertEquals(855_616, budget.threshold(1_000_000, 128_000), "默认关闭时按预留式算");

        ReflectionTestUtils.setField(budget, "triggerMaxTokens", 200_000);
        assertEquals(200_000, budget.threshold(1_000_000, 128_000));
        assertEquals(20_000, budget.target(1_000_000, 128_000), "target 是绝对值,不跟着缩");
    }

    /** keep-recent-tokens 调小 = 压得更狠、压缩次数更少。 */
    @Test
    void keepRecentTokens_drivesCompactionDepth() {
        ContextBudget budget = budgetWithDefaults();
        ReflectionTestUtils.setField(budget, "keepRecentTokens", 5_000);
        assertEquals(5_000, budget.target(1_000_000, 128_000));
        assertEquals(855_616, budget.threshold(1_000_000, 128_000), "触发线与它无关");
    }

    /** context_window 没配时走 default-context-window(这根线此前是断的)。 */
    @Test
    void nullWindow_fallsBackToConfiguredDefault() {
        ContextBudget budget = budgetWithDefaults();
        // 262144 − 32768 = 229,376;− 16,384 = 212,992
        assertEquals(212_992, budget.threshold(null, null));
    }

    private static ContextBudget budgetWithDefaults() {
        // 字段默认值与 @Value 兜底一致,裸 new 即生产同款参数(triggerMaxTokens 默认 0)
        return new ContextBudget();
    }
}
