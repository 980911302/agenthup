package com.ruoyi.cloudbox;

import java.util.ArrayList;
import java.util.List;

import org.springframework.ai.tool.ToolCallback;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.ruoyi.cloudbox.browser.BrowserSession;
import com.ruoyi.cloudbox.browser.BrowserTools;
import com.ruoyi.cloudbox.browser.CdpClient;
import com.ruoyi.cloudbox.desktop.DesktopTools;
import com.ruoyi.cloudbox.live.BrowserScreencast;
import com.ruoyi.cloudbox.live.CdpScreencastDriver;
import com.ruoyi.cloudbox.live.LiveActivity;
import com.ruoyi.system.tool.AiToolProperties;

/**
 * 装配云电脑的工具集。
 *
 * <p><b>与 tool-mcp-server 的取舍一致</b>:工具类不依赖 Spring 上下文(单测里
 * {@code new Xxx(props)} 就能构造),这里手动 new,不扫描 {@code com.ruoyi.system} ——
 * 否则会把几百个 Service/Mapper 的 {@code @Component} 一起拉进来。
 *
 * <p><b>桌面组可关</b>:没有 X11 的节点(纯 headless 沙箱)把
 * {@code ruoyi.ai.cloudbox.desktop.enabled} 设 false,浏览器工具照常可用。
 */
@Configuration
public class GuiToolBeans
{
    /**
     * CDP 客户端整个进程共用一个:它内部维护「当前页面」的 WebSocket 与事件表,
     * 每次请求新建连接会让事件等待全部失效。
     */
    @Bean(destroyMethod = "close")
    public CdpClient cdpClient(CloudboxProperties props)
    {
        return new CdpClient(props.getBrowser().getCdpUrl(),
                props.getBrowser().getConnectTimeoutMs());
    }

    @Bean
    public BrowserSession browserSession(CdpClient cdpClient,
                                         CloudboxProperties props,
                                         AiToolProperties aiToolProperties)
    {
        return new BrowserSession(cdpClient, props, aiToolProperties);
    }

    @Bean
    public DesktopTools desktopTools(AiToolProperties aiToolProperties, CloudboxProperties props)
    {
        return new DesktopTools(aiToolProperties, props);
    }

    /**
     * agent 动作流:MCP 边界写、面板的 {@code /live/activity} 读。
     * 整个进程一份 —— 一张页面、一块屏幕,动作本来就只有一条时间线。
     */
    @Bean
    public LiveActivity liveActivity(CloudboxProperties props)
    {
        return new LiveActivity(props.getBrowser().getViewportWidth(),
                props.getBrowser().getViewportHeight());
    }

    /**
     * 浏览器画面的实时流({@code /live/stream})。整个进程一路 screencast、观看者共享 ——
     * 与 CdpClient 共用同一条连接,ack 走它的发送锁。停机走 SmartLifecycle,先于 Web 服务器
     * 的优雅停机把流连接放掉。
     */
    @Bean
    public BrowserScreencast browserScreencast(BrowserSession browserSession, CloudboxProperties props)
    {
        return new BrowserScreencast(
                new CdpScreencastDriver(browserSession, props.getBrowser().getActionTimeoutMs()),
                BrowserScreencast.Options.from(props));
    }

    @Bean
    public List<ToolCallback> guiToolCallbacks(BrowserSession browserSession,
                                               DesktopTools desktopTools,
                                               CloudboxProperties props)
    {
        List<ToolCallback> callbacks = new ArrayList<>(BrowserTools.all(browserSession));
        if (props.getDesktop().isEnabled())
        {
            callbacks.addAll(desktopTools.tools());
        }
        return List.copyOf(callbacks);
    }
}
