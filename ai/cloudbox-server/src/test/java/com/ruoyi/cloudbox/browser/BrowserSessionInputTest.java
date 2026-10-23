package com.ruoyi.cloudbox.browser;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.cloudbox.CloudboxProperties;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.system.tool.AiToolProperties;

/**
 * 面板右键菜单用到的几种输入:只钉 CDP 调用序列,不连 Chromium。
 *
 * <p>右键那条最要紧:监听必须先挂、再按右键、最后读结果 —— 顺序一乱,
 * 原生菜单就拦不住(挂在云电脑屏幕上关不掉),面板也判断不了页面有没有自己的菜单。
 */
class BrowserSessionInputTest
{
    private static final String HOOK = "addEventListener('contextmenu'";
    private static final String HANDLED = "window.__cloudboxContextMenu === true";

    private CdpClient cdp;
    private BrowserSession session;

    @BeforeEach
    void setUp()
    {
        cdp = mock(CdpClient.class);
        session = new BrowserSession(cdp, new CloudboxProperties(), new AiToolProperties());
    }

    private static JSONObject input(String type)
    {
        JSONObject args = new JSONObject();
        args.put("type", type);
        return args;
    }

    private static JSONObject input(String type, int x, int y)
    {
        JSONObject args = input(type);
        args.put("x", x);
        args.put("y", y);
        return args;
    }

    @Test
    void contextMenuHooksBeforeRightClickThenReportsWhetherPageHandledIt()
    {
        when(cdp.evaluate(eq(HANDLED), anyLong())).thenReturn(Boolean.FALSE);

        JSONObject out = session.input(input("contextmenu", 100, 200));

        assertEquals(Boolean.FALSE, out.getBoolean("pageMenu"), "页面没处理:面板出自己的菜单");
        InOrder order = inOrder(cdp);
        order.verify(cdp).evaluate(contains(HOOK), anyLong());
        ArgumentCaptor<JSONObject> events = ArgumentCaptor.forClass(JSONObject.class);
        order.verify(cdp, times(3)).send(eq("Input.dispatchMouseEvent"), events.capture(), anyLong());
        order.verify(cdp).evaluate(eq(HANDLED), anyLong());

        List<JSONObject> sent = events.getAllValues();
        assertEquals("mouseMoved", sent.get(0).getString("type"));
        assertEquals("mousePressed", sent.get(1).getString("type"));
        assertEquals("right", sent.get(1).getString("button"));
        assertEquals(2, sent.get(1).getIntValue("buttons"), "右键的按下掩码是 2");
        assertEquals("mouseReleased", sent.get(2).getString("type"));
        assertEquals(100, sent.get(1).getIntValue("x"));
        assertEquals(200, sent.get(1).getIntValue("y"));
    }

    @Test
    void contextMenuReportsPageMenuWhenPageHandledIt()
    {
        when(cdp.evaluate(eq(HANDLED), anyLong())).thenReturn(Boolean.TRUE);

        assertTrue(session.input(input("contextmenu", 1, 1)).getBoolean("pageMenu"),
                "页面自己画了菜单(截图里看得见),面板就不该再叠一层");
    }

    @Test
    void backNavigatesToPreviousHistoryEntry()
    {
        when(cdp.send(eq("Page.getNavigationHistory"), any(), anyLong())).thenReturn(
                JSON.parseObject("{\"currentIndex\":1,\"entries\":[{\"id\":10},{\"id\":11}]}"));

        session.input(input("back"));

        ArgumentCaptor<JSONObject> params = ArgumentCaptor.forClass(JSONObject.class);
        verify(cdp).send(eq("Page.navigateToHistoryEntry"), params.capture(), anyLong());
        assertEquals(10, params.getValue().getIntValue("entryId"));
    }

    @Test
    void backOnFirstPageFailsWithReasonInsteadOfSilentlyDoingNothing()
    {
        when(cdp.send(eq("Page.getNavigationHistory"), any(), anyLong())).thenReturn(
                JSON.parseObject("{\"currentIndex\":0,\"entries\":[{\"id\":10}]}"));

        ServiceException e = assertThrows(ServiceException.class, () -> session.input(input("back")));
        assertTrue(e.getMessage().contains("没有可后退"));
        verify(cdp, never()).send(eq("Page.navigateToHistoryEntry"), any(), anyLong());
    }

    @Test
    void forwardOnLastPageFails()
    {
        when(cdp.send(eq("Page.getNavigationHistory"), any(), anyLong())).thenReturn(
                JSON.parseObject("{\"currentIndex\":1,\"entries\":[{\"id\":10},{\"id\":11}]}"));

        ServiceException e = assertThrows(ServiceException.class, () -> session.input(input("forward")));
        assertTrue(e.getMessage().contains("没有可前进"));
    }

    @Test
    void reloadUsesPageReloadNotAKeystroke()
    {
        session.input(input("reload"));

        verify(cdp).send(eq("Page.reload"), any(), anyLong());
        verify(cdp, never()).send(eq("Input.dispatchKeyEvent"), any(), anyLong());
    }

    @Test
    void copyReturnsSelectedText()
    {
        when(cdp.evaluate(contains("getSelection"), anyLong())).thenReturn("选中的字");

        assertEquals("选中的字", session.input(input("copy")).getString("text"));
    }

    @Test
    void copyWithNothingSelectedReturnsEmptyText()
    {
        JSONObject out = session.input(input("copy"));

        assertEquals("", out.getString("text"));
        assertFalse(out.containsKey("error"));
    }

    /**
     * 悬停(没按下)也走 mousemove:buttons=0 时必须派发成 mouseMoved + button=none,
     * 否则页面会把这次移动当成「按着左键在拖」,悬停一变拖选。
     */
    @Test
    void hoverMoveDispatchesMouseMovedWithoutButtons()
    {
        JSONObject args = input("mousemove", 320, 240);
        args.put("buttons", 0);

        session.input(args);

        ArgumentCaptor<JSONObject> event = ArgumentCaptor.forClass(JSONObject.class);
        verify(cdp).send(eq("Input.dispatchMouseEvent"), event.capture(), anyLong());
        assertEquals("mouseMoved", event.getValue().getString("type"));
        assertEquals("none", event.getValue().getString("button"));
        assertEquals(0, event.getValue().getIntValue("buttons"));
        assertEquals(320, event.getValue().getIntValue("x"));
        assertEquals(240, event.getValue().getIntValue("y"));
    }

    /** 面板靠它把本机光标换成手型/竖线:只回形状字符串,不回 url() */
    @Test
    void cursorReportsComputedCursorStyleAtPoint()
    {
        when(cdp.evaluate(contains("elementFromPoint"), anyLong())).thenReturn("pointer");

        assertEquals("pointer", session.input(input("cursor", 10, 20)).getString("cursor"));
    }

    @Test
    void cursorWithoutElementFallsBackToDefault()
    {
        when(cdp.evaluate(contains("elementFromPoint"), anyLong())).thenReturn(null);

        assertEquals("default", session.input(input("cursor", 10, 20)).getString("cursor"));
    }
}
