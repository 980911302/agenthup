package com.ruoyi.system.ai.context;

import com.ruoyi.system.ai.memory.ChatMessageMapperTestSupport;
import com.ruoyi.system.ai.memory.ContextBudget;
import com.ruoyi.system.domain.AiChatMessage;
import com.ruoyi.system.domain.AiLlmCall;
import com.ruoyi.system.mapper.AiLlmCallMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/** 压缩的三条不变量:该压才压、边界留够最近几轮、失败不能把对话带崩。 */
class ContextCompactorTest extends ChatMessageMapperTestSupport
{
    private AiLlmCallMapper llmCallMapper;

    /** token 没到阈值时一条 SUMMARY 都不该产生 —— 压缩要花钱,还会打断缓存前缀 */
    @Test
    void compactIfNeeded_belowThreshold_doesNothing() throws Exception
    {
        ContextCompactor compactor = newCompactor(2);
        String conv = "s1:60";
        recorder.insert(conv, "s1", 60L, "USER", "短问题", "0", 5);
        session.commit();

        assertFalse(compactor.compactIfNeeded(conv, "s1", 60L,
                new StubChatModel("摘要"), 100000, 8000, 7L, "qwen-max"));
        assertNull(recorder.latestSummary(conv), "没到阈值就不该产生 SUMMARY");
    }

    /** 超阈值时产生 SUMMARY 行,且最近 N 轮不进压缩范围 */
    @Test
    void compactIfNeeded_overThreshold_writesSummaryAndKeepsRecentTurns() throws Exception
    {
        ContextCompactor compactor = newCompactor(2);
        String conv = "s1:61";
        for (int i = 0; i < 6; i++)
        {
            recorder.insert(conv, "s1", 61L, "USER", "问题" + i, "0", 1200);
            recorder.insert(conv, "s1", 61L, "ASSISTANT", "回答" + i, "0", 1200);
        }
        session.commit();

        assertTrue(compactor.compactIfNeeded(conv, "s1", 61L,
                new StubChatModel("这是前情提要"), 20000, 5000, 7L, "qwen-max"));

        AiChatMessage summary = recorder.latestSummary(conv);
        assertNotNull(summary, "应写出 SUMMARY 行");
        assertEquals("这是前情提要", summary.getContent());
        assertEquals("SUMMARY", summary.getMessageType());
        assertNotNull(summary.getSummaryToId(), "必须记录覆盖到哪一条");

        List<AiChatMessage> all = mapper.selectTimelineBySession("s1");
        long fourthUserId = all.stream()
                .filter(m -> "USER".equals(m.getMessageType()))
                .skip(4).findFirst().orElseThrow().getMessageId();
        assertTrue(summary.getSummaryToId() < fourthUserId,
                "最近 2 轮必须留在压缩边界之外");
    }

    /** LLM 挂了不能把这轮对话带崩:吞掉异常,返回 false,不写任何 SUMMARY */
    @Test
    void compactIfNeeded_llmFails_degradesQuietly() throws Exception
    {
        ContextCompactor compactor = newCompactor(2);
        String conv = "s1:62";
        for (int i = 0; i < 6; i++)
        {
            recorder.insert(conv, "s1", 62L, "USER", "问题" + i, "0", 900);
            recorder.insert(conv, "s1", 62L, "ASSISTANT", "回答" + i, "0", 900);
        }
        session.commit();

        assertFalse(compactor.compactIfNeeded(conv, "s1", 62L,
                new FailingChatModel(), 2000, 500, 7L, "qwen-max"), "失败必须返回 false");
        assertNull(recorder.latestSummary(conv), "失败时绝不能留下半截 SUMMARY");
    }

