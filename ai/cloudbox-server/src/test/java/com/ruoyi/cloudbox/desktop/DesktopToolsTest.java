package com.ruoyi.cloudbox.desktop;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.alibaba.fastjson2.JSONObject;

/**
 * 桌面档输入的命令拼装:不跑 xdotool,只钉命令行。
 *
 * <p>xdotool 的 mousedown/mouseup 落在「鼠标此刻所在处」—— 不先移过去,面板上点哪儿都会
 * 按在上一次鼠标停的地方(右键菜单弹在任务栏上)。
 */
class DesktopToolsTest
{
    @Test
    void pressMovesToTheClickedPointFirst()
    {
        JSONObject args = new JSONObject();
        args.put("x", 120);
        args.put("y", 45);

        assertEquals(List.of("xdotool", "mousemove", "--sync", "120", "45", "mousedown", "3"),
                DesktopTools.atPointer("xdotool", args, "mousedown", "3"));
    }

    @Test
    void withoutCoordinatesKeepsActingWherePointerIs()
    {
        assertEquals(List.of("xdotool", "mouseup", "1"),
                DesktopTools.atPointer("xdotool", new JSONObject(), "mouseup", "1"));
    }
}
