package com.ruoyi.system.service.impl;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.StringUtils;
import com.ruoyi.system.ai.app.AiAppPublishProperties;
import com.ruoyi.system.ai.app.AppBuildDirResolver;
import com.ruoyi.system.ai.app.AppWorkspaceService;
import com.ruoyi.system.ai.appdata.AppDataService;
import com.ruoyi.system.ai.app.AppPublishDomains;
import com.ruoyi.system.ai.app.StaticContentTypes;
import com.ruoyi.system.domain.AiApp;
import com.ruoyi.system.domain.AiAppPublish;
import com.ruoyi.system.mapper.AiAppMapper;
import com.ruoyi.system.mapper.AiAppPublishMapper;
import com.ruoyi.system.service.IAiAppPublishService;
import com.ruoyi.system.tool.WorkspaceSandbox;

/**
 * 应用发布 服务层实现。
 *
 * <p>发布流程(全部成功才算发布成功):
 * <ol>
 *   <li>属主校验 + 域名规范化(保留字/长度/中文一律在这里挡住);</li>
 *   <li>配额与域名占用校验(一个用户最多 N 个域名、一个域名只能属于一个应用);</li>
 *   <li>把 {@code app/dist} 复制到 {@code {root}/.{domain}.tmp-xxxx},<b>整目录替换</b>旧站点
 *       (先备份旧目录,替换失败回滚,保证「发布失败不会把线上站点打坏」);</li>
 *   <li>写台账(先落文件后写库:文件已就位而台账失败,重发一次即可;反之会出现「说有站点但打不开」);</li>
 *   <li>可选:从网关探一次 HTTPS(带 SNI + 证书域名校验),结论写进台账的 verify_status/message。</li>
 * </ol>
 *
 * <p>为什么是整目录替换而不是增量覆盖:增量会让上一版删掉的文件永远留在线上
 * (改过名的 chunk 越堆越多,还会被旧 index.html 引用),排查起来极难。
 *
 * @author ruoyi
 */
@Service
public class AiAppPublishServiceImpl implements IAiAppPublishService
{
    private static final Logger log = LoggerFactory.getLogger(AiAppPublishServiceImpl.class);

    /** 发布成功 */
    private static final String STATUS_SUCCEEDED = "SUCCEEDED";

    /** 发布失败(文件没换成功,台账留痕给用户看) */
    private static final String STATUS_FAILED = "FAILED";

    private static final String VERIFY_OK = "OK";

    private static final String VERIFY_FAILED = "FAILED";

    private static final String VERIFY_SKIPPED = "SKIPPED";

    /** 按键分条带加锁:同一域名/应用的并发发布只允许一个走到落地 */
    private static final int LOCK_STRIPES = 64;

    /** 资源目录(Vite 产物)带内容哈希,可以长缓存 */
    private static final String ASSET_DIR = "assets/";

    private final Object[] locks = new Object[LOCK_STRIPES];

    private final AiAppMapper aiAppMapper;

    private final AiAppPublishMapper aiAppPublishMapper;

    private final AiAppPublishProperties properties;

    private final AppBuildDirResolver appBuildDirResolver;

    private final AppDataService appDataService;