    /** 压缩会真实烧 token,必须与常规调用采用同一张明细表计量。 */
    @Test
    void compactIfNeeded_recordsLlmCall() throws Exception
    {
        ContextCompactor compactor = newCompactor(2);
        String conv = "s1:63";
        for (int i = 0; i < 6; i++)
        {
            recorder.insert(conv, "s1", 63L, "USER", "问题" + i, "0", 900);
            recorder.insert(conv, "s1", 63L, "ASSISTANT", "回答" + i, "0", 900);
        }
        session.commit();

        assertTrue(compactor.compactIfNeeded(conv, "s1", 63L,
                new StubChatModel("提要"), 2000, 500, 7L, "qwen-max"));

        ArgumentCaptor<AiLlmCall> cap = ArgumentCaptor.forClass(AiLlmCall.class);
        verify(llmCallMapper).insertLlmCall(cap.capture());
        AiLlmCall call = cap.getValue();
        assertEquals("s1", call.getSessionId());
        assertEquals(conv, call.getConversationId());
        assertEquals(63L, call.getAgentId());
        assertEquals(7L, call.getModelId(), "模型归因不能丢,否则按模型统计会漏");
        assertEquals("qwen-max", call.getModelName());
        assertTrue(call.getTotalTokens() > 0, "总量必须有值");
        assertEquals("1", call.getUsageSource(), "StubChatModel 不返回 usage,应标记为本地估算");
    }

    /** 压缩没发生就不能凭空记一笔账。 */
    @Test
    void compactIfNeeded_belowThreshold_recordsNothing() throws Exception
    {
        ContextCompactor compactor = newCompactor(2);
        String conv = "s1:64";
        recorder.insert(conv, "s1", 64L, "USER", "短问题", "0", 5);
        session.commit();

        assertFalse(compactor.compactIfNeeded(conv, "s1", 64L,
                new StubChatModel("提要"), 100000, 8000, 7L, "qwen-max"));
        verifyNoInteractions(llmCallMapper);
    }

    /** 图片在压缩边界之前时,提要里至少要留下附件名称与类型的痕迹。 */
    @Test
    void compactIfNeeded_keepsAttachmentHints() throws Exception
    {
        ContextCompactor compactor = newCompactor(2);
        String conv = "s1:65";

        AiChatMessage withImage = new AiChatMessage();
        withImage.setConversationId(conv);
        withImage.setSessionId("s1");
        withImage.setAgentId(65L);
        withImage.setMessageType("USER");
        withImage.setContent("看看这张图");
        withImage.setVisibleToLlm("0");
        withImage.setAttachments("[{\"mime\":\"image/png\",\"name\":\"报表.png\",\"path\":\"up/报表.png\"}]");
        withImage.setTokens(900);
        withImage.setCreateTime(new java.util.Date());
        mapper.insertMessage(withImage);
        for (int i = 0; i < 6; i++)
        {
            recorder.insert(conv, "s1", 65L, "ASSISTANT", "回答" + i, "0", 900);
            recorder.insert(conv, "s1", 65L, "USER", "问题" + i, "0", 900);
        }
        session.commit();

        CapturingChatModel capturing = new CapturingChatModel("提要");
        assertTrue(compactor.compactIfNeeded(conv, "s1", 65L,
                capturing, 2000, 500, 7L, "qwen-max"));

        assertTrue(capturing.lastPrompt.contains("报表.png"), "历史里必须提到附件名");
        assertTrue(capturing.lastPrompt.contains("image/png"), "附件类型也要留给压缩模型");
    }

    /** 保留最近轮次已能到 target 时,不该再多压历史。 */
    @Test
    void findBoundary_stopsAtKeepRecentTurns_whenAlreadyUnderTarget() throws Exception
    {
        ContextCompactor compactor = newCompactor(2);
        String conv = "s1:70";
        for (int i = 0; i < 10; i++)
        {
            recorder.insert(conv, "s1", 70L, "USER", "问题" + i, "0", 700);
            recorder.insert(conv, "s1", 70L, "ASSISTANT", "回答" + i, "0", 700);
        }
        session.commit();

        assertTrue(compactor.compactIfNeeded(conv, "s1", 70L,
                new StubChatModel("提要"), 20000, 5000, 7L, "qwen-max"));

        AiChatMessage summary = recorder.latestSummary(conv);
        assertNotNull(summary);
        List<AiChatMessage> users = usersOf("s1");
        assertTrue(summary.getSummaryToId() < users.get(8).getMessageId(), "边界必须在倒数第 2 个 USER 之前");
        assertTrue(summary.getSummaryToId() >= users.get(7).getMessageId(), "保留 2 轮就够时不该再多压");
    }

