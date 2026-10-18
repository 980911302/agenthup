package com.ruoyi.system.ai.app;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.system.domain.AiApp;
import com.ruoyi.system.tool.AiToolProperties;

/**
 * 在应用工作区执行 {@code sh check.sh build} 重新构建。
 *
 * <p><b>为什么要有这条路</b>:构建此前只能由搭建智能体跑 bash 完成,人想重新构建一次
 * 必须回到对话里说一句「重新构建」,等它调工具。预览面板右上角那个按钮原本只是
 * reload iframe —— 对「我改完了想看最新效果」这个真实诉求没用,产物没变 reload 多少次都一样。
 *
 * <p><b>同步执行</b>:{@code check.sh build} 是静态自检 + tsc + vite build,依赖已装时
 * 通常十几到三十秒,同步等 + 前端转圈是够的。要装依赖那种分钟级场景仍然让智能体去做
 * ({@code sh check.sh install}),这里不替它兜。
 *
 * <p><b>进程执行的几处细节与 {@code ShellTool} 同源</b>(环境变量白名单、守护线程读流、
 * 超时杀进程树),那边的注释记录了踩过的坑。两处将来应当合并成一个 ProcessRunner —— 现在
 * 分开是为了不在加功能的同时改动已被 ShellToolHangTest 等覆盖的执行路径。<b>改一处记得看另一处。</b>
 *
 * @author ruoyi
 */
@Service
public class AppBuildService
{
    private static final Logger log = LoggerFactory.getLogger(AppBuildService.class);

    private static final boolean WINDOWS =
            System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");

    /** 与 ShellTool 同一个设备文件:不接管输入,子进程读 stdin 时立刻 EOF 而不是挂住 */
    private static final File NULL_DEVICE = new File(WINDOWS ? "NUL" : "/dev/null");

    /** 平台自带的自检/构建脚本(模版文件,应用不该改它) */
    private static final String CHECK_SCRIPT = "check.sh";

    /**
     * 回给前端的日志上限。构建日志可能上万行(vite 会逐个列出产物),
     * <b>保留尾部</b> —— 失败原因、报错堆栈、退出码都在末尾,截头部等于把答案切掉。
     */
    private static final int MAX_LOG_CHARS = 20000;

    private final AppBuildDirResolver buildDirResolver;

    private final AiToolProperties aiToolProperties;

    /** 构建超时秒数。tsc + vite build 的量级;要装依赖的场景交给智能体,不在这里兜 */
    @Value("${ruoyi.ai.app.build-timeout-seconds:180}")
    private long buildTimeoutSeconds = 180L;

    public AppBuildService(AppBuildDirResolver buildDirResolver, AiToolProperties aiToolProperties)
    {
        this.buildDirResolver = buildDirResolver;
        this.aiToolProperties = aiToolProperties;
    }

    /**
     * 重新构建一次。
     *
     * @return {@code {success, exitCode, timedOut, durationMs, log}};失败不抛异常 ——
     *         构建失败是正常结果,前端要把日志原样显示给用户看,不是 500
     */
    public Map<String, Object> build(AiApp app)
    {
        Path appDir = buildDirResolver.resolveAppDir(app);
        if (!Files.isDirectory(appDir))
        {
            throw new ServiceException("应用还没有源码目录:让搭建智能体先在工作区生成 app/ 再试");
        }
        if (!Files.isRegularFile(appDir.resolve(CHECK_SCRIPT)))
        {
            throw new ServiceException("应用缺少 " + CHECK_SCRIPT
                    + "(平台自检脚本):让搭建智能体按模版补回来再试");
        }

        List<String> cmd = new ArrayList<>();
        if (WINDOWS)
        {
            cmd.add("cmd");
            cmd.add("/c");
            cmd.add("sh " + CHECK_SCRIPT + " build");
        }
        else
        {
            cmd.add("sh");
            cmd.add(CHECK_SCRIPT);
            cmd.add("build");
        }

        long startMs = System.currentTimeMillis();
        try
        {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.directory(appDir.toFile());
            pb.redirectErrorStream(true);
            pb.redirectInput(ProcessBuilder.Redirect.from(NULL_DEVICE));
            applySanitizedEnvironment(pb);
            Process process = pb.start();

            // StringBuffer 而非 StringBuilder:pump 线程写、主线程读,超时路径下
            // join 可能等不到 pump 结束,此时仍要能读出一个一致的快照
            StringBuffer captured = new StringBuffer();
            Charset charset = WINDOWS ? Charset.defaultCharset() : StandardCharsets.UTF_8;
            // 读流必须另起守护线程:构建脚本若留下常驻后代(dev server 之类),它会一直
            // 握着管道写端,主线程读到 EOF 才 waitFor 的写法会永久挂死
            Thread pump = new Thread(() -> pumpOutput(process, charset, captured), "app-build-out");
            pump.setDaemon(true);
            pump.start();

            boolean finished = process.waitFor(buildTimeoutSeconds, TimeUnit.SECONDS);
            if (!finished)
            {
                killTree(process);
                joinQuietly(pump);
                log.warn("应用构建超时 appId={} dir={} timeout={}s",
                        app.getAppId(), appDir, buildTimeoutSeconds);
                return result(false, -1, true, System.currentTimeMillis() - startMs,
                        tail(captured.toString()) + "\n\n[构建超过 " + buildTimeoutSeconds
                                + " 秒被中断。依赖没装的话先让智能体执行 sh check.sh install]");
            }
            joinQuietly(pump);
            int exit = process.exitValue();
            long cost = System.currentTimeMillis() - startMs;
            log.info("应用构建完成 appId={} exit={} 耗时={}ms", app.getAppId(), exit, cost);
            return result(exit == 0, exit, false, cost, tail(captured.toString()));
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            throw new ServiceException("构建被中断");
        }
        catch (Exception e)
        {
            log.warn("应用构建启动失败 appId={}: {}", app.getAppId(), e.getMessage());
            throw new ServiceException("构建启动失败: " + e.getMessage());
        }
    }

