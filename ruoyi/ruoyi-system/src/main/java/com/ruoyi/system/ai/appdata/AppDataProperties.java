package com.ruoyi.system.ai.appdata;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 应用数据层控制面配置,前缀 {@code ruoyi.ai.app-data}。
 *
 * <p>数据面(浏览器 → nginx → PostgREST → Postgres)部署在 {@code deploy/supabase/},
 * 配置在部署栈的 .env 里;这里只放控制面(Java)连库与签发令牌需要的参数。
 *
 * <p>默认 {@code enabled=false}:大多数环境没有这套栈,未启用时相关调用直接给出
 * 明确报错,而不是等到 SQL 连接失败。部署文档见 deploy/supabase/README.md,
 * 隔离模型与接口设计见 docs/应用数据层设计.md。
 *
 * @author ruoyi
 */
@Component
@ConfigurationProperties(prefix = "ruoyi.ai.app-data")
public class AppDataProperties
{
    /** 总开关。false 时 AppDataService 的供给/DDL/令牌调用都会抛「未启用」错误。 */
    private boolean enabled = false;

    /** 控制面 JDBC 连接(仅本机/内网可达,Postgres 不对公网暴露) */
    private String jdbcUrl = "jdbc:postgresql://127.0.0.1:5433/postgres";

    /** 控制面连接用户。需要 CREATE SCHEMA / CREATE ROLE / GRANT 权限,默认 postgres。 */
    private String username = "postgres";

    /** 控制面连接口令 */
    private String password = "";

    /**
     * 应用令牌签名密钥(HS256)。
     * <p><b>必须与部署栈 .env 的 APP_DATA_JWT_SECRET 完全一致</b>,且 >= 32 字符
     * (HS256 的密钥长度要求,短于此 PostgREST 会拒收)。
     */
    private String jwtSecret = "";

    /**
     * 应用令牌有效期秒数,默认 2 小时。
     * <p>撤销策略就靠短有效期:过期后由宿主(平台前端)向控制面重新获取,
     * 应用侧不长期持有。
     */
    private long tokenTtlSeconds = 7200L;

    /**
     * 应用侧访问数据面的公开地址(浏览器用它拼表请求,如 {@code /app-data/notes})。
     *
     * <p>生产通常走 nginx 同源反代到 PostgREST({@code location /app-data/ → rest:3000});
     * 前端联调可配成 {@code http://127.0.0.1:3100}。会随应用令牌一起下发给应用。
     */
    private String publicUrl = "/app-data";

    /**
     * PostgREST 的**内部**地址,平台服务端代打数据面时用(不下发给浏览器)。
     *
     * <p>与 {@link #publicUrl} 的区别:那个是浏览器用的、通常是同源相对路径;这个是
     * 平台进程能直连的绝对地址(容器网络里是服务名,宿主机是 127.0.0.1:3100)。
     * 已发布站点的只读数据代理走它 —— 所以 PostgREST 仍然不必对公网暴露。
     */
    private String internalUrl = "http://127.0.0.1:3100";

    /**
     * 已发布到公网的站点能否访问自己的应用数据(读写),默认开。
     *
     * <p>开着时公网页请求同源的 {@code /app-data/**},平台按请求 Host 认出是哪个应用,
     * 用该应用的公网角色代打 PostgREST。增删改查都放行。
     *
     * <p><b>平台这一层不做人的鉴权</b>:公网请求没有平台身份,所以拿到链接的任何人
     * 都能读、也能改这个应用的数据。这是刻意的 —— 想限制谁能动,由**应用自己**实现
     * (自建用户表与登录,同 Supabase anon key 那套路子)。
     *
     * <p>不接受这个前提就关掉(公网页会退回「没有拿到宿主上下文」),
     * 改用发布弹层里的内部协作链接 —— 那条路要平台登录,读写都正常。
     */
    private boolean publicAccessEnabled = true;

    /**
     * 公网站点令牌有效期秒数,默认 120。
     *
     * <p>它只在平台进程内存活(签出来就立刻用于一次代理请求),不经过浏览器,
     * 所以可以取得很短;短到即使在日志里漏出来也基本没有利用窗口。
     */
    private long publicTokenTtlSeconds = 120L;

    public boolean isEnabled()
    {
        return enabled;
    }

    public void setEnabled(boolean enabled)
    {
        this.enabled = enabled;
    }

    public String getJdbcUrl()
    {
        return jdbcUrl;
    }

    public void setJdbcUrl(String jdbcUrl)
    {
        this.jdbcUrl = jdbcUrl;
    }

    public String getUsername()
    {
        return username;
    }

    public void setUsername(String username)
    {
        this.username = username;
    }

    public String getPassword()
    {
        return password;
    }

    public void setPassword(String password)
    {
        this.password = password;
    }

    public String getJwtSecret()
    {
        return jwtSecret;
    }

    public void setJwtSecret(String jwtSecret)
    {
        this.jwtSecret = jwtSecret;
    }

    public long getTokenTtlSeconds()
    {
        return tokenTtlSeconds;
    }

    public void setTokenTtlSeconds(long tokenTtlSeconds)
    {
        this.tokenTtlSeconds = tokenTtlSeconds;
    }

    public String getPublicUrl()
    {
        return publicUrl;
    }

    public void setPublicUrl(String publicUrl)
    {
        this.publicUrl = publicUrl;
    }

    public String getInternalUrl()
    {
        return internalUrl;
    }

    public void setInternalUrl(String internalUrl)
    {
        this.internalUrl = internalUrl;
    }

    public boolean isPublicAccessEnabled()
    {
        return publicAccessEnabled;
    }

    public void setPublicAccessEnabled(boolean publicAccessEnabled)
    {
        this.publicAccessEnabled = publicAccessEnabled;
    }

    public long getPublicTokenTtlSeconds()
    {
        return publicTokenTtlSeconds;
    }

    public void setPublicTokenTtlSeconds(long publicTokenTtlSeconds)
    {
        this.publicTokenTtlSeconds = publicTokenTtlSeconds;
    }
}
