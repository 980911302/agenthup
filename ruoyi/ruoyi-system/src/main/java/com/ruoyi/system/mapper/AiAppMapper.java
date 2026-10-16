package com.ruoyi.system.mapper;

import java.util.List;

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

    /** 列表查询(按归属用户;名称模糊;调用方强制 owner 条件) */
    List<AiApp> selectAiAppList(AiApp query);

    /** 新增(useGeneratedKeys 回填 appId) */
    int insertAiApp(AiApp app);

    /**
     * 更新应用名称/描述。
     *
     * <p>只允许改这两个字段:绑定关系与模版快照在创建时说定了,改名不该顺带动它们
     * (改绑定等于把应用换给另一个会话,是另一件事,得单独设计)。
     */
    int updateAiApp(AiApp app);

    /**
     * 物理删除 —— 仅用于创建失败的补偿回滚(此时应用从未对外生效,不能留软删残行占住
     * session/project 的唯一键,否则该会话再也建不出应用)。
     */
    int deletePhysicalById(Long appId);
}
