package com.ruoyi.cloudbox;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.system.tool.AiToolProperties;
import com.ruoyi.system.tool.WorkspaceContext;
import com.ruoyi.system.tool.WorkspaceSandbox;

/**
 * 把产物写进「当前会话工作区」的 {@code outputs/}。
 *
 * <p>与 {@code ScreenshotToolCallback} 同一套定位逻辑(同一个 {@link WorkspaceSandbox}、
 * 同一个 {@link WorkspaceContext} 键),所以云电脑截的图和主应用截的图落在同一个抽屉目录,
 * 前端不需要为「云节点产物」再做一套展示。
 *
 * <p>目录越界一律拒绝(而不是回退到临时目录):宁可让调用失败,也不把文件写到
 * 工作区外的任何地方 —— 那等于绕过了会话隔离。
 */
public final class WorkspaceOutputs
{
    private WorkspaceOutputs()
    {
    }

    public static Path directory(AiToolProperties aiToolProperties)
    {
        try
        {
            String key = WorkspaceContext.getWorkspaceKeyOrSessionId();
            Path root = WorkspaceSandbox.resolveRoot(aiToolProperties, key);
            Path outputs = root.resolve("outputs").normalize();
            if (!outputs.startsWith(root))
            {
                throw new ServiceException("outputs 目录越界");
            }
            Files.createDirectories(outputs);
            return outputs;
        }
        catch (IOException e)
        {
            throw new ServiceException("准备工作区目录失败: " + e.getMessage());
        }
    }
}
