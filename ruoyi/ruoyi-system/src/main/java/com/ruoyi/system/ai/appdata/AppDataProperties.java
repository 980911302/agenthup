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
}
