package com.ruoyi.cloudbox.live;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

/**
 * 动作流的契约:面板靠 seq 增量取、靠返回值里的坐标画光标,
 * 任何一条坏了,面板上的表现都是「画面自己跳,看不出 agent 干了什么」。
 */
class LiveActivityTest
{
    private static LiveActivity activity()
    {
        return new LiveActivity(1280, 800);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> actions(Map<String, Object> page)
    {
        return (List<Map<String, Object>>) page.get("actions");
    }

    @Test
    void clickUsesResolvedPointFromResultNotArgs()
    {
        LiveActivity activity = activity();
        // selector 点击:参数里没有坐标,落点只在返回值里
        activity.onToolDone("vmClick", Map.of("selector", "button.ok"),
                "{\"status\":\"ok\",\"x\":640,\"y\":420,\"text\":\"登录/注册\"}");

        Map<String, Object> action = actions(activity.since(0)).get(0);
        assertEquals("browser", action.get("source"));
        assertEquals("click", action.get("type"));
        assertEquals(640, action.get("x"));
        assertEquals(420, action.get("y"));
        assertEquals("登录/注册", action.get("label"));
    }

    @Test
    void fillRecordsCharCountButNeverTheText()
    {
        LiveActivity activity = activity();
        activity.onToolDone("vmFill", Map.of("selector", "#pwd", "text", "hunter2"),
                "{\"status\":\"ok\",\"chars\":7,\"submitted\":false,\"x\":300,\"y\":200}");

        Map<String, Object> action = actions(activity.since(0)).get(0);
        assertEquals(7, action.get("chars"));
        assertFalse(action.containsValue("hunter2"), "输入原文不能经无鉴权的面板端点流出");
    }

    @Test
    void scrollIsDrawnAtViewportCenter()
    {
        LiveActivity activity = activity();
        activity.onToolDone("vmScroll", Map.of("dy", -300), "{\"status\":\"ok\"}");

        Map<String, Object> action = actions(activity.since(0)).get(0);
        assertEquals(640, action.get("x"));
        assertEquals(400, action.get("y"));
        assertEquals(-300, action.get("dy"));
    }

    @Test
    void slowToolsAreRecordedWhenTheyStart()
    {
        LiveActivity activity = activity();
        // 导航要等 load:等返回再画,人早就看着画面干等了
        activity.onToolStart("vmNavigate", Map.of("url", "https://www.example.com/a"));
        activity.onToolDone("vmNavigate", Map.of("url", "https://www.example.com/a"),
                "{\"status\":\"ok\",\"loaded\":true}");

        List<Map<String, Object>> recorded = actions(activity.since(0));
        assertEquals(1, recorded.size(), "导航只在开始时记一次,返回时不重复");
        assertEquals("navigate", recorded.get(0).get("type"));
        assertEquals("https://www.example.com/a", recorded.get(0).get("url"));
    }

    @Test
    void desktopToolsAreTaggedWithDesktopSource()
    {
        LiveActivity activity = activity();
        activity.onToolDone("vmDesktopClick", Map.of("x", 10, "y", 20),
                "{\"status\":\"ok\",\"x\":10,\"y\":20,\"button\":\"left\"}");

        assertEquals("desktop", actions(activity.since(0)).get(0).get("source"));
    }

    @Test
    void sinceReturnsOnlyNewerActions()
    {
        LiveActivity activity = activity();
        activity.onToolDone("vmKey", Map.of("key", "Enter"), "{}");
        long seen = (long) activity.since(0).get("seq");
        activity.onToolDone("vmKey", Map.of("key", "Escape"), "{}");

        List<Map<String, Object>> fresh = actions(activity.since(seen));
        assertEquals(1, fresh.size());
        assertEquals("Escape", fresh.get(0).get("key"));
    }

    @Test
    void firstPollGetsOnlyTheLatestActionNotTheBacklog()
    {
        LiveActivity activity = activity();
        for (int i = 0; i < 5; i++)
        {
            activity.onToolDone("vmKey", Map.of("key", "Tab"), "{}");
        }

        List<Map<String, Object>> first = actions(activity.since(-1));
        assertEquals(1, first.size(), "首次打开只用最新一条摆光标,不重演积压");
        assertEquals(5L, first.get(0).get("seq"));
    }

    @Test
    void bufferIsBounded()
    {
        LiveActivity activity = activity();
        for (int i = 0; i < LiveActivity.CAPACITY + 10; i++)
        {
            activity.onToolDone("vmKey", Map.of("key", "Tab"), "{}");
        }

        assertEquals(LiveActivity.CAPACITY, actions(activity.since(0)).size());
    }

    @Test
    void streamIdDiffersPerProcessSoPanelCanDetectRestart()
    {
        assertNotEquals(activity().since(0).get("stream"), activity().since(0).get("stream"));
    }

    @Test
    void malformedResultStillRecordsWithoutThrowing()
    {
        LiveActivity activity = activity();
        activity.onToolDone("vmClick", Map.of(), "not-json");

        Map<String, Object> action = actions(activity.since(0)).get(0);
        assertEquals("click", action.get("type"));
        assertFalse(action.containsKey("x"), "没有落点就不带坐标,面板据此只亮标签不画光标");
    }

    @Test
    void longLabelsAreTruncated()
    {
        LiveActivity activity = activity();
        activity.onToolDone("vmClick", Map.of(),
                "{\"x\":1,\"y\":1,\"text\":\"" + "很".repeat(100) + "\"}");

        String label = (String) actions(activity.since(0)).get(0).get("label");
        assertTrue(label.length() <= LiveActivity.LABEL_MAX + 1);
    }
}