    /** 最近轮次本身超过 target 时,必须自动减少保留轮数继续压缩。 */
    @Test
    void findBoundary_shrinksKeepTurns_whenRecentTurnsExceedTarget() throws Exception
    {
        ContextCompactor compactor = newCompactor(4);
        String conv = "s1:71";
        for (int i = 0; i < 8; i++)
        {
            recorder.insert(conv, "s1", 71L, "USER", "问题" + i, "0", 800);
            recorder.insert(conv, "s1", 71L, "ASSISTANT", "回答" + i, "0", 800);
        }
        session.commit();

        assertTrue(compactor.compactIfNeeded(conv, "s1", 71L,
                new StubChatModel("提要"), 20000, 5000, 7L, "qwen-max"));

        AiChatMessage summary = recorder.latestSummary(conv);
        assertNotNull(summary);
        List<AiChatMessage> users = usersOf("s1");
        assertTrue(summary.getSummaryToId() >= users.get(4).getMessageId(),
                "保留 4 轮压不到 target 时,必须自动少留几轮继续压");
        assertTrue(summary.getSummaryToId() < users.get(5).getMessageId(), "达标即止:压到 3 轮就够");
    }

    /** 连一轮都超过 target 时仍要尽力压到只剩最后一轮。 */
    @Test
    void findBoundary_compactsToLimit_whenEvenOneTurnExceedsTarget() throws Exception
    {
        ContextCompactor compactor = newCompactor(4);
        String conv = "s1:72";
        for (int i = 0; i < 5; i++)
        {
            recorder.insert(conv, "s1", 72L, "USER", "问题" + i, "0", 4000);
            recorder.insert(conv, "s1", 72L, "ASSISTANT", "回答" + i, "0", 4000);
        }
        session.commit();

        assertTrue(compactor.compactIfNeeded(conv, "s1", 72L,
                new StubChatModel("提要"), 20000, 5000, 7L, "qwen-max"));

        AiChatMessage summary = recorder.latestSummary(conv);
        assertNotNull(summary);
        List<AiChatMessage> users = usersOf("s1");
        assertTrue(summary.getSummaryToId() >= users.get(users.size() - 2).getMessageId(), "应压到只剩最后一轮");
        assertTrue(summary.getSummaryToId() < users.get(users.size() - 1).getMessageId(), "最后一轮必须保住");
    }

    private List<AiChatMessage> usersOf(String sessionId)
    {
        return mapper.selectTimelineBySession(sessionId).stream()
                .filter(m -> "USER".equals(m.getMessageType()))
                .toList();
    }

