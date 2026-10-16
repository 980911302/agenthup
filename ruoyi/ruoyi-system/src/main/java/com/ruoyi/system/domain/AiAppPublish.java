package com.ruoyi.system.domain;

import org.apache.commons.lang3.builder.ToStringBuilder;
import org.apache.commons.lang3.builder.ToStringStyle;
import com.ruoyi.common.core.domain.BaseEntity;

/**
 * 应用发布表 ai_app_publish
 *
 * <p>「发布」= 把应用构建产物(工作区 {@code app/dist})复制到平台发布根目录,由网关域名
 * ({@code {前缀}.zhanglinlin.top})对外提供静态服务。本表是发布台账,也是静态服务
 * 反查「Host → 应用」的唯一依据(见 {@code AiAppPublishServiceImpl.resolveSite})。
 *
 * <p>一个应用至多一个已发布域名({@code uk_ai_app_publish_app});重新发布同一域名=覆盖文件,
 * 换域名=改写本行并释放旧目录。撤销发布是<b>物理删行 + 删目录</b>(域名要让给别的应用用,
 * 软删会继续占住 {@code uk_ai_app_publish_domain});发布动作本身的审计由
 * {@code sys_oper_log}(控制器上的 {@code @Log})承担。
 *
 * @author ruoyi
 */
public class AiAppPublish extends BaseEntity
{
    private static final long serialVersionUID = 1L;

    /** 发布ID */
    private Long publishId;

    /** 应用ID(ai_app.app_id) */
    private Long appId;

    /** 发布人(应用属主) */
    private Long ownerUserId;

    /** 完整域名,如 demo.zhanglinlin.top */
    private String domain;

    /** 域名前缀,如 demo */
    private String subdomain;

    /** 状态:SUCCEEDED/FAILED */
    private String status;

    /** 对外访问地址,如 https://demo.zhanglinlin.top/ */
    private String entryUrl;

    /** 发布目录(相对发布根,通常等于域名) */
    private String rootPath;

    /** 发布时 app/version.json 的版本快照 */
    private String appVersion;

    /** 发布文件数 */
    private Integer fileCount;

    /** 发布文件总字节数 */
    private Long totalBytes;

    /** 可达性校验结论:OK/FAILED/SKIPPED */
    private String verifyStatus;

    /** 失败原因或校验结论(给用户看的原话) */
    private String message;

    /** 最近一次发布时间 */
    private java.util.Date publishTime;

    public Long getPublishId()
    {
        return publishId;
    }

    public void setPublishId(Long publishId)
    {
        this.publishId = publishId;
    }

    public Long getAppId()
    {
        return appId;
    }

    public void setAppId(Long appId)
    {
        this.appId = appId;
    }

    public Long getOwnerUserId()
    {
        return ownerUserId;
    }

    public void setOwnerUserId(Long ownerUserId)
    {
        this.ownerUserId = ownerUserId;
    }

    public String getDomain()
    {
        return domain;
    }

    public void setDomain(String domain)
    {
        this.domain = domain;
    }

    public String getSubdomain()
    {
        return subdomain;
    }

    public void setSubdomain(String subdomain)
    {
        this.subdomain = subdomain;
    }

    public String getStatus()
    {
        return status;
    }

    public void setStatus(String status)
    {
        this.status = status;
    }

    public String getEntryUrl()
    {
        return entryUrl;
    }

    public void setEntryUrl(String entryUrl)
    {
        this.entryUrl = entryUrl;
    }

    public String getRootPath()
    {
        return rootPath;
    }

    public void setRootPath(String rootPath)
    {
        this.rootPath = rootPath;
    }

    public String getAppVersion()
    {
        return appVersion;
    }

    public void setAppVersion(String appVersion)
    {
        this.appVersion = appVersion;
    }

    public Integer getFileCount()
    {
        return fileCount;
    }

    public void setFileCount(Integer fileCount)
    {
        this.fileCount = fileCount;
    }

    public Long getTotalBytes()
    {
        return totalBytes;
    }

    public void setTotalBytes(Long totalBytes)
    {
        this.totalBytes = totalBytes;
    }

    public String getVerifyStatus()
    {
        return verifyStatus;
    }

    public void setVerifyStatus(String verifyStatus)
    {
        this.verifyStatus = verifyStatus;
    }

    public String getMessage()
    {
        return message;
    }

    public void setMessage(String message)
    {
        this.message = message;
    }

    public java.util.Date getPublishTime()
    {
        return publishTime;
    }

    public void setPublishTime(java.util.Date publishTime)
    {
        this.publishTime = publishTime;
    }

    @Override
    public String toString()
    {
        return new ToStringBuilder(this, ToStringStyle.MULTI_LINE_STYLE)
            .append("publishId", getPublishId())
            .append("appId", getAppId())
            .append("ownerUserId", getOwnerUserId())
            .append("domain", getDomain())
            .append("subdomain", getSubdomain())
            .append("status", getStatus())
            .append("entryUrl", getEntryUrl())
            .append("rootPath", getRootPath())
            .append("appVersion", getAppVersion())
            .append("verifyStatus", getVerifyStatus())
            .append("message", getMessage())
            .append("publishTime", getPublishTime())
            .append("createBy", getCreateBy())
            .append("createTime", getCreateTime())
            .append("updateBy", getUpdateBy())
            .append("updateTime", getUpdateTime())
            .toString();
    }
}
