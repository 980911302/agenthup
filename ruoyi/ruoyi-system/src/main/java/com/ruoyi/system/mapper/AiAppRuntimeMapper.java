package com.ruoyi.system.mapper;

import java.util.List;
import org.apache.ibatis.annotations.Param;
import com.ruoyi.system.domain.AiAppRuntime;

/**
 * 应用运行空间 Mapper。
 *
 * <p>{@code (app_id, user_id)} 与 {@code project_id} 在库上都是唯一键:
 * 前者保证一个使用者在一个应用下只有一个运行项目,后者保证一个运行项目不会被复用。
 */
public interface AiAppRuntimeMapper
{
    /** 按 (应用, 使用者) 查运行空间;没有返回 null。 */
    AiAppRuntime selectByAppAndUser(@Param("appId") Long appId, @Param("userId") Long userId);

    List<AiAppRuntime> selectByAppId(@Param("appId") Long appId);

    int insertAiAppRuntime(AiAppRuntime runtime);

    /** 运行项目被历史清理删掉后重新绑定(项目ID可能变,所以是更新而不是插入)。 */
    int updateProjectId(@Param("id") Long id, @Param("projectId") Long projectId);

    int deleteById(@Param("id") Long id);

    /** 删除应用时清理:该应用下所有使用者的运行空间行。 */
    int deleteByAppId(@Param("appId") Long appId);
}
