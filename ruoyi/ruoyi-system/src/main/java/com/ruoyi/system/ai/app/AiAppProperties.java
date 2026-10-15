package com.ruoyi.system.ai.app;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 「应用」线配置,前缀 {@code ruoyi.ai.app}。
 *
 * <p>目前只放应用模版包的落盘根目录;应用创建/工作区/托管等后续配置也归到这里。
 * 模板包是平台级只读资产,与用户数据无关,所以不走对象存储(S3 那套是用户文件)。
 *
 * @author ruoyi
 */
@Component
@ConfigurationProperties(prefix = "ruoyi.ai.app")
public class AiAppProperties
{
    /**
     * 应用模版包落盘根目录,上传的 zip 按 {@code {root}/{templateId}/package.zip} 存放。
     *
     * <p>不要留空:留空会回退到 {@code {ruoyi.profile}/ai-app-templates},而 {@code ruoyi.profile}
     * 被 {@code /profile/**} 静态映射且 GET 免鉴权(SecurityConfig),模版包会变成匿名可下载。
     * 多实例生产环境必须指向共享持久卷。
     */
    private String templateRoot = "";

    public String getTemplateRoot()
    {
        return templateRoot;
    }

    public void setTemplateRoot(String templateRoot)
    {
        this.templateRoot = templateRoot;
    }
}