    /** 远端工作区适配;单测直接构造时为 null,走本地路径。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private AppWorkspaceService appWorkspaceService;

    public AiAppPublishServiceImpl(AiAppMapper aiAppMapper, AiAppPublishMapper aiAppPublishMapper,
            AiAppPublishProperties properties, AppBuildDirResolver appBuildDirResolver,
            AppDataService appDataService)
    {
        this.aiAppMapper = aiAppMapper;
        this.aiAppPublishMapper = aiAppPublishMapper;
        this.properties = properties;
        this.appBuildDirResolver = appBuildDirResolver;
        this.appDataService = appDataService;
        for (int i = 0; i < LOCK_STRIPES; i++)
        {
            locks[i] = new Object();
        }
    }

    @Override
    public AiAppPublish publish(Long appId, Long userId, String username, String domainInput)
    {
        requireEnabled();
        AiApp app = requireOwnedApp(appId, userId);
        String subdomain = AppPublishDomains.normalize(domainInput, properties);
        String domain = AppPublishDomains.fullDomain(subdomain, properties);

        synchronized (locks[Math.floorMod(domain.hashCode(), LOCK_STRIPES)])
        {
            AiAppPublish existing = aiAppPublishMapper.selectByAppId(appId);
            String oldDomain = existing == null ? null : existing.getDomain();
            requireDomainAvailable(domain, appId, existing, userId);

            // 公网站点角色:2026-10-19 之前供给的应用没有它,发布时补一刀。
            // 失败不挡发布 —— 站点本身能发出去,只是公网用不了数据(页面照旧报没有上下文)。
            try
            {
                appDataService.ensurePublicRole(appId);
            }
            catch (RuntimeException e)
            {
                log.warn("补建公网站点角色失败,公网站点将用不了数据: appId={} cause={}", appId, e.getMessage());
            }

            boolean remote = appWorkspaceService != null && appWorkspaceService.remoteEnabled();
            // 远端模式:先把 app/dist 拉成临时目录,后面的整目录替换逻辑原样复用
            Path staged = remote ? appWorkspaceService.stageBuildDir(app) : null;
            Path buildDir = remote ? staged : appBuildDirResolver.resolveBuildDir(app);
            CopyStat stat;
            try
            {
                stat = replaceSite(buildDir, domain);
            }
            catch (IOException e)
            {
                String message = "发布失败: " + e.getMessage();
                markFailed(existing, message, username);
                log.error("应用发布失败: appId={} domain={}", appId, domain, e);
                throw new ServiceException(message);
            }
            finally
            {
                if (staged != null)
                {
                    deleteRecursively(staged);
                }
            }

            AiAppPublish record = saveSucceeded(app, existing, subdomain, domain, stat, username);
            // 换域名发布:释放旧目录(注意要在 saveSucceeded 之后拿到旧域名,它已经被改写了)
            if (oldDomain != null && !oldDomain.equals(domain))
            {
                deleteRecursively(safeSiteDir(oldDomain));
            }
            applyVerifyResult(record, domain, username);
            log.info("应用已发布: appId={} domain={} files={} bytes={} verify={}",
                    appId, domain, stat.files(), stat.bytes(), record.getVerifyStatus());
            return record;
        }
    }

    @Override
    public AiAppPublish selectByAppId(Long appId, Long userId)
    {
        requireOwnedApp(appId, userId);
        return aiAppPublishMapper.selectByAppId(appId);
    }

    @Override
    public AiAppPublish unpublish(Long appId, Long userId, String username)
    {
        requireOwnedApp(appId, userId);
        AiAppPublish record = aiAppPublishMapper.selectByAppId(appId);
        if (record == null)
        {
            throw new ServiceException("该应用还没有发布");
        }
        // 先删台账再删文件:反过来的话,删文件成功但删行失败会留下「打不开的站点」且用户无从重试
        aiAppPublishMapper.deleteByAppId(appId);
        deleteRecursively(safeSiteDir(record.getDomain()));
        log.info("应用已下线: appId={} domain={} by={}", appId, record.getDomain(), username);
        return record;
    }

    @Override
    public void unpublishForDeletedApp(Long appId)
    {
        if (appId == null)
        {
            return;
        }
        AiAppPublish record = aiAppPublishMapper.selectByAppId(appId);
        if (record == null)
        {
            // 没发布过是常态,不是错误
            return;
        }
        aiAppPublishMapper.deleteByAppId(appId);
        deleteRecursively(safeSiteDir(record.getDomain()));
        log.info("应用已删除,发布同步下线: appId={} domain={}", appId, record.getDomain());
    }

    @Override
    public List<AiAppPublish> selectByOwner(Long userId)
    {
        return userId == null ? List.of() : aiAppPublishMapper.selectByOwner(userId);
    }

    @Override
    public void attachPublishInfo(List<AiApp> apps, Long userId)
    {
        if (apps == null || apps.isEmpty() || userId == null)
        {
            return;
        }
        Map<Long, AiAppPublish> byApp = aiAppPublishMapper.selectByOwner(userId).stream()
                .collect(Collectors.toMap(AiAppPublish::getAppId, Function.identity(), (a, b) -> a));
        for (AiApp app : apps)
        {
            app.setPublish(byApp.get(app.getAppId()));
        }
    }

    @Override
    public PublishedFile resolvePublishedFile(String host, String relativePath)
    {
        if (!properties.isEnabled())
        {
            return null;
        }
        String domain = normalizeHost(host);
        if (domain == null)
        {
            return null;
        }
        AiAppPublish record = aiAppPublishMapper.selectByDomain(domain);
        if (record == null || !STATUS_SUCCEEDED.equals(record.getStatus()))
        {
            return null;
        }
        String dirName = StringUtils.isEmpty(record.getRootPath()) ? domain : record.getRootPath();
        Path root;
        try
        {
            root = WorkspaceSandbox.resolveSafe(publishRoot(), dirName);
        }
        catch (IOException | SecurityException e)
        {
            log.warn("发布目录不可用: domain={} dir={} cause={}", domain, dirName, e.getMessage());
            return null;
        }
        Path target;
        try
        {
            target = WorkspaceSandbox.resolveSafe(root, relativePath == null ? "" : relativePath);
        }
        catch (SecurityException e)
        {
            throw new ServiceException("非法的站点路径");
        }
        catch (IOException e)
        {
            throw new ServiceException("站点文件解析失败: " + e.getMessage());
        }
        if (Files.isDirectory(target))
        {
            target = target.resolve("index.html");
        }
        if (!Files.isRegularFile(target))
        {
            // 带扩展名 = 缺失资源,老实 404;不带扩展名 = 前端路由深链,回落到首页
            if (StaticContentTypes.hasExtension(relativePath))
            {
                return null;
            }
            target = root.resolve("index.html");
            if (!Files.isRegularFile(target))
            {
                return null;
            }
        }
        try
        {
            return new PublishedFile(target, StaticContentTypes.of(target.getFileName().toString()),
                    Files.size(target), isImmutable(relativePath));
        }
        catch (IOException e)
        {
            throw new ServiceException("站点文件读取失败: " + e.getMessage());
        }
    }

    // ==================== 校验 ====================

    private void requireEnabled()
    {
        if (!properties.isEnabled())
        {
            throw new ServiceException("应用发布未启用(ruoyi.ai.app.publish.enabled)");
        }
    }

    /** 应用必须存在且属于调用者;不区分「不存在」与「不是你的」(与应用其余接口同口径) */
    private AiApp requireOwnedApp(Long appId, Long userId)
    {
        AiApp app = appId == null ? null : aiAppMapper.selectAiAppById(appId);
        if (app == null || userId == null || !userId.equals(app.getOwnerUserId()))
        {
            throw new ServiceException("应用不存在或无权访问");
        }
        return app;
    }