    /**
     * 压缩不能把已加载的技能规则摘要掉:{@code ToolPreservePolicy} 把 loadSkill 列为永不精简,
     * 压缩层必须认这条线,否则模型仍以为自己加载过技能、规则却没了。
     * 规则原文由代码直接接在提要后面,不经过摘要模型,压缩前后逐字节一致。
     */
    @Test
    void compact_preservesLoadSkillResultVerbatim() throws Exception
    {
        ContextCompactor compactor = newCompactor(2);
        ToolPreservePolicy policy = new ToolPreservePolicy();
        setField(policy, "preserveToolsConfig", "loadSkill");
        setField(compactor, "preservePolicy", policy);
        setField(compactor, "preserveToolMaxChars", 12000);
        // 工具消息要跨轮留在上下文里(生产默认),否则 selectVisible 直接把 TOOL 行滤掉,
        // 压缩器根本看不到技能规则,也就谈不上保留
        setField(recorder, "toolMessagesInContext", true);

        String conv = "s1:70";
        String rules = "写作技能的完整操作规则:第一步定选题,第二步列大纲,第三步逐段成文。";
        for (int i = 0; i < 6; i++)
        {
            recorder.insert(conv, "s1", 70L, "USER", "问题" + i, "0", 1200);
            recorder.recordToolCall(conv, "s1", 70L, null, "loadSkill", "{}", rules,
                    "builtin", 1L, true, null, "call-" + i, null, null, null, rules);
            recorder.insert(conv, "s1", 70L, "ASSISTANT", "回答" + i, "0", 1200);
        }
        session.commit();

        assertTrue(compactor.compactIfNeeded(conv, "s1", 70L,
                new StubChatModel("这是提要正文"), 20000, 5000, 7L, "qwen-max"));

        String summary = recorder.latestSummary(conv).getContent();
        assertTrue(summary.contains("这是提要正文"), "提要本体应在: " + summary);
        assertTrue(summary.contains(rules), "技能规则必须原文保留,不能被摘要掉: " + summary);
        assertEquals(1, countOccurrences(summary, rules), "重复 loadSkill 的相同结果只保留一份");
    }

    /** 没有豁免工具时不产生保留段 —— 提要不该无端多出一截。 */
    @Test
    void compact_withoutPreservedTools_summaryUnchanged() throws Exception
    {
        ContextCompactor compactor = newCompactor(2);
        String conv = "s1:71";
        for (int i = 0; i < 6; i++)
        {
            recorder.insert(conv, "s1", 71L, "USER", "问题" + i, "0", 1200);
            recorder.insert(conv, "s1", 71L, "ASSISTANT", "回答" + i, "0", 1200);
        }
        session.commit();

        assertTrue(compactor.compactIfNeeded(conv, "s1", 71L,
                new StubChatModel("这是提要正文"), 20000, 5000, 7L, "qwen-max"));

        assertEquals("这是提要正文", recorder.latestSummary(conv).getContent().trim());
    }

    private static int countOccurrences(String haystack, String needle)
    {
        int n = 0;
        int i = haystack.indexOf(needle);
        while (i >= 0)
        {
            n++;
            i = haystack.indexOf(needle, i + needle.length());
        }
        return n;
    }

    private ContextCompactor newCompactor(int keepTurns) throws Exception
    {
        ContextCompactor c = new ContextCompactor();
        setField(c, "recorder", recorder);
        setField(c, "tokenEstimator", tokenEstimator);
        setField(c, "contextBudget", new StubBudget());
        setField(c, "enabled", true);
        setField(c, "keepRecentTurns", keepTurns);
        llmCallMapper = mock(AiLlmCallMapper.class);
        setField(c, "llmCallMapper", llmCallMapper);
        return c;
    }

    /** 压缩调用挂死:超时后安静返回 false,不能把整轮对话拖死在首 token 之前。 */
    @Test
    void compactIfNeeded_llmHangs_timesOutQuietly() throws Exception
    {
        ContextCompactor compactor = newCompactor(2);
        setField(compactor, "compactTimeoutSeconds", 1L);
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(1);
        setField(compactor, "compactionExecutor", pool);
        String conv = "s1:62";
        for (int i = 0; i < 6; i++)
        {
            recorder.insert(conv, "s1", 62L, "USER", "问题" + i, "0", 1200);
            recorder.insert(conv, "s1", 62L, "ASSISTANT", "回答" + i, "0", 1200);
        }
        session.commit();

        long start = System.nanoTime();
        boolean compacted;
        try
        {
            compacted = compactor.compactIfNeeded(conv, "s1", 62L,
                    new HangingChatModel(), 20000, 5000, 7L, "qwen-max");
        }
        finally
        {
            pool.shutdownNow();
        }
        long elapsedMs = (System.nanoTime() - start) / 1_000_000L;

        assertFalse(compacted, "超时应视为压缩未发生,本轮照常对话");
        assertTrue(elapsedMs < 3_500, "超时应秒级返回而不是等模型, 实际 " + elapsedMs + "ms");
        assertNull(recorder.latestSummary(conv), "超时不得写入摘要");
    }

