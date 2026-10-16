package com.ruoyi.system.ai.app;

import java.util.ArrayList;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 应用发布配置,前缀 {@code ruoyi.ai.app.publish}。
 *
 * <p>「发布」= 把构建产物(工作区 {@code app/dist})复制到 {@code root} 下的域名目录,
 * 再由网关域名({@code {前缀}.{domain-suffix}}){@code → /prod-api/ai/app/site/} 反代回
 * 本服务提供静态文件。网关侧只需一次性配一个泛域名站点(见 docs/应用模块.md §「发布」),
 * 每次发布不再动 nginx。
 *
 * <p>默认 {@code enabled=false}:没配网关的环境不要暴露这个入口,调用时直接给出明确报错。
 *
 * @author ruoyi
 */
@Component
@ConfigurationProperties(prefix = "ruoyi.ai.app.publish")
public class AiAppPublishProperties
{
    /** 总开关。false 时发布/下线接口直接报「未启用」,不影响预览等既有能力。 */
    private boolean enabled = false;

    /**
     * 发布根目录(绝对路径或相对进程工作目录)。
     *
     * <p>刻意不放在 {@code ruoyi.profile}({@code /profile/**} 被静态映射且 GET 免鉴权):
     * 发布产物本身就是给公网看的,但它必须走本服务的域名解析与 404 语义,而不是被当静态目录裸奔。
     * 多实例生产环境要指向共享持久卷(与 workspace-root 同一块盘更省事)。
     */
    private String root = "./agent-java/ai/published";

    /** 固定域名后缀;用户只填前缀,完整域名 = {前缀}.{domain-suffix} */
    private String domainSuffix = "zhanglinlin.top";

    /** 对外访问协议(网关已配 HTTPS 时保持 https) */
    private String publicScheme = "https";

    /** 单用户最多可发布的域名数(含所有应用) */
    private int maxPerUser = 5;

    /** 域名前缀长度下限 */
    private int minSubdomainLength = 3;

    /** 域名前缀长度上限(DNS 单个 label 上限 63,这里留窄一点更可控) */
    private int maxSubdomainLength = 40;

    /**
     * 保留前缀(不允许发布占用)。
     *
     * <p>这些名字要么是基础设施(www/api/ns/mail/cdn),要么平台自己用(oauth2 是 Keycloak
     * 入口),要么以后八成要用(admin/app/test/dev)。占用它们是不可逆的品牌/配置风险,
     * 一律先在平台侧挡住。
     */
    private List<String> reservedSubdomains = new ArrayList<>(List.of(
            "www", "wwww", "admin", "api", "app", "apps", "oauth2", "auth", "login", "sso",
            "mail", "smtp", "imap", "pop", "ns", "ns1", "ns2", "dns", "mx", "cdn", "static",
            "assets", "img", "images", "file", "files", "download", "downloads", "ftp", "sftp",
            "test", "dev", "staging", "demo", "beta", "alpha", "internal", "intranet", "vpn",
            "monitor", "status", "grafana", "jenkins", "git", "gitlab", "mysql", "redis", "db"));

    /**
     * 发布后是否做一次可达性探测。
     *
     * <p>探测走网关而不是公网域名:平台机在 NAT 后面,公网域名回环未必通,而
     * {@code http://{网关}/{路径} + Host: {域名}} 恰好覆盖「网关路由 → 反代 → 本服务 → 文件」
     * 这条真正会出问题的链路(证书由一次性泛域名证书覆盖,不在每次发布的校验范围)。
     */
    private boolean verifyEnabled = true;

    /** 探测目标网关地址(形如 {@code http://10.72.121.209}),留空则跳过探测 */
    private String verifyBaseUrl = "";

    /** 探测超时毫秒 */
    private int verifyTimeoutMs = 3000;

    public boolean isEnabled()
    {
        return enabled;
    }

    public void setEnabled(boolean enabled)
    {
        this.enabled = enabled;
    }

    public String getRoot()
    {
        return root;
    }

    public void setRoot(String root)
    {
        this.root = root;
    }

    public String getDomainSuffix()
    {
        return domainSuffix;
    }

    public void setDomainSuffix(String domainSuffix)
    {
        this.domainSuffix = domainSuffix;
    }

    public String getPublicScheme()
    {
        return publicScheme;
    }

    public void setPublicScheme(String publicScheme)
    {
        this.publicScheme = publicScheme;
    }

    public int getMaxPerUser()
    {
        return maxPerUser;
    }

    public void setMaxPerUser(int maxPerUser)
    {
        this.maxPerUser = maxPerUser;
    }

    public int getMinSubdomainLength()
    {
        return minSubdomainLength;
    }

    public void setMinSubdomainLength(int minSubdomainLength)
    {
        this.minSubdomainLength = minSubdomainLength;
    }

    public int getMaxSubdomainLength()
    {
        return maxSubdomainLength;
    }

    public void setMaxSubdomainLength(int maxSubdomainLength)
    {
        this.maxSubdomainLength = maxSubdomainLength;
    }

    public List<String> getReservedSubdomains()
    {
        return reservedSubdomains;
    }

    public void setReservedSubdomains(List<String> reservedSubdomains)
    {
        this.reservedSubdomains = reservedSubdomains;
    }

    public boolean isVerifyEnabled()
    {
        return verifyEnabled;
    }

    public void setVerifyEnabled(boolean verifyEnabled)
    {
        this.verifyEnabled = verifyEnabled;
    }

    public String getVerifyBaseUrl()
    {
        return verifyBaseUrl;
    }

    public void setVerifyBaseUrl(String verifyBaseUrl)
    {
        this.verifyBaseUrl = verifyBaseUrl;
    }

    public int getVerifyTimeoutMs()
    {
        return verifyTimeoutMs;
    }

    public void setVerifyTimeoutMs(int verifyTimeoutMs)
    {
        this.verifyTimeoutMs = verifyTimeoutMs;
    }
}
