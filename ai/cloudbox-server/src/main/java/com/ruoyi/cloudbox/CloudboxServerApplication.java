package com.ruoyi.cloudbox;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

import com.ruoyi.system.tool.AiToolProperties;

/**
 * 云电脑节点入口 —— 只服务「GUI 操作」类工具(浏览器 + 桌面)。
 *
 * <p><b>与 tool-mcp-server 的分工</b>:bash / 文件 / 工作区端点继续由 tool-mcp-server 提供,
 * 本模块不重复实现。两个进程部署在同一台云主机、指向同一个
 * {@code ruoyi.ai.tool.workspace-root},于是:
 * <ul>
 *   <li>截图产物落在同一会话目录,工作区抽屉(经 tool-mcp-server 的 {@code /ws})直接可见</li>
 *   <li>工具名不重叠(本模块全部 {@code vm} 前缀),不会在 {@code ai_tool.tool_code}
 *       上把插件的渠道工具顶掉</li>
 * </ul>
 *
 * <p><b>为什么能零数据库启动</b>:与 tool-mcp-server 同理 —— 工具类由
 * {@link GuiToolBeans} 手动 new,不扫描 {@code com.ruoyi.system}(否则会把几百个
 * {@code @Component} Service/Mapper 拉进来),数据/缓存/定时自动配置在
 * application.yml 里整体排除。
 *
 * @author ruoyi
 */
@SpringBootApplication
@EnableConfigurationProperties({ AiToolProperties.class, CloudboxProperties.class })
public class CloudboxServerApplication
{
    public static void main(String[] args)
    {
        SpringApplication.run(CloudboxServerApplication.class, args);
    }
}