    /** 挂死模型:调用永不返回,模拟上游半开连接。 */
    private static final class HangingChatModel extends StubChatModel
    {
        HangingChatModel()
        {
            super("");
        }

        @Override
        public ChatResponse call(Prompt prompt)
        {
            try
            {
                Thread.sleep(10_000);
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
            }
            return super.call(prompt);
        }
    }

    /**
     * 循环内入口:按 inputBudget 自己算线,超了就压。
     *
     * <p>这条路是「只做两层」的关键 —— 一个 run 内部就能从 0 涨到超窗口,
     * 只在轮开始前压一次的话长 run 的中段完全没有收敛机制。
     */
    @Test
    void compactIfNeededInLoop_overThreshold_compacts() throws Exception
    {
        ContextCompactor compactor = newCompactor(2);
        String conv = "s1:80";
        for (int i = 0; i < 6; i++)
        {
            recorder.insert(conv, "s1", 80L, "USER", "问题" + i, "0", 1200);
            recorder.insert(conv, "s1", 80L, "ASSISTANT", "回答" + i, "0", 1200);
        }
        session.commit();

        // inputBudget=10000 → threshold=8000;已累计 14400,超线
        assertTrue(compactor.compactIfNeededInLoop(conv, "s1", 80L,
                new StubChatModel("摘要"), 10000, 7L, "qwen-max"));
        assertNotNull(recorder.latestSummary(conv), "超线就该落 SUMMARY");
    }

    /** 同样的历史,预算够大就不该压 —— 触发线必须真的跟着 inputBudget 走。 */
    @Test
    void compactIfNeededInLoop_budgetLarge_doesNothing() throws Exception
    {
        ContextCompactor compactor = newCompactor(2);
        String conv = "s1:81";
        for (int i = 0; i < 6; i++)
        {
            recorder.insert(conv, "s1", 81L, "USER", "问题" + i, "0", 1200);
            recorder.insert(conv, "s1", 81L, "ASSISTANT", "回答" + i, "0", 1200);
        }
        session.commit();

        // inputBudget=1000000 → threshold=800000,远高于累计的 14400
        assertFalse(compactor.compactIfNeededInLoop(conv, "s1", 81L,
                new StubChatModel("摘要"), 1000000, 7L, "qwen-max"));
        assertNull(recorder.latestSummary(conv));
    }

    /** in-loop 关掉即退回「只在轮开始前压一次」的旧行为,给灰度与回滚留路。 */
    @Test
    void compactIfNeededInLoop_disabled_doesNothing() throws Exception
    {
        ContextCompactor compactor = newCompactor(2);
        setField(compactor, "inLoopEnabled", false);
        String conv = "s1:82";
        for (int i = 0; i < 6; i++)
        {
            recorder.insert(conv, "s1", 82L, "USER", "问题" + i, "0", 1200);
            recorder.insert(conv, "s1", 82L, "ASSISTANT", "回答" + i, "0", 1200);
        }
        session.commit();

        assertFalse(compactor.compactIfNeededInLoop(conv, "s1", 82L,
                new StubChatModel("摘要"), 10000, 7L, "qwen-max"));
        assertNull(recorder.latestSummary(conv), "开关关掉就一条 SUMMARY 都不该有");
    }

