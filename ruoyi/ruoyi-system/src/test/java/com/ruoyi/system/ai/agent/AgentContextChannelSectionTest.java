package com.ruoyi.system.ai.agent;

import com.ruoyi.system.domain.AiAgent;
import com.ruoyi.system.tool.AiToolProperties;
import com.ruoyi.system.tool.channel.ChannelToolDef;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 客户端能力段:会话声明了渠道工具时,system prompt 必须明确告知模型
 * 「已连接什么端」——工具明明装配进了请求(指纹日志 tools[N] 可证),但提示词
 * 不提,模型首轮会自述「我当前没有连接到你的浏览器插件」。
 *
 * <p>措辞按声明端分叉:浏览器插件段讲「读网页」,桌面端段讲「操作界面」。
 *
 * <p>段落放在 env 之前;env 保持 system prompt 末尾的静态段(KV-cache 口径)。
 * 未声明端不渲染本段,提示词与历史版本逐字一致。
 */
class AgentContextChannelSectionTest
{
    private static final String BROWSER = "browser_ext";

    private static final String DESKTOP = "desktop";

    private AgentContextFactory newFactory(Path cwd)
    {
        AiToolProperties props = new AiToolProperties();
        props.setCwd(cwd.toString());
        props.setWorkspaceRoot(cwd.resolve("sandbox").toString());
        props.setWorkspacePerSession(true);
        AgentContextFactory factory = new AgentContextFactory();
        ReflectionTestUtils.setField(factory, "aiToolProperties", props);
        return factory;
    }

    private AiAgent agent()
    {
        AiAgent agent = new AiAgent();
        agent.setAgentRole("你是测试智能体。");
        return agent;
    }

    private AgentRunOverrides overridesWith(String clientType, String... toolNames)
    {
        List<ChannelToolDef> defs = Arrays.stream(toolNames)
                .map(n -> new ChannelToolDef(n, "test tool " + n, "{\"type\":\"object\"}"))
                .toList();
        return new AgentRunOverrides(null, null, defs, clientType);
    }

    @Test
    void channelSectionRenderedWhenClientToolsDeclared(@TempDir Path root)
    {
        String prompt = newFactory(root).buildSystemPrompt(agent(), null,
                overridesWith(BROWSER, "readPage", "click", "screenshotTab"));
        assertTrue(prompt.contains("## 浏览器插件"), prompt);
        assertTrue(prompt.contains("readPage"), prompt);
        assertTrue(prompt.contains("screenshotTab"), prompt);
    }

    /** desktop 的渠道工具是「打开界面面板」,不能沿用插件措辞说自己连了浏览器插件。 */
    @Test
    void unavailableToolsAreStatedAndForbidSubstitution(@TempDir Path root)
    {
        String prompt = newFactory(root).buildSystemPrompt(agent(), null, null,
                java.util.Set.of("bash", "read"));

        assertTrue(prompt.contains("## 工具可用性"), prompt);
        assertTrue(prompt.contains("bash"), prompt);
        assertTrue(prompt.contains("read"), prompt);
        assertTrue(prompt.contains("不要声称能调用这些工具"), prompt);
        assertTrue(prompt.contains("不要用其他工具替代"), prompt);
    }

    @Test
    void desktopClientToolsUseDesktopWording(@TempDir Path root)
    {
        String prompt = newFactory(root).buildSystemPrompt(agent(), null,
                overridesWith(DESKTOP, "openAppPreview"));
        assertTrue(prompt.contains("## 桌面端"), prompt);
        assertTrue(prompt.contains("openAppPreview"), prompt);
        assertFalse(prompt.contains("浏览器插件"), prompt);
    }

    /** 端类型未知(老数据/其它端)时不冒充插件,退回桌面端的中性措辞。 */
    @Test
    void unknownClientTypeFallsBackToNeutralWording(@TempDir Path root)
    {
        String prompt = newFactory(root).buildSystemPrompt(agent(), null,
                overridesWith(null, "openAppPreview"));
        assertTrue(prompt.contains("## 桌面端"), prompt);
        assertFalse(prompt.contains("浏览器插件"), prompt);
    }

    @Test
    void channelSectionSitsBeforeEnvAndEnvStaysTail(@TempDir Path root)
    {
        String prompt = newFactory(root).buildSystemPrompt(agent(), null,
                overridesWith(BROWSER, "readPage"));
        assertTrue(prompt.indexOf("## 浏览器插件") < prompt.indexOf("## 环境"), prompt);
        assertTrue(prompt.trim().endsWith("写入 outputs/（路径见工具返回）"), prompt);
    }

    @Test
    void sameSessionAssembliesAreIdentical(@TempDir Path root)
    {
        AgentContextFactory f = newFactory(root);
        AgentRunOverrides overrides = overridesWith(BROWSER, "readPage", "click");
        assertEquals(f.buildSystemPrompt(agent(), null, overrides),
                f.buildSystemPrompt(agent(), null, overrides));
    }

    @Test
    void noClientToolsKeepsPromptIdenticalToLegacy(@TempDir Path root)
    {
        AgentContextFactory f = newFactory(root);
        assertEquals(f.buildSystemPrompt(agent(), null, null),
                f.buildSystemPrompt(agent(), null, overridesWith(BROWSER)));
        assertFalse(f.buildSystemPrompt(agent(), null, null).contains("浏览器插件"),
                "未声明端提示词不该出现插件段");
    }
}
