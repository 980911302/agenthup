package com.ruoyi.system.ai.appdata;

import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 已发布站点的公网数据代理。
 *
 * <p><b>为什么要有这一层</b>:发布页是公网上的顶层页面,没有宿主 iframe,
 * 拿不到 postMessage 注入的应用上下文,于是 {@code data.ts} 直接报
 * 「没有拿到宿主上下文」—— 预览好好的、一发布就空白,根子在这。
 *
 * <p><b>为什么不把令牌注进页面</b>:令牌一旦下发,就得按它能干的事去想最坏情况,
 * 而且换权限、改作用域都要等页面重新构建。这里反过来做:令牌只在服务端存在,
 * 公网页请求同源的 {@code /app-data/**},平台按请求 Host 认出是哪个应用,
 * 现签一枚 120 秒的令牌去代打 PostgREST,再把响应透传回去。于是:
 * <ul>
 *   <li>PostgREST 不必对公网暴露,也不用配 CORS;</li>
 *   <li>页面手里那枚 appToken 是占位字符串,什么都打不开;</li>
 *   <li>应用代码一行不改 —— {@code public-url} 本来就是同源相对路径,
 *       存量应用不用重新构建就生效。</li>
 * </ul>
 *
 * <p><b>读写都放行,平台这一层不做人的鉴权</b>。公网请求没有平台身份,所以拿到链接的
 * 任何人都能增删改查这个应用的数据。这是刻意的选择:想限制谁能动,由**应用自己**
 * 实现(自建用户表与登录,同 Supabase anon key 那套路子)。不要在这里假设
 * 平台会替应用挡住什么 —— 它不会。
 *
 * <p>仍然焊死的是**作用域**,这几条与「谁能访问」无关,是防止一个站点越界动到别的应用:
 * <ul>
 *   <li>schema 由服务端按 Host 设定({@code Accept-Profile}/{@code Content-Profile}),
 *       页面怎么写都改不了;</li>
 *   <li>路径只允许单段表名,{@code rpc/} 一律拒 —— 函数可能以定义者权限运行,
 *       放开等于把作用域交给函数作者;</li>
 *   <li>角色没有 DDL 与 truncate:能改行,不能改表结构、不能清空整表。</li>
 * </ul>
 *
 * @author ruoyi
 */
@Service
public class AppPublicDataProxy
{
    private static final Logger log = LoggerFactory.getLogger(AppPublicDataProxy.class);

    /** 发布站点里数据请求的路径前缀(与 AppDataProperties.publicUrl 的默认值对应) */
    public static final String PATH_PREFIX = "app-data/";

    /** 允许访问的表名:与 AppDataService 的标识符白名单同口径 */
    private static final Pattern TABLE_PATTERN = Pattern.compile("[a-z][a-z0-9_]{0,62}");

    /** 放行的方法。PostgREST 的 CRUD 就这几个;OPTIONS 等交给容器默认处理 */
    private static final Set<String> ALLOWED_METHODS = Set.of("GET", "HEAD", "POST", "PATCH", "PUT", "DELETE");

    /** 带请求体的方法 */
    private static final Set<String> BODY_METHODS = Set.of("POST", "PATCH", "PUT");

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(3);

    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(10);

    /** 单次响应上限:公网接口,别让一次请求把整张表拖进内存 */
    private static final int MAX_BODY_BYTES = 4 * 1024 * 1024;

    /** 单次请求体上限 */
    public static final int MAX_REQUEST_BYTES = 1024 * 1024;

    private final AppDataService appDataService;

    private final AppDataProperties properties;

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(CONNECT_TIMEOUT)
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    public AppPublicDataProxy(AppDataService appDataService, AppDataProperties properties)
    {
        this.appDataService = appDataService;
        this.properties = properties;
    }

    /**
     * 给公网页注入的上下文 JSON(没有真令牌)。
     *
     * <p>{@code data.ts} 在发第一个请求之前就要上下文,拿不到直接报
     * 「没有拿到宿主上下文」——所以服务端光做代理还不够,得先把这一步喂饱。
     *
     * <p>三个值都是刻意的:
     * <ul>
     *   <li>{@code appToken} 是占位字符串,代理会忽略客户端带来的 Authorization,
     *       换上自己现签的令牌 —— 页面手里这枚什么都打不开;</li>
     *   <li>{@code apiBase} 固定同源 {@code /app-data},<b>不跟 publicUrl 走</b>:
     *       那个值在联调环境可能被配成 PostgREST 的绝对地址,公网页照着打就绕过了
     *       代理(也连不上);</li>
     *   <li>{@code profile} 给上只是为了满足 data.ts 的完整性校验,
     *       真正决定 schema 的是代理自己设的 Accept-Profile / Content-Profile。</li>
     * </ul>
     */
    public String publicContextJson(long appId)
    {
        return "{\"appId\":\"" + appId + "\""
                + ",\"apiBase\":\"/" + PATH_PREFIX.substring(0, PATH_PREFIX.length() - 1) + "\""
                + ",\"appToken\":\"public\""
                + ",\"profile\":\"" + AppDataService.schemaName(appId) + "\"}";
    }

    /** 这个请求路径是不是发给数据面的(而不是要静态文件) */
    public static boolean isDataPath(String relativePath)
    {
        return relativePath != null && relativePath.startsWith(PATH_PREFIX);
    }

    /** 公网数据访问是否可用(总开关 + 数据层本身是否启用) */
    public boolean enabled()
    {
        return properties.isEnabled() && properties.isPublicAccessEnabled();
    }

    /**
     * 代打一次 PostgREST 请求。
     *
     * @param appId        按发布域名解析出的应用
     * @param method       HTTP 方法(大写)
     * @param relativePath 站点内相对路径,形如 {@code app-data/notes}
     * @param query        原样透传的查询串(PostgREST 的 select/order/limit/过滤都在这里),可空
     * @param body         请求体,仅写方法有;可空
     * @param prefer       客户端的 {@code Prefer} 头,原样带上 —— data.ts 用
     *                     {@code return=representation} 取回写入后的行,丢了它插入就拿不到 id
     * @return 可直接写回客户端的响应;上游不可用时返回 502 语义的结果
     */
    public ProxyResponse forward(long appId, String method, String relativePath, String query,
            byte[] body, String prefer)
    {
        String verb = method == null ? "" : method.toUpperCase(Locale.ROOT);
        if (!ALLOWED_METHODS.contains(verb))
        {
            return ProxyResponse.error(405, "不支持的方法: " + verb);
        }
        String table = relativePath.substring(PATH_PREFIX.length());
        // 去掉可能的尾斜杠;再有一层路径(rpc/xxx)就不是单段表名,直接拒
        if (table.endsWith("/"))
        {
            table = table.substring(0, table.length() - 1);
        }
        if (!TABLE_PATTERN.matcher(table).matches())
        {
            return ProxyResponse.error(404, "没有这张表");
        }
        URI target;
        try
        {
            String base = properties.getInternalUrl().replaceAll("/+$", "");
            target = new URI(base + "/" + table + (query == null || query.isBlank() ? "" : "?" + query));
        }
        catch (URISyntaxException e)
        {
            return ProxyResponse.error(400, "查询参数非法");
        }
        String token;
        try
        {
            token = appDataService.mintPublicToken(appId).token();
        }
        catch (RuntimeException e)
        {
            log.warn("签发公网站点令牌失败: appId={} cause={}", appId, e.getMessage());
            return ProxyResponse.error(503, "数据服务暂不可用");
        }
        boolean write = BODY_METHODS.contains(verb);
        try
        {
            HttpRequest.BodyPublisher payload = body == null || body.length == 0
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofByteArray(body);
            HttpRequest.Builder builder = HttpRequest.newBuilder(target)
                    .timeout(REQUEST_TIMEOUT)
                    .header("Authorization", "Bearer " + token)
                    .header("Accept", "application/json")
                    .method(verb, payload);
            // schema 由服务端焊死:公网请求无论怎么写都只能落在自己这个应用的 schema。
            // 读看 Accept-Profile、写看 Content-Profile,PostgREST 认的是两个不同的头。
            if (write || "DELETE".equals(verb))
            {
                builder.header("Content-Profile", AppDataService.schemaName(appId));
            }
            builder.header("Accept-Profile", AppDataService.schemaName(appId));
            if (body != null && body.length > 0)
            {
                builder.header("Content-Type", "application/json");
            }
            if (prefer != null && !prefer.isBlank())
            {
                builder.header("Prefer", prefer);
            }
            HttpResponse<byte[]> response = http.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
            byte[] responseBody = response.body() == null ? new byte[0] : response.body();
            if (responseBody.length > MAX_BODY_BYTES)
            {
                return ProxyResponse.error(413, "结果过大:请加 limit 分页");
            }
            String contentType = response.headers().firstValue("Content-Type")
                    .orElse("application/json; charset=utf-8");
            return new ProxyResponse(response.statusCode(), contentType, responseBody,
                    response.headers().firstValue("Content-Range").orElse(null),
                    response.headers().firstValue("Location").orElse(null),
                    response.headers().firstValue("Preference-Applied").orElse(null));
        }
        catch (java.io.IOException e)
        {
            log.warn("代理公网数据请求失败: appId={} method={} table={} cause={}",
                    appId, verb, table, e.getMessage());
            return ProxyResponse.error(502, "数据服务无响应");
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            return ProxyResponse.error(503, "请求被中断");
        }
    }

    /**
     * 可直接写回客户端的响应。
     *
     * @param contentRange      PostgREST 的分页头,应用侧靠它算总数
     * @param location          POST 新建后的资源位置
     * @param preferenceApplied PostgREST 对 Prefer 的回执
     */
    public record ProxyResponse(int status, String contentType, byte[] body,
            String contentRange, String location, String preferenceApplied)
    {
        static ProxyResponse error(int status, String message)
        {
            String json = "{\"message\":\"" + message + "\"}";
            return new ProxyResponse(status, "application/json; charset=utf-8",
                    json.getBytes(StandardCharsets.UTF_8), null, null, null);
        }
    }
}