    /**
     * 子 agent 传进来的 conversationId 是 null(见 SubAgentToolCallback),
     * 预算没算出来时是 0 —— 两种都不能压,更不能抛。
     *
     * <p>inputBudget&lt;=0 若放过去,threshold 会算成 0,任何会话第一轮就被压。
     */
    @Test
    void compactIfNeededInLoop_nullConversationOrZeroBudget_doesNothing() throws Exception
    {
        ContextCompactor compactor = newCompactor(2);
        String conv = "s1:83";
        for (int i = 0; i < 6; i++)
        {
            recorder.insert(conv, "s1", 83L, "USER", "问题" + i, "0", 1200);
            recorder.insert(conv, "s1", 83L, "ASSISTANT", "回答" + i, "0", 1200);
        }
        session.commit();

        assertFalse(compactor.compactIfNeededInLoop(null, "s1", 83L,
                new StubChatModel("摘要"), 10000, 7L, "qwen-max"), "子 agent 不压缩");
        assertFalse(compactor.compactIfNeededInLoop(conv, "s1", 83L,
                new StubChatModel("摘要"), 0, 7L, "qwen-max"), "预算为 0 时不压缩");
        assertNull(recorder.latestSummary(conv));
    }

    // —— 提要附录:文件清单 + 增量更新(对标 pi 的 computeFileLists / UPDATE_SUMMARIZATION)——

    /**
     * 压缩必须留下「这段历史碰过哪些文件」:摘要模型转述十几次工具往返,
     * 最先丢的就是路径,而写代码的会话里路径是接着干活的唯一抓手。
     */
    @Test
    void compact_appendsFileListsFromToolArgs() throws Exception
    {
        ContextCompactor compactor = newCompactor(2);
        setField(recorder, "toolMessagesInContext", true);
        String conv = "s1:90";
        for (int i = 0; i < 6; i++)
        {
            recorder.insert(conv, "s1", 90L, "USER", "问题" + i, "0", 1200);
            recorder.recordToolCall(conv, "s1", 90L, null, "read",
                    "{\"path\":\"src/Only" + i + ".java\"}", "文件内容", "builtin", 1L, true,
                    null, "r-" + i, null, null, null, "文件内容");
            recorder.recordToolCall(conv, "s1", 90L, null, "edit",
                    "{\"path\":\"src/Changed.java\"}", "ok", "builtin", 1L, true,
                    null, "e-" + i, null, null, null, "ok");
            recorder.insert(conv, "s1", 90L, "ASSISTANT", "回答" + i, "0", 1200);
        }
        session.commit();

        assertTrue(compactor.compactIfNeeded(conv, "s1", 90L,
                new StubChatModel("提要正文"), 20000, 5000, 7L, "qwen-max"));

        String summary = recorder.latestSummary(conv).getContent();
        assertTrue(summary.contains("<read-files>"), summary);
        assertTrue(summary.contains("src/Only0.java"), "只读过的文件要列出: " + summary);
        assertTrue(summary.contains("<modified-files>"), summary);
        assertTrue(summary.contains("src/Changed.java"), "改过的文件要列出: " + summary);
    }

    /** 提要模板必须真的进提示词:换回自由文本的话「下一步 / 受阻」就又没人填了。 */
    @Test
    void compact_promptCarriesStructuredTemplate() throws Exception
    {
        ContextCompactor compactor = newCompactor(2);
        String conv = "s1:91";
        for (int i = 0; i < 6; i++)
        {
            recorder.insert(conv, "s1", 91L, "USER", "问题" + i, "0", 1200);
            recorder.insert(conv, "s1", 91L, "ASSISTANT", "回答" + i, "0", 1200);
        }
        session.commit();

        CapturingChatModel capturing = new CapturingChatModel("<summary>提要</summary>");
        assertTrue(compactor.compactIfNeeded(conv, "s1", 91L,
                capturing, 20000, 5000, 7L, "qwen-max"));

        for (String section : List.of("## 目标", "## 约束与偏好", "### 进行中", "## 下一步", "## 关键上下文"))
        {
            assertTrue(capturing.lastPrompt.contains(section), "提示词缺少分节 " + section);
        }
        assertFalse(capturing.lastPrompt.contains("<previous-summary>"), "第一次压缩没有上一份提要");
    }