    private static Map<String, Object> result(boolean success, int exitCode, boolean timedOut,
                                              long durationMs, String logText)
    {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("success", success);
        out.put("exitCode", exitCode);
        out.put("timedOut", timedOut);
        out.put("durationMs", durationMs);
        out.put("log", logText);
        return out;
    }

    /** 保留尾部:构建的结论与报错都在末尾 */
    private static String tail(String text)
    {
        if (text == null)
        {
            return "";
        }
        if (text.length() <= MAX_LOG_CHARS)
        {
            return text;
        }
        return "[日志过长,只显示最后 " + MAX_LOG_CHARS + " 字符]\n…\n"
                + text.substring(text.length() - MAX_LOG_CHARS);
    }

    /**
     * 只放行白名单里的环境变量 —— 与 {@code ShellTool.applySanitizedEnvironment} 同一份配置。
     *
     * <p>构建会执行应用自己的 {@code vite.config.ts} 与插件(那是智能体生成的代码),
     * 原样继承 JVM 环境等于把 MySQL/Redis 口令、{@code RUOYI_ENCRYPT_KEY}、对象存储密钥
     * 交给它。放行清单见 {@code ruoyi.ai.tool.shell-env-allowlist}。
     */
    private void applySanitizedEnvironment(ProcessBuilder pb)
    {
        Set<String> allowed = parseAllowlist(aiToolProperties.getShellEnvAllowlist());
        Map<String, String> target = pb.environment();
        // 先快照再清空:pb.environment() 是活视图,边遍历边清会抛 ConcurrentModificationException
        Map<String, String> inherited = new HashMap<>(target);
        target.clear();
        for (Map.Entry<String, String> entry : inherited.entrySet())
        {
            String name = entry.getKey();
            if (name != null && allowed.contains(name.toUpperCase(Locale.ROOT)))
            {
                target.put(name, entry.getValue());
            }
        }
    }

    private static Set<String> parseAllowlist(String raw)
    {
        Set<String> set = new java.util.HashSet<>();
        if (raw == null || raw.isBlank())
        {
            return set;
        }
        for (String part : raw.split(","))
        {
            String name = part.trim();
            if (!name.isEmpty())
            {
                set.add(name.toUpperCase(Locale.ROOT));
            }
        }
        return set;
    }

    private static void pumpOutput(Process process, Charset charset, StringBuffer sink)
    {
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(process.getInputStream(), charset)))
        {
            String line;
            while ((line = reader.readLine()) != null)
            {
                sink.append(line).append('\n');
            }
        }
        catch (Exception ignored)
        {
            // 进程被杀时读流会抛,这里只是尽量把已有输出收完
        }
    }

    /** 杀进程树:只杀父进程会留下 vite/tsc 这类子进程继续占 CPU */
    private static void killTree(Process process)
    {
        process.descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
    }

    private static void joinQuietly(Thread pump)
    {
        try
        {
            pump.join(1000L);
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
        }
    }
}
