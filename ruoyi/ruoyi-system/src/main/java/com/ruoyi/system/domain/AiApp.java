package com.ruoyi.system.domain;

import org.apache.commons.lang3.builder.ToStringBuilder;
import org.apache.commons.lang3.builder.ToStringStyle;
import com.ruoyi.common.core.domain.BaseEntity;

/**
 * 应用表 ai_app
 *
 * <p>「应用」= 生成软件的实体:一个会话或项目至多绑定一个应用;会话挂在项目下时绑项目,
 * 项目内所有会话共享该应用(与工作区作用域一致)。应用由工具在对话中按需自动创建,
 * 见 {@code com.ruoyi.system.service.IAiAppService} 与 docs/应用模块.md。
 *
 * <p>{@code sessionId} 与 {@code projectId} 二选一(数据库唯一键各自保证至多一个);
 * {@code template*} 是创建时的模版快照,模版后续升级不影响已创建的应用。
 *
 * @author ruoyi
 */
public class AiApp extends BaseEntity
{
    private static final long serialVersionUID = 1L;

    /** 应用ID(同时是数据空间 schema app_{id} 的编号) */
    private Long appId;

    /** 应用名称(默认取会话标题) */
    private String appName;

    /** 应用描述 */
    private String description;

    /** 归属用户ID */
    private Long ownerUserId;

    /** 绑定的会话ID(未挂项目的会话) */
    private String sessionId;

    /** 绑定的项目ID(挂项目的会话,项目内共享) */
    private Long projectId;

    /** 创建时使用的模版ID(快照) */
    private Long templateId;

    /** 创建时模版编码(快照) */
    private String templateCode;

    /** 创建时模版版本(快照) */
    private String templateVersion;

    /**
     * 应用内助手智能体ID(ai_agent.agent_id,{@code agent_type='app_runtime'})。
     *
     * <p>一个应用一个助手,新建应用时同事务创建并写回;存量应用为 null,打开时不挂助手。
     * 库上有唯一索引 {@code uk_ai_app_runtime_agent},保证一个助手不会被两个应用共用。
     */
    private Long runtimeAgentId;

    /** 删除标志(0存在 2删除) */
    private String delFlag;

    /**
     * 发布台账(非表字段):仅列表接口回填,用于「我的应用」页显示是否已发布及对外地址。
     * 未发布为 null。
     */
    private AiAppPublish publish;

    public Long getAppId()
    {
        return appId;
    }

    public void setAppId(Long appId)
    {
        this.appId = appId;
    }

    public String getAppName()
    {
        return appName;
    }

    public void setAppName(String appName)
    {
        this.appName = appName;
    }

    public String getDescription()
    {
        return description;
    }

    public void setDescription(String description)
    {
        this.description = description;
    }

    public Long getOwnerUserId()
    {
        return ownerUserId;
    }

    public void setOwnerUserId(Long ownerUserId)
    {
        this.ownerUserId = ownerUserId;
    }

    public String getSessionId()
    {
        return sessionId;
    }

    public void setSessionId(String sessionId)
    {
        this.sessionId = sessionId;
    }

    public Long getProjectId()
    {
        return projectId;
    }

    public void setProjectId(Long projectId)
    {
        this.projectId = projectId;
    }

    public Long getTemplateId()
    {
        return templateId;
    }

    public void setTemplateId(Long templateId)
    {
        this.templateId = templateId;
    }

    public String getTemplateCode()
    {
        return templateCode;
    }

    public void setTemplateCode(String templateCode)
    {
        this.templateCode = templateCode;
    }

    public String getTemplateVersion()
    {
        return templateVersion;
    }

    public void setTemplateVersion(String templateVersion)
    {
        this.templateVersion = templateVersion;
    }

    public Long getRuntimeAgentId()
    {
        return runtimeAgentId;
    }

    public void setRuntimeAgentId(Long runtimeAgentId)
    {
        this.runtimeAgentId = runtimeAgentId;
    }

    public String getDelFlag()
    {
        return delFlag;
    }

    public void setDelFlag(String delFlag)
    {
        this.delFlag = delFlag;
    }

    public AiAppPublish getPublish()
    {
        return publish;
    }

    public void setPublish(AiAppPublish publish)
    {
        this.publish = publish;
    }

    @Override
    public String toString()
    {
        return new ToStringBuilder(this, ToStringStyle.MULTI_LINE_STYLE)
            .append("appId", getAppId())
            .append("appName", getAppName())
            .append("description", getDescription())
            .append("ownerUserId", getOwnerUserId())
            .append("sessionId", getSessionId())
            .append("projectId", getProjectId())
            .append("templateId", getTemplateId())
            .append("templateCode", getTemplateCode())
            .append("templateVersion", getTemplateVersion())
            .append("runtimeAgentId", getRuntimeAgentId())
            .append("createBy", getCreateBy())
            .append("createTime", getCreateTime())
            .append("updateBy", getUpdateBy())
            .append("updateTime", getUpdateTime())
            .append("remark", getRemark())
            .toString();
    }
}