    /**
     * 第二次压缩必须<b>增量更新</b>而不是从头总结。
     *
     * <p>新 SUMMARY 行会顶掉旧的那一份({@code DbChatMemory} 只认最新摘要 + 其后的消息),
     * 而 {@code selectVisible} 只给出上次压缩点之后的消息 —— 不把上一份交给模型续写,
     * 第二次压缩就把第一份里的目标、决策、待办整段丢掉。
     *
     * <p>同时锁住:交给模型的是上一份的<b>正文</b>,附录(文件清单)不能跟着喂进去,
     * 否则模型会把清单抄进新提要,代码再拼一次。
     */
    @Test
    void compact_secondPass_sendsPreviousBodyOnly_andAccumulatesFileLists() throws Exception
    {
        ContextCompactor compactor = newCompactor(2);
        setField(recorder, "toolMessagesInContext", true);
        String conv = "s1:92";

        // 第一次压缩:读过 First.java
        for (int i = 0; i < 6; i++)
        {
            recorder.insert(conv, "s1", 92L, "USER", "问题" + i, "0", 1200);
            recorder.recordToolCall(conv, "s1", 92L, null, "read",
                    "{\"path\":\"src/First.java\"}", "内容", "builtin", 1L, true,
                    null, "a-" + i, null, null, null, "内容");
            recorder.insert(conv, "s1", 92L, "ASSISTANT", "回答" + i, "0", 1200);
        }
        session.commit();
        assertTrue(compactor.compactIfNeeded(conv, "s1", 92L,
                new StubChatModel("<summary>第一份提要</summary>"), 20000, 5000, 7L, "qwen-max"));
        String first = recorder.latestSummary(conv).getContent();
        assertTrue(first.contains("src/First.java"), first);

        // 第二次压缩:新历史里读过 Second.java
        for (int i = 0; i < 6; i++)
        {
            recorder.insert(conv, "s1", 92L, "USER", "新问题" + i, "0", 1200);
            recorder.recordToolCall(conv, "s1", 92L, null, "read",
                    "{\"path\":\"src/Second.java\"}", "内容", "builtin", 1L, true,
                    null, "b-" + i, null, null, null, "内容");
            recorder.insert(conv, "s1", 92L, "ASSISTANT", "新回答" + i, "0", 1200);
        }
        session.commit();

        CapturingChatModel capturing = new CapturingChatModel("<summary>第二份提要</summary>");
        assertTrue(compactor.compactIfNeeded(conv, "s1", 92L,
                capturing, 20000, 5000, 7L, "qwen-max"));

        assertTrue(capturing.lastPrompt.contains("<previous-summary>"), "第二次必须带上一份提要");
        assertTrue(capturing.lastPrompt.contains("第一份提要"), "带的是上一份的正文");
        assertFalse(capturing.lastPrompt.contains("<read-files>"),
                "附录不能跟着喂回模型,否则它会抄进新提要再被代码拼一次");

        String second = recorder.latestSummary(conv).getContent();
        assertTrue(second.contains("第二份提要"));
        assertTrue(second.contains("src/First.java"), "文件清单要跨压缩累计: " + second);
        assertTrue(second.contains("src/Second.java"), second);
    }

