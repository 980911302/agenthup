package com.ruoyi.system.tool;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import com.ruoyi.system.domain.AiAgent;
import com.ruoyi.system.domain.AiAgentChild;
import com.ruoyi.system.service.IAiAgentService;

/**
 * 锁定 AgentMetaTools#updateAgent 的部分更新语义:
 * skillIds / toolIds / childAgentIds 不传(null)时必须保留原有关联,
 * 传空串 "" 才清空,避免仅修改 modelCode 等字段时误删全部工具/技能。
 */
class AgentMetaToolsUpdateTest
{
    private AgentMetaTools tools;
    private IAiAgentService aiAgentService;
    private AiAgent existing;

    @BeforeEach
    void setUp() throws Exception
    {
        tools = new AgentMetaTools();
        aiAgentService = mock(IAiAgentService.class);
        Field f = AgentMetaTools.class.getDeclaredField("aiAgentService");
        f.setAccessible(true);
        f.set(tools, aiAgentService);

        existing = new AiAgent();
        existing.setAgentId(19L);
        existing.setAgentName("pi 编码助手");
        existing.setCreateBy("admin");
        existing.setSkillIds(new Long[] { 100L, 123L });
        existing.setToolIds(new Long[] { 119L, 130L });
        AiAgentChild child = new AiAgentChild();
        child.setChildAgentId(4L);
        child.setSort(1);
        existing.setChildAgents(List.of(child));

        when(aiAgentService.selectAiAgentById(19L)).thenReturn(existing);
        OperatorContext.bind("admin", 1L, true);
    }

    @AfterEach
    void tearDown()
    {
        OperatorContext.restore(null);
    }

    @Test
    void updateModelOnly_preservesExistingToolsSkillsAndChildren()
    {
        String resp = tools.updateAgent(19L, null, null, "gpt-6-luna",
                null, null, null, null, null, null, null);

        assertTrue(resp.contains("\"success\":true"), resp);
        ArgumentCaptor<AiAgent> captor = ArgumentCaptor.forClass(AiAgent.class);
        verify(aiAgentService).updateAiAgent(captor.capture());
        AiAgent updated = captor.getValue();
        assertEquals("gpt-6-luna", updated.getModelCode());
        assertArrayEquals(new Long[] { 100L, 123L }, updated.getSkillIds());
        assertArrayEquals(new Long[] { 119L, 130L }, updated.getToolIds());
        assertNotNull(updated.getChildAgents());
        assertEquals(1, updated.getChildAgents().size());
        assertEquals(4L, updated.getChildAgents().get(0).getChildAgentId());
    }

    @Test
    void emptyToolIds_clearsOnlyToolsWhilePreservingSkillsAndChildren()
    {
        String resp = tools.updateAgent(19L, null, null, null,
                null, null, null, null, null, "", null);

        assertTrue(resp.contains("\"success\":true"), resp);
        ArgumentCaptor<AiAgent> captor = ArgumentCaptor.forClass(AiAgent.class);
        verify(aiAgentService).updateAiAgent(captor.capture());
        AiAgent updated = captor.getValue();
        assertNull(updated.getToolIds());
        assertArrayEquals(new Long[] { 100L, 123L }, updated.getSkillIds());
        assertEquals(1, updated.getChildAgents().size());
    }

    @Test
    void explicitToolIds_updatesToolsAndPreservesOtherRelations()
    {
        String resp = tools.updateAgent(19L, null, null, null,
                null, null, null, null, null, "119,120,130", null);

        assertTrue(resp.contains("\"success\":true"), resp);
        ArgumentCaptor<AiAgent> captor = ArgumentCaptor.forClass(AiAgent.class);
        verify(aiAgentService).updateAiAgent(captor.capture());
        AiAgent updated = captor.getValue();
        assertArrayEquals(new Long[] { 119L, 120L, 130L }, updated.getToolIds());
        assertArrayEquals(new Long[] { 100L, 123L }, updated.getSkillIds());
        assertEquals(1, updated.getChildAgents().size());
    }
}
