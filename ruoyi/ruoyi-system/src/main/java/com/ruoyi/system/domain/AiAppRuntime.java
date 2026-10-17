package com.ruoyi.system.domain;

import org.apache.commons.lang3.builder.ToStringBuilder;
import org.apache.commons.lang3.builder.ToStringStyle;
import com.ruoyi.common.core.domain.BaseEntity;

/**
 * 应用运行空间 ai_app_runtime
 *
 * <p>应用内助手按**使用者**隔离:同一个应用里,每个使用者有自己独立的运行项目
 * (会话、历史、工作区都挂在它下面),互相看不到。这张表就是
 * {@code (app_id, user_id) → project_id} 的映射,库上双向唯一。
 *
 * <p>对应的 {@code ai_project} 行的 {@code project_type='application_runtime'},
 * 因此不会出现在用户的「项目」列表里。
 *
 * <p>存量应用不回填:只有执行迁移之后新建的应用才会生成助手与运行空间。
 */
public class AiAppRuntime extends BaseEntity
{
    private static final long serialVersionUID = 1L;

    /** 主键 */
    private Long id;

    /** 应用ID(ai_app.app_id) */
    private Long appId;

    /** 使用者ID(sys_user.user_id) */
    private Long userId;

    /** 该使用者在该应用下的运行项目ID(ai_project.project_id) */
    private Long projectId;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getAppId() { return appId; }
    public void setAppId(Long appId) { this.appId = appId; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public Long getProjectId() { return projectId; }
    public void setProjectId(Long projectId) { this.projectId = projectId; }

    @Override
    public String toString() {
        return new ToStringBuilder(this, ToStringStyle.MULTI_LINE_STYLE)
            .append("id", getId())
            .append("appId", getAppId())
            .append("userId", getUserId())
            .append("projectId", getProjectId())
            .append("createBy", getCreateBy())
            .append("createTime", getCreateTime())
            .append("updateBy", getUpdateBy())
            .append("updateTime", getUpdateTime())
            .toString();
    }
}