    /** 域名占用与配额 */
    private void requireDomainAvailable(String domain, Long appId, AiAppPublish existing, Long userId)
    {
        AiAppPublish occupied = aiAppPublishMapper.selectByDomain(domain);
        if (occupied != null && !occupied.getAppId().equals(appId))
        {
            throw new ServiceException("域名 " + domain + " 已被占用,换一个前缀吧");
        }
        if (existing == null && properties.getMaxPerUser() > 0
                && aiAppPublishMapper.countByOwner(userId) >= properties.getMaxPerUser())
        {
            throw new ServiceException("发布数量已达上限(" + properties.getMaxPerUser() + " 个):"
                    + "先下线不用的站点再发布");
        }
    }

    /**
     * 请求 Host → 已发布域名;不是本平台后缀、或格式不像域名的一律返回 null(按 404 处理)。
     */
    @Override
    public Long resolvePublishedAppId(String host)
    {
        if (!properties.isEnabled())
        {
            return null;
        }
        String domain = normalizeHost(host);
        if (domain == null)
        {
            return null;
        }
        AiAppPublish record = aiAppPublishMapper.selectByDomain(domain);
        if (record == null || !STATUS_SUCCEEDED.equals(record.getStatus()))
        {
            return null;
        }
        return record.getAppId();
    }

