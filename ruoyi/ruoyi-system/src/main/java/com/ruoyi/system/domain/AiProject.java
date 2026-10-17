package com.ruoyi.system.domain;

import org.apache.commons.lang3.builder.ToStringBuilder;
import org.apache.commons.lang3.builder.ToStringStyle;
import com.ruoyi.common.core.domain.BaseEntity;

/**
 * 项目表 ai_project
 * <p>
 * 项目级工作空间:每个项目有名称与描述,一个会话可归属一个项目。
 * 同一项目下的会话共享文件工作区,但消息、上下文与运行记录仍按会话隔离；
 * 不归属项目的普通会话继续使用独立工作区。项目仅对归属用户本人可见。
 */
public class AiProject extends BaseEntity
{
    private static final long serialVersionUID = 1L;

    /** 项目ID */
    private Long projectId;

    /** 项目名称 */
    private String projectName;

    /** 项目描述 */
    private String description;

    /** 归属用户ID(关联sys_user) */
    private Long userId;

    /**
     * 用途:{@code normal} 普通项目(默认)/{@code application_runtime} 应用运行空间。
     *
     * <p>应用内助手按使用者隔离,每个 (应用, 使用者) 对应一个运行项目。它是内部容器,
     * 不能出现在用户的「项目」列表里 —— 否则用户会看到每个应用凭空多出一个项目。
     * 排除由 {@code selectAiProjectList} 保证;{@code selectAiProjectById} 刻意不过滤
     * ({@code SessionAccessGuard} 靠它做归属校验)。
     */
    private String projectType;

    /** 是否排除应用运行空间(查询条件,非表字段);用户面向的项目列表传 true。 */
    private Boolean excludeRuntimeProject;

    /** 项目下会话数(关联查询,非数据库列) */
    private Integer sessionCount;

    public Long getProjectId() { return projectId; }
    public void setProjectId(Long projectId) { this.projectId = projectId; }
    public String getProjectName() { return projectName; }
    public void setProjectName(String projectName) { this.projectName = projectName; }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public String getProjectType() { return projectType; }
    public void setProjectType(String projectType) { this.projectType = projectType; }
    public Boolean getExcludeRuntimeProject() { return excludeRuntimeProject; }
    public void setExcludeRuntimeProject(Boolean excludeRuntimeProject) { this.excludeRuntimeProject = excludeRuntimeProject; }
    public Integer getSessionCount() { return sessionCount; }
    public void setSessionCount(Integer sessionCount) { this.sessionCount = sessionCount; }

    @Override
    public String toString() {
        return new ToStringBuilder(this, ToStringStyle.MULTI_LINE_STYLE)
            .append("projectId", getProjectId())
            .append("projectName", getProjectName())
            .append("description", getDescription())
            .append("userId", getUserId())
            .append("projectType", getProjectType())
            .append("createBy", getCreateBy())
            .append("createTime", getCreateTime())
            .append("updateBy", getUpdateBy())
            .append("updateTime", getUpdateTime())
            .append("remark", getRemark())
            .toString();
    }
}
