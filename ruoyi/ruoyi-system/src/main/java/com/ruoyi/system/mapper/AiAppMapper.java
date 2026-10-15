package com.ruoyi.system.mapper;

import com.ruoyi.system.domain.AiApp;

/**
 * 应用 数据层
 *
 * @author ruoyi
 */
public interface AiAppMapper
{
    /** 按 ID 查未删应用 */
    AiApp selectAiAppById(Long appId);

    /** 按绑定的会话查(会话未挂项目时) */
    AiApp selectAiAppBySessionId(String sessionId);

    /** 按绑定的项目查(会话挂项目时,项目内共享) */
    AiApp selectAiAppByProjectId(Long projectId);

    /** 新增(useGeneratedKeys 回填 appId) */
    int insertAiApp(AiApp app);

    /**
     * 物理删除 —— 仅用于创建失败的补偿回滚(此时应用从未对外生效,不能留软删残行占住
     * session/project 的唯一键,否则该会话再也建不出应用)。
     */
    int deletePhysicalById(Long appId);
}