    private String normalizeHost(String host)
    {
        if (host == null || host.isBlank())
        {
            return null;
        }
        String value = host.trim().toLowerCase(Locale.ROOT);
        int colon = value.indexOf(':');
        if (colon >= 0)
        {
            value = value.substring(0, colon);
        }
        while (value.endsWith("."))
        {
            value = value.substring(0, value.length() - 1);
        }
        String suffix = properties.getDomainSuffix() == null ? "" : properties.getDomainSuffix().toLowerCase(Locale.ROOT);
        if (suffix.isEmpty() || !value.endsWith("." + suffix) || value.length() > 253)
        {
            return null;
        }
        return value.matches("[a-z0-9.-]+") ? value : null;
    }

    // ==================== 文件落地 ====================

    /**
     * 整目录替换:复制到临时目录 → 备份旧目录 → 换成新目录 → 删备份。
     * 任一步失败都把旧目录放回去,保证线上站点不被半成品覆盖。
     */
    private CopyStat replaceSite(Path buildDir, String domain) throws IOException
    {
        Path root = publishRoot();
        Path target = WorkspaceSandbox.resolveSafe(root, domain);
        String token = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        Path tmp = root.resolve("." + domain + ".tmp-" + token);
        Path backup = root.resolve("." + domain + ".old-" + token);
        deleteRecursively(tmp);

        CopyStat stat = copyTree(buildDir, tmp);
        boolean hadOld = Files.exists(target, LinkOption.NOFOLLOW_LINKS);
        try
        {
            if (hadOld)
            {
                moveDir(target, backup);
            }
            moveDir(tmp, target);
        }
        catch (IOException e)
        {
            if (hadOld && !Files.exists(target, LinkOption.NOFOLLOW_LINKS) && Files.exists(backup, LinkOption.NOFOLLOW_LINKS))
            {
                try
                {
                    moveDir(backup, target);
                }
                catch (IOException restore)
                {
                    log.error("发布回滚失败,站点可能不可用: domain={} backup={}", domain, backup, restore);
                }
            }
            deleteRecursively(tmp);
            throw e;
        }
        deleteRecursively(backup);
        return stat;
    }