    /**
     * 技能规则要活过第二次压缩。
     *
     * <p>{@code selectVisible} 只返回上次压缩点之后的消息,第二次压缩根本看不到那次
     * {@code loadSkill} 的行 —— 不从上一份提要里搬过来,规则就永久丢了,
     * 而模型此后仍以为自己加载过技能。
     */
    @Test
    void compact_secondPass_carriesPreservedSkillRulesForward() throws Exception
    {
        ContextCompactor compactor = newCompactor(2);
        ToolPreservePolicy policy = new ToolPreservePolicy();
        setField(policy, "preserveToolsConfig", "loadSkill");
        setField(compactor, "preservePolicy", policy);
        setField(compactor, "preserveToolMaxChars", 12000);
        setField(recorder, "toolMessagesInContext", true);

        String conv = "s1:93";
        String rules = "写作技能的完整操作规则:第一步定选题,第二步列大纲。";
        for (int i = 0; i < 6; i++)
        {
            recorder.insert(conv, "s1", 93L, "USER", "问题" + i, "0", 1200);
            recorder.recordToolCall(conv, "s1", 93L, null, "loadSkill", "{}", rules,
                    "builtin", 1L, true, null, "s-" + i, null, null, null, rules);
            recorder.insert(conv, "s1", 93L, "ASSISTANT", "回答" + i, "0", 1200);
        }
        session.commit();
        assertTrue(compactor.compactIfNeeded(conv, "s1", 93L,
                new StubChatModel("<summary>第一份</summary>"), 20000, 5000, 7L, "qwen-max"));

        // 第二段历史里再没有 loadSkill —— 规则只能靠上一份提要带过来
        for (int i = 0; i < 6; i++)
        {
            recorder.insert(conv, "s1", 93L, "USER", "新问题" + i, "0", 1200);
            recorder.insert(conv, "s1", 93L, "ASSISTANT", "新回答" + i, "0", 1200);
        }
        session.commit();
        assertTrue(compactor.compactIfNeeded(conv, "s1", 93L,
                new StubChatModel("<summary>第二份</summary>"), 20000, 5000, 7L, "qwen-max"));

        String summary = recorder.latestSummary(conv).getContent();
        assertTrue(summary.contains(rules), "技能规则必须活过第二次压缩: " + summary);
        assertEquals(1, countOccurrences(summary, rules), "只保留一份,不能越压越多");
        assertEquals(1, countOccurrences(summary, SummaryAppendix.PRESERVED_HEADER),
                "小标题也只能有一个");
    }

    /** 避开 ISysConfigService(要 Redis),threshold 与 target 都给纯计算结果。 */
    private static final class StubBudget extends ContextBudget
    {
        @Override
        public int threshold(Integer window, Integer maxOutput)
        {
            return testInputBudget(window, maxOutput) * 80 / 100;
        }

        @Override
        public int target(Integer window, Integer maxOutput)
        {
            return testInputBudget(window, maxOutput) * 40 / 100;
        }

        @Override
        public int thresholdOf(int inputBudget)
        {
            return inputBudget * 80 / 100;
        }

        @Override
        public int targetOf(int inputBudget)
        {
            return inputBudget * 40 / 100;
        }

        private static int testInputBudget(Integer window, Integer maxOutput)
        {
            int w = window != null ? window : 32768;
            int reserved = maxOutput != null ? maxOutput : w / 8;
            return Math.max(w - reserved, w / 2);
        }
    }

    private static class StubChatModel implements ChatModel
    {
        private final String reply;

        StubChatModel(String reply)
        {
            this.reply = reply;
        }

        @Override
        public ChatResponse call(Prompt prompt)
        {
            return new ChatResponse(List.of(new Generation(new AssistantMessage(reply))));
        }
    }

    /** 记下压缩模型实际收到的 prompt,用来断言历史渲染结果。 */
    private static final class CapturingChatModel extends StubChatModel
    {
        private String lastPrompt = "";

        CapturingChatModel(String reply)
        {
            super(reply);
        }

        @Override
        public ChatResponse call(Prompt prompt)
        {
            lastPrompt = prompt.getInstructions().stream()
                    .map(org.springframework.ai.chat.messages.Message::getText)
                    .reduce("", (a, b) -> a + b);
            return super.call(prompt);
        }
    }

    private static final class FailingChatModel extends StubChatModel
    {
        FailingChatModel()
        {
            super("");
        }

        @Override
        public ChatResponse call(Prompt prompt)
        {
            throw new IllegalStateException("上游炸了");
        }
    }
}
