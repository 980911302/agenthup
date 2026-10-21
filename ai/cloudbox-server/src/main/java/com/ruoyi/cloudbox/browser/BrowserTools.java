package com.ruoyi.cloudbox.browser;

import java.util.ArrayList;
import java.util.List;

import org.springframework.ai.tool.ToolCallback;

import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.cloudbox.ToolCallbackAdapter;

/**
 * 浏览器工具集(8 个,统一 {@code vm} 前缀)。
 *
 * <p><b>为什么必须带前缀</b>:浏览器插件已经把 {@code click} / {@code navigate} /
 * {@code readPage} / {@code scroll} / {@code pressKey} / {@code waitFor} 注册为渠道工具。
 * {@code ai_tool.tool_code} 是唯一键、Registry 是 last-write-wins —— 同名会被互相覆盖,
 * 模型看到的描述也会串。{@code vm} 前缀让「云端浏览器」与「用户浏览器」两套工具共存,
 * 由模型按语义自己选。
 *
 * <p><b>描述写给模型看</b>:每条都写清「什么时候该用、失败时怎么办」,不写实现细节。
 * GUI 工具最大的坑是模型拿一次失败就不再尝试,所以错误文案里都带了下一步动作。
 */
public final class BrowserTools
{
    private BrowserTools()
    {
    }

    public static List<ToolCallback> all(BrowserSession session)
    {
        List<ToolCallback> tools = new ArrayList<>();

        tools.add(ToolCallbackAdapter.of("vmNavigate",
                "在云电脑的浏览器里打开一个网址。这是所有网页操作的第一步;页面已在别处打开时也可用它跳转。"
                        + "返回最终 URL、标题与是否真正等到 load 事件。若返回 loaded=false,说明页面还在加载,"
                        + "接着用 vmWaitFor 等你要的元素,不要立刻重试导航。",
                """
                {"type":"object","properties":{
                  "url":{"type":"string","description":"完整网址;不带协议时自动补 https://"},
                  "timeoutMs":{"type":"integer","description":"等待加载的上限毫秒,默认取服务端配置(25s),超出会被压到该上限"}
                },"required":["url"]}""",
                args -> {
                    JSONObject result = session.navigate(args.getString("url"),
                            args.getLong("timeoutMs"));
                    return result.toJSONString();
                }));

        tools.add(ToolCallbackAdapter.of("vmClick",
                "点击页面元素。优先用 selector(推荐,稳定):会先把元素滚到视口中央,再发真实鼠标事件,"
                        + "能穿过遮挡层与受控组件。selector 匹配多个时用 index 指定第几个(从 0 开始)。"
                        + "只有在元素没有可用选择器时才用 x/y 坐标。",
                """
                {"type":"object","properties":{
                  "selector":{"type":"string","description":"CSS 选择器,如 button.submit 或 [data-testid=ok]"},
                  "index":{"type":"integer","description":"selector 匹配多个时的下标,从 0 开始,默认 0"},
                  "x":{"type":"integer","description":"视口坐标,与 y 一起使用;给了 selector 时忽略"},
                  "y":{"type":"integer","description":"视口坐标,与 x 一起使用"},
                  "button":{"type":"string","enum":["left","right","middle"],"description":"鼠标键,默认 left"}
                }}""",
                args -> session.click(args).toJSONString()));

        tools.add(ToolCallbackAdapter.of("vmFill",
                "往输入框填内容。会先聚焦、清空原值,再以真实输入通道写入(触发 input/change,"
                        + "React/Vue 受控组件才认)。submit=true 时填完直接回车提交。"
                        + "要往 contenteditable 富文本框里写,同样用这个工具。",
                """
                {"type":"object","properties":{
                  "selector":{"type":"string","description":"输入框的 CSS 选择器"},
                  "text":{"type":"string","description":"要填入的文本;空串表示只清空"},
                  "submit":{"type":"boolean","description":"填完是否按回车提交,默认 false"}
                },"required":["selector"]}""",
                args -> session.fill(args).toJSONString()));

        tools.add(ToolCallbackAdapter.of("vmReadPage",
                "读页面内容。默认读整页可见文本(document.body.innerText);给 selector 只读该元素。"
                        + "mode=html 拿 outerHTML,用于分析结构或提取属性。超长内容保留头尾并注明截断字符数。"
                        + "要判断「操作是否成功」时,读关键区域比截图更可靠也更省。",
                """
                {"type":"object","properties":{
                  "selector":{"type":"string","description":"只读该元素;省略则读整页"},
                  "mode":{"type":"string","enum":["text","html"],"description":"text=可见文本(默认),html=outerHTML"},
                  "maxChars":{"type":"integer","description":"截断字符数,默认 20000"}
                }}""",
                args -> session.readPage(args).toJSONString()));

        tools.add(ToolCallbackAdapter.of("vmScreenshot",
                "给当前页面截图,存进会话工作区的 outputs/。用于需要视觉判断的场合(布局错位、图表、"
                        + "验证码、只有图没有文字的内容)。注意:模型侧拿到的是路径而不是像素,"
                        + "纯文本能判断的事请优先用 vmReadPage,更便宜也更准。",
                """
                {"type":"object","properties":{
                  "fullPage":{"type":"boolean","description":"是否截整页,默认只截视口。超长页会很大,慎用"},
                  "format":{"type":"string","enum":["png","jpeg"],"description":"默认 png"},
                  "quality":{"type":"integer","description":"jpeg 质量 1-100,默认 80;png 忽略"}
                }}""",
                args -> session.screenshot(args).toJSONString()));

        tools.add(ToolCallbackAdapter.of("vmScroll",
                "滚动页面。dy 为正向下、为负向上,一般一屏 600~900。返回滚动后的新位置,"
                        + "可据此判断是否到底(位置不再变化就是到底了)。",
                """
                {"type":"object","properties":{
                  "dy":{"type":"integer","description":"纵向滚动像素,默认 600"},
                  "dx":{"type":"integer","description":"横向滚动像素,默认 0"}
                }}""",
                args -> session.scroll(args).toJSONString()));

        tools.add(ToolCallbackAdapter.of("vmKey",
                "向页面发按键。支持 Enter/Tab/Escape/Backspace/Delete/方向键/Home/End/PageUp/PageDown/Space、"
                        + "单个字符,以及 Control+a 这类组合(修饰键可用 ctrl/alt/shift/meta)。"
                        + "用于回车提交、Esc 关弹窗、Tab 切换焦点、Ctrl+A 全选。",
                """
                {"type":"object","properties":{
                  "key":{"type":"string","description":"按键描述,如 Enter、Escape、Control+a"}
                },"required":["key"]}""",
                args -> session.key(args).toJSONString()));

        tools.add(ToolCallbackAdapter.of("vmWaitFor",
                "等元素出现/消失/可见,最多等到 timeoutMs。点击或跳转之后,等目标元素真的出现再继续,"
                        + "比固定 sleep 可靠得多。超时会报明确原因,可据此判断是页面没加载还是选择器写错了。",
                """
                {"type":"object","properties":{
                  "selector":{"type":"string","description":"要等待的 CSS 选择器"},
                  "state":{"type":"string","enum":["visible","present","gone"],"description":"visible=可见(默认),present=在 DOM 中,gone=消失"},
                  "timeoutMs":{"type":"integer","description":"最长等待毫秒,默认 10000"}
                },"required":["selector"]}""",
                args -> session.waitFor(args).toJSONString()));

        return List.copyOf(tools);
    }
}