    /** 递归复制(拒绝符号链接;跳过 OS 垃圾文件,避免把 .DS_Store 发到线上) */
    private CopyStat copyTree(Path source, Path target) throws IOException
    {
        Files.createDirectories(target);
        long files = 0;
        long bytes = 0;
        try (Stream<Path> stream = Files.walk(source))
        {
            for (Path path : stream.toList())
            {
                Path relative = source.relativize(path);
                String name = relative.getFileName() == null ? "" : relative.getFileName().toString();
                if (".DS_Store".equals(name) || "__MACOSX".equals(name))
                {
                    continue;
                }
                if (Files.isSymbolicLink(path))
                {
                    throw new IOException("产物中存在符号链接,拒绝发布: " + relative);
                }
                Path dest = target.resolve(relative.toString());
                if (Files.isDirectory(path))
                {
                    Files.createDirectories(dest);
                    continue;
                }
                if (!Files.isRegularFile(path))
                {
                    continue;
                }
                Files.createDirectories(dest.getParent());
                Files.copy(path, dest, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
                files++;
                bytes += Files.size(path);
            }
        }
        if (files == 0)
        {
            throw new IOException("构建产物是空的,先在工作区执行 sh check.sh build");
        }
        return new CopyStat(files, bytes);
    }

    private void moveDir(Path from, Path to) throws IOException
    {
        try
        {
            Files.move(from, to, StandardCopyOption.ATOMIC_MOVE);
        }
        catch (AtomicMoveNotSupportedException e)
        {
            Files.move(from, to);
        }
    }

    private void deleteRecursively(Path path)
    {
        if (path == null || !Files.exists(path, LinkOption.NOFOLLOW_LINKS))
        {
            return;
        }
        try (Stream<Path> stream = Files.walk(path))
        {
            List<Path> paths = stream.sorted(Comparator.reverseOrder()).toList();
            for (Path item : paths)
            {
                try
                {
                    Files.deleteIfExists(item);
                }
                catch (IOException e)
                {
                    log.warn("删除发布文件失败: {}", item, e);
                }
            }
        }
        catch (IOException e)
        {
            log.warn("清理发布目录失败: {}", path, e);
        }
    }

    private Path safeSiteDir(String dirName)
    {
        try
        {
            return WorkspaceSandbox.resolveSafe(publishRoot(), dirName);
        }
        catch (IOException | SecurityException e)
        {
            log.warn("发布目录解析失败,跳过清理: dir={} cause={}", dirName, e.getMessage());
            return null;
        }
    }

    private Path publishRoot()
    {
        if (StringUtils.isEmpty(properties.getRoot()))
        {
            throw new ServiceException("发布未配置根目录(ruoyi.ai.app.publish.root)");
        }
        Path root = Paths.get(properties.getRoot()).toAbsolutePath().normalize();
        try
        {
            Files.createDirectories(root);
        }
        catch (IOException e)
        {
            throw new ServiceException("发布根目录不可用: " + e.getMessage());
        }
        return root;
    }

    private boolean isImmutable(String relativePath)
    {
        if (relativePath == null)
        {
            return false;
        }
        String value = relativePath.startsWith("/") ? relativePath.substring(1) : relativePath;
        return value.startsWith(ASSET_DIR) && StaticContentTypes.hasExtension(value);
    }

    // ==================== 台账 ====================

    private AiAppPublish saveSucceeded(AiApp app, AiAppPublish existing, String subdomain, String domain,
            CopyStat stat, String username)
    {
        AiAppPublish record = existing == null ? new AiAppPublish() : existing;
        record.setAppId(app.getAppId());
        record.setOwnerUserId(app.getOwnerUserId());
        record.setSubdomain(subdomain);
        record.setDomain(domain);
        record.setStatus(STATUS_SUCCEEDED);
        record.setEntryUrl(AppPublishDomains.entryUrl(subdomain, properties));
        record.setRootPath(domain);
        record.setAppVersion(readAppVersion(app));
        record.setFileCount((int) stat.files());
        record.setTotalBytes(stat.bytes());
        record.setPublishTime(new Date());
        record.setUpdateBy(username);
        if (existing == null)
        {
            record.setCreateBy(username);
            aiAppPublishMapper.insertAiAppPublish(record);
        }
        else
        {
            aiAppPublishMapper.updateByAppId(record);
        }
        return record;
    }

    private void markFailed(AiAppPublish existing, String message, String username)
    {
        if (existing == null)
        {
            return;
        }
        existing.setStatus(STATUS_FAILED);
        existing.setMessage(message);
        existing.setUpdateBy(username);
        aiAppPublishMapper.updateByAppId(existing);
    }

    /** 发布时把应用自身版本(工作区 app/version.json)快照进台账,便于判断线上是不是最新一版 */
    private String readAppVersion(AiApp app)
    {
        try
        {
            String content;
            if (appWorkspaceService != null && appWorkspaceService.remoteEnabled())
            {
                content = appWorkspaceService.readVersionFile(app);
            }
            else
            {
                Path versionFile = appBuildDirResolver.resolveAppDir(app).resolve("version.json");
                content = Files.isRegularFile(versionFile)
                        ? Files.readString(versionFile, StandardCharsets.UTF_8) : null;
            }
            if (content == null)
            {
                return null;
            }
            JSONObject json = JSON.parseObject(content);
            return json == null ? null : json.getString("version");
        }
        catch (IOException | RuntimeException e)
        {
            log.debug("读取应用版本失败(忽略): appId={} cause={}", app.getAppId(), e.getMessage());
            return null;
        }
    }

    // ==================== 可达性探测 ====================

    private void applyVerifyResult(AiAppPublish record, String domain, String username)
    {
        Probe probe = probe(domain);
        record.setVerifyStatus(probe.status());
        record.setMessage(probe.message());
        record.setUpdateBy(username);
        aiAppPublishMapper.updateByAppId(record);
    }

    /**
     * 从网关探一次已发布站点。
     *
     * <p>连的是网关 IP,但 SNI 与 Host 用真实域名并开启 HTTPS 端点校验 —— 这样一次探测同时
     * 覆盖「泛域名站点是否配好」「证书是否覆盖该域名」「反代是否通」「首页是否真的存在」。
     * 不做公网 DNS 解析:平台机在 NAT 后面,回环访问公网域名常常不通,那是网络问题不是发布问题。
     */
    private Probe probe(String domain)
    {
        if (!properties.isVerifyEnabled() || StringUtils.isEmpty(properties.getVerifyBaseUrl()))
        {
            return new Probe(VERIFY_SKIPPED, "未启用可达性探测");
        }
        URI uri;
        try
        {
            uri = URI.create(properties.getVerifyBaseUrl().trim());
        }
        catch (IllegalArgumentException e)
        {
            return new Probe(VERIFY_SKIPPED, "探测地址不合法,已跳过:" + properties.getVerifyBaseUrl());
        }
        String host = uri.getHost();
        if (host == null)
        {
            return new Probe(VERIFY_SKIPPED, "探测地址不合法,已跳过:" + properties.getVerifyBaseUrl());
        }
        boolean tls = "https".equalsIgnoreCase(uri.getScheme());
        int port = uri.getPort() > 0 ? uri.getPort() : (tls ? 443 : 80);
        int timeout = Math.max(500, properties.getVerifyTimeoutMs());
        try
        {
            String statusLine = tls ? exchangeTls(host, port, domain, timeout) : exchangePlain(host, port, domain, timeout);
            int code = parseStatusCode(statusLine);
            if (code >= 200 && code < 400)
            {
                return new Probe(VERIFY_OK, "");
            }
            return new Probe(VERIFY_FAILED,
                    "已发布,但网关探测返回 " + (code > 0 ? "HTTP " + code : "无法识别的响应")
                            + ":检查一次性泛域名站点是否已配好");
        }
        catch (IOException e)
        {
            String hint = tls ? "(检查泛域名证书是否覆盖该域名、以及泛域名站点是否已配好)" : "";
            return new Probe(VERIFY_FAILED, "已发布,但网关探测失败: " + e.getMessage() + hint);
        }
    }

    private String exchangeTls(String host, int port, String serverName, int timeout) throws IOException
    {
        Socket plain = new Socket();
        plain.connect(new InetSocketAddress(host, port), timeout);
        try
        {
            SSLSocketFactory factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
            SSLSocket socket = (SSLSocket) factory.createSocket(plain, serverName, port, true);
            SSLParameters params = socket.getSSLParameters();
            // 端点校验:证书必须匹配域名 —— 这正是我们想验证的那件事
            params.setEndpointIdentificationAlgorithm("HTTPS");
            socket.setSSLParameters(params);
            socket.setSoTimeout(timeout);
            socket.startHandshake();
            return exchange(socket, serverName, timeout);
        }
        finally
        {
            plain.close();
        }
    }

    private String exchangePlain(String host, int port, String serverName, int timeout) throws IOException
    {
        try (Socket socket = new Socket())
        {
            socket.connect(new InetSocketAddress(host, port), timeout);
            socket.setSoTimeout(timeout);
            return exchange(socket, serverName, timeout);
        }
    }

    private String exchange(Socket socket, String serverName, int timeout) throws IOException
    {
        socket.setSoTimeout(timeout);
        OutputStream out = socket.getOutputStream();
        String request = "GET / HTTP/1.1\r\n"
                + "Host: " + serverName + "\r\n"
                + "User-Agent: agenthub-publish-verify\r\n"
                + "Accept: text/html\r\n"
                + "Connection: close\r\n\r\n";
        out.write(request.getBytes(StandardCharsets.US_ASCII));
        out.flush();
        BufferedReader reader = new BufferedReader(
                new InputStreamReader(socket.getInputStream(), StandardCharsets.ISO_8859_1));
        return reader.readLine();
    }

    private int parseStatusCode(String statusLine)
    {
        if (statusLine == null || !statusLine.startsWith("HTTP/"))
        {
            return -1;
        }
        String[] parts = statusLine.split(" ");
        if (parts.length < 2)
        {
            return -1;
        }
        try
        {
            return Integer.parseInt(parts[1]);
        }
        catch (NumberFormatException e)
        {
            return -1;
        }
    }

    /** 复制结果(文件数/字节数,写台账用) */
    private record CopyStat(long files, long bytes)
    {
    }

    /** 探测结论 */
    private record Probe(String status, String message)
    {
    }
}
