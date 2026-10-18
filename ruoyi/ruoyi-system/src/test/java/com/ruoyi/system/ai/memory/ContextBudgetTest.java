package com.ruoyi.system.ai.memory;

import com.ruoyi.system.service.ISysConfigService;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 上下文预算/阈值/目标计算测试(§4.7)。
 * <p>分母是 contextWindow − maxOutputTokens(总窗口扣掉输出预留才是输入可用预算)。
 * threshold = 输入预算 × 触发比例(默认 80%),target = 输入预算 × 目标比例(默认 40%)。
 * 参数越界(0/100/负数)时兜回默认值,不让对话崩。
 * <p>静态方法做纯计算(便于单测),@Component 包装从 sys_config 读比例。
 */
class ContextBudgetTest {

    @Test
    void inputBudget_subtractsOutputReserve() {
        assertEquals(96_000, ContextBudget.inputBudget(128_000, 32_000, 80, 40));
    }

    @Test
    void inputBudget_maxOutputNull_defaultsToEighth() {
        // maxOutput 没配时默认预留窗口的 1/8
        assertEquals(112_000, ContextBudget.inputBudget(128_000, null, 80, 40));
    }

    @Test
    void inputBudget_reservesAtLeastHalfWhenOutputOverconfigured() {
        // 输出预留超过窗口一半时,防御性地保证输入至少占一半
        assertEquals(64_000, ContextBudget.inputBudget(128_000, 128_000, 80, 40));
    }

    @Test
    void threshold_is80PercentOfInputBudget() {
        assertEquals(76_800, ContextBudget.threshold(128_000, 32_000, 80, 40));
    }

    @Test
    void target_is40PercentOfInputBudget() {
        assertEquals(38_400, ContextBudget.target(128_000, 32_000, 80, 40));
    }

    /**
     * 工具循环内只拿得到算好的 inputBudget(AgentToolLoopSpec 不带窗口与输出预留),
     * 所以有 thresholdOf/targetOf 这条路。两条路必须算出同一条线 ——
     * 否则「轮开始前不压、循环内一直压」或者反过来,表现是上下文行为随位置跳变。
     */
    @Test
    void thresholdOf_matchesWindowBasedThreshold() {
        ContextBudget budget = new ContextBudget();
        ISysConfigService config = mock(ISysConfigService.class);
        when(config.selectConfigByKey(anyString())).thenReturn(null); // 取默认 80/40
        ReflectionTestUtils.setField(budget, "configService", config);

        // 右边的实例入口走默认比例(60/40)与默认绝对上限(20 万),左边显式给同一组
        int inputBudget = ContextBudget.inputBudget(128_000, 32_000, 60, 40);
        assertEquals(ContextBudget.threshold(128_000, 32_000, 60, 40, 200_000),
                budget.thresholdOf(inputBudget));
        assertEquals(ContextBudget.target(128_000, 32_000, 60, 40, 200_000),
                budget.targetOf(inputBudget));
        // 这个窗口下绝对上限不生效,落到比例线上
        assertEquals(57_600, budget.thresholdOf(inputBudget));
    }

    /**
     * <b>压缩必须早于工具预算喊停。</b>
     *
     * <p>ToolBudget 的第 5 条软闸是 {@code prompt > inputBudget × 0.75}
     * ({@code ai.chat.tool.soft-token-ratio}),命中后 exit-behavior=END 会让模型收尾。
     * 压缩线若落在它之后,工具密集的 run 会先被工具预算终止,压缩一次都轮不到 ——
     * 上下文收敛整体失效,而表现只是「对话莫名提前结束」,极难归因。
     *
     * <p>这条约束此前由已删除的轮内清理层隐式满足(线是 60% 与 6 万取小)。清理层删掉后
     * 压缩成了唯一主力,约束必须由它自己扛,所以在这里钉死。
     */
    @Test
    void compactThreshold_firesBeforeToolBudgetSoftCeiling() {
        // 与 ai.chat.tool.soft-token-ratio 的默认值一致(ToolBudgetRegistry / ToolBudget)
        final double toolSoftRatio = 0.75;
        // {contextWindow, maxOutputTokens};0 表示未配置
        final int[][] models = {
                {262144, 0},        // step 系列
                {1000000, 128000},  // deepseek-v4.1-flash
                {1024000, 0},       // step-5-preview
                {32768, 0},         // 小窗口兜底
        };
        ContextBudget budget = budgetWithDefaults();
        for (int[] m : models) {
            Integer window = m[0];
            Integer maxOut = m[1] > 0 ? m[1] : null;
            int inputBudget = budget.inputBudget(window, maxOut);
            int softCeiling = (int) (inputBudget * toolSoftRatio);
            int threshold = budget.threshold(window, maxOut);
            assertTrue(threshold < softCeiling,
                    "window=" + m[0] + " 的压缩线 " + threshold
                            + " 必须低于工具预算软上限 " + softCeiling);
            // 压缩后还得真能降下来,否则每轮都在花钱压缩却压不动
            assertTrue(budget.target(window, maxOut) < threshold,
                    "window=" + m[0] + " 的 target 必须低于 threshold");
        }
    }

    /** 绝对上限生效时,threshold 与 target 必须一起被压下来(等比缩放)。 */
    @Test
    void triggerMaxTokens_capsThresholdAndScalesTarget() {
        ContextBudget budget = budgetWithDefaults();
        // deepseek-v4.1-flash:inputBudget = 1000000-128000 = 872000
        // 比例线 60% = 523200,被 20 万上限截断
        assertEquals(200_000, budget.threshold(1_000_000, 128_000));
        // target 等比缩放:200000 × 40/60
        assertEquals(133_333, budget.target(1_000_000, 128_000));

        // step 系列:inputBudget = 262144-32768 = 229376,比例线 137625 < 20 万,上限不生效
        assertEquals(137_625, budget.threshold(262144, null));
        assertEquals(91_750, budget.target(262144, null));
    }

    /** 关掉绝对上限即退回纯比例制。 */
    @Test
    void triggerMaxTokensZero_fallsBackToPureRatio() {
        ContextBudget budget = budgetWithDefaults();
        ReflectionTestUtils.setField(budget, "triggerMaxTokens", 0);
        assertEquals(523_200, budget.threshold(1_000_000, 128_000));
        assertEquals(348_800, budget.target(1_000_000, 128_000));
    }

    /** 比例线生效时,等比缩放与旧的「inputBudget × targetPct」数学等价。 */
    @Test
    void scaledTarget_matchesLegacyFormulaWhenCapInactive() {
        assertEquals(38_400, ContextBudget.target(128_000, 32_000, 80, 40));
        assertEquals(96_000 * 40 / 100, ContextBudget.target(128_000, 32_000, 80, 40));
    }

    private static ContextBudget budgetWithDefaults() {
        ContextBudget budget = new ContextBudget();
        ISysConfigService config = mock(ISysConfigService.class);
        when(config.selectConfigByKey(anyString())).thenReturn(null); // 走代码默认 60/40
        ReflectionTestUtils.setField(budget, "configService", config);
        return budget;
    }

    @Test
    void paramsOutOfRange_fallbackToDefaults() {
        // 触发比例为 0 / 100 / 负数都兜回默认 60(DEFAULT_THRESHOLD_PCT)
        assertEquals(57_600, ContextBudget.threshold(128_000, 32_000, 0, 40));
        assertEquals(57_600, ContextBudget.threshold(128_000, 32_000, 100, 40));
    }
}
