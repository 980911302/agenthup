package com.ruoyi.system.ai.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

/** 远端构建的退出码解析:ShellTool 的输出头是固定格式,不能靠猜。 */
class AppBuildServiceTest
{
    @Test
    void parsesExitCodeFromShellOutput()
    {
        assertEquals(0, AppBuildService.parseExitCode("Command exited with code 0.\nworkDir=/data/app"));
        assertEquals(2, AppBuildService.parseExitCode("Command exited with code 2.\nTS2307"));
        assertEquals(-1, AppBuildService.parseExitCode("Command exited with code -1."));
    }

    @Test
    void returnsNullForTimeoutOrPlainText()
    {
        assertNull(AppBuildService.parseExitCode("workDir=/data/app\nCommand timed out before completion."));
        assertNull(AppBuildService.parseExitCode(""));
        assertNull(AppBuildService.parseExitCode(null));
    }
}
