package com.ruoyi.system.ai.app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.springframework.stereotype.Component;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.system.domain.AiApp;
import com.ruoyi.system.service.impl.AiAppServiceImpl;
import com.ruoyi.system.tool.AiToolProperties;
import com.ruoyi.system.tool.WorkspaceSandbox;
import com.ruoyi.system.tool.WorkspaceScopeService;

/**
 * 解析应用的构建产物目录({@code app/dist})。
 *
 * <p>预览与发布都必须先解决同一个问题:「这个应用的产物在哪里」。绑项目用项目工作区,
 * 否则用会话工作区,再拼 {@code app/dist} 并逐条过沙箱校验 —— 判断逻辑只有一份,
 * 免得两条链路对「没构建」「工作区不可用」给出不同措辞与不同宽容度。
 *
 * @author ruoyi
 */
@Component
public class AppBuildDirResolver
{
    /** 构建产物在工作区内的相对目录 */
    public static final String BUILD_DIR = AiAppServiceImpl.APP_DIR + "/dist";

    private final WorkspaceScopeService workspaceScopeService;

    private final AiToolProperties aiToolProperties;

    public AppBuildDirResolver(WorkspaceScopeService workspaceScopeService, AiToolProperties aiToolProperties)
    {
        this.workspaceScopeService = workspaceScopeService;
        this.aiToolProperties = aiToolProperties;
    }

    /**
     * 解析构建产物目录;不存在或不可用时抛带用户可读原因的 ServiceException。
     *
     * @param app 应用(用 sessionId/projectId 决定工作区作用域)
     */
    public Path resolveBuildDir(AiApp app)
    {
        try
        {
            Path appRoot = app.getProjectId() != null
                    ? workspaceScopeService.resolveProjectRoot(aiToolProperties, app.getProjectId(), false)
                    : workspaceScopeService.resolveRoot(aiToolProperties, app.getSessionId(), false);
            Path dist = WorkspaceSandbox.resolveSafe(appRoot, BUILD_DIR);
            if (!Files.isDirectory(dist))
            {
                throw new ServiceException(
                        "应用还没有构建产物:让搭建智能体在工作区执行 sh check.sh build 生成 app/dist 后再试");
            }
            return dist;
        }
        catch (IOException e)
        {
            throw new ServiceException("应用工作区不可用: " + e.getMessage());
        }
        catch (SecurityException e)
        {
            throw new ServiceException("应用工作区路径非法");
        }
    }

    /** 应用源码目录(工作区 {@code app/}),用于读 version.json 这类平台文件 */
    public Path resolveAppDir(AiApp app)
    {
        try
        {
            Path appRoot = app.getProjectId() != null
                    ? workspaceScopeService.resolveProjectRoot(aiToolProperties, app.getProjectId(), false)
                    : workspaceScopeService.resolveRoot(aiToolProperties, app.getSessionId(), false);
            return WorkspaceSandbox.resolveSafe(appRoot, AiAppServiceImpl.APP_DIR);
        }
        catch (IOException e)
        {
            throw new ServiceException("应用工作区不可用: " + e.getMessage());
        }
        catch (SecurityException e)
        {
            throw new ServiceException("应用工作区路径非法");
        }
    }
}
