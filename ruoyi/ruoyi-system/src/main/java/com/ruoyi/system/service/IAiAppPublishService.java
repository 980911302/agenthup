package com.ruoyi.system.service;

import java.nio.file.Path;
import java.util.List;

import com.ruoyi.system.domain.AiApp;
import com.ruoyi.system.domain.AiAppPublish;

/**
 * 应用发布 服务层
 *
 * <p>「发布」= 把构建产物(工作区 {@code app/dist})复制到发布根目录的域名目录下,
 * 由网关域名直接对外提供静态服务;平台不做增量,每次发布都是<b>整目录替换</b>。
 *
 * <p>三件事只有这里做,调用方(REST、模型工具)不要绕开:
 * <ul>
 *   <li>域名规范化与保留字/配额校验({@link com.ruoyi.system.ai.app.AppPublishDomains});</li>
 *   <li>「域名 → 应用」的唯一性(撞域名必须在这里拒绝,而不是靠数据库异常);</li>
 *   <li>先落地文件再写台账,发布中途失败不能把旧站点打坏。</li>
 * </ul>
 *
 * @author ruoyi
 */
public interface IAiAppPublishService
{
    /**
     * 发布(或重新发布)应用。
     *
     * @param appId       应用ID
     * @param userId      调用者(必须是应用属主)
     * @param username    操作者用户名(写审计字段)
     * @param domainInput 域名前缀(也接受整段 {@code https://demo.zhanglinlin.top/})
     * @return 发布台账(含对外地址与探测结论)
     */
    AiAppPublish publish(Long appId, Long userId, String username, String domainInput);

    /** 查应用的发布台账;未发布返回 null。非属主一律按「不存在」处理 */
    AiAppPublish selectByAppId(Long appId, Long userId);

    /**
     * 撤销发布:删台账 + 删发布目录。
     *
     * <p>物理删除(不是软删):域名要让给别的应用用,软删会继续占住域名唯一键。
     *
     * @return 被撤销的记录(用于回显解绑的域名)
     */
    AiAppPublish unpublish(Long appId, Long userId, String username);

    /**
     * 删除应用时连带下线:不校验归属(调用点是系统级清理),未发布则静默返回。
     *
     * <p>撤销发布必须是物理删行 + 删目录 —— {@code uk_ai_app_publish_domain} 是唯一键,
     * 软删会继续占着域名。
     */
    void unpublishForDeletedApp(Long appId);

    /** 某用户所有发布记录(列表页回填) */
    List<AiAppPublish> selectByOwner(Long userId);

    /** 给应用列表回填发布状态(列表页显示「已发布」与域名) */
    void attachPublishInfo(List<AiApp> apps, Long userId);

    /**
     * 公网静态服务:按请求 Host 解析要发送的文件。
     *
     * @param host         请求的 Host(可带端口)
     * @param relativePath 站点内相对路径(可空,表示首页)
     * @return 命中返回文件;站点不存在、文件缺失、需要前端路由回落但没有 index.html 时返回 {@code null}
     */
    PublishedFile resolvePublishedFile(String host, String relativePath);

    /**
     * 按请求 Host 解析「这是哪个应用的站点」,未命中或已下线返回 null。
     *
     * <p>公开只读数据代理用它:公网页请求同源的 {@code /app-data/**},
     * 归属不能由页面自称,只能由域名反查(见 AppPublicDataProxy)。
     */
    Long resolvePublishedAppId(String host);

    /** 可发送的静态文件 */
    record PublishedFile(Path path, String contentType, long sizeBytes, boolean immutable)
    {
    }
}
