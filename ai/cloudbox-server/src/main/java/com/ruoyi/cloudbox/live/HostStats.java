package com.ruoyi.cloudbox.live;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 云主机自身的资源指标 —— 面板「云电脑」卡片上那几行数字。
 *
 * <p><b>为什么读 /proc 而不是引监控库</b>:只需要 CPU/内存/负载/网卡这几项,而且这个模块
 * 刻意零数据库零中间件(见 application.yml 的排除清单)。{@code /proc} 在 Linux 上是稳定
 * 契约,几十行就能算准;引一个 micrometer + OSHI 反而把依赖和启动时间都放大。
 *
 * <p><b>速率类指标要两次采样</b>:CPU 百分比与网速都是「增量 ÷ 时间」,单次读只能得到累计值。
 * 这里保留上一次的采样(CPU jiffies、网卡字节数、时间戳),下次调用时算差值。第一次调用
 * 没有基准,百分比先给 0、速率先给 null(前端显示「—」),不要拿开机以来的平均值充数。
 *
 * <p>非 Linux 环境(本机 macOS 调试)读不到 /proc:返回 {@code supported=false},
 * 面板据此把卡片收起来,而不是显示一串 0。
 */
public final class HostStats
{
    private static final Logger log = LoggerFactory.getLogger(HostStats.class);

    /** 多个面板同时轮询时,共享采样结果以保留速率指标的时间差。 */
    private static final long MIN_SAMPLE_INTERVAL_MS = 300;

    private Map<String, Object> lastSample;
    private long lastCpuTotal = -1;
    private long lastCpuIdle = -1;
    private long lastNetRx = -1;
    private long lastNetTx = -1;
    private long lastSampleAt;
    private double lastCpuPercent;
    private Double lastRxPerSec;
    private Double lastTxPerSec;

    /**
     * 采一次。
     *
     * @return 面板直接渲染的字段(见类注释);取不到的项给 null,别编 0
     */
    public synchronized Map<String, Object> sample()
    {
        long now = System.currentTimeMillis();
        if (lastSample != null && now >= lastSampleAt && now - lastSampleAt < MIN_SAMPLE_INTERVAL_MS)
        {
            return lastSample;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        Path procStat = Paths.get("/proc/stat");
        if (!Files.isReadable(procStat))
        {
            out.put("supported", false);
            return out;
        }
        out.put("supported", true);

        Map<String, Object> host = new LinkedHashMap<>();
        host.put("name", hostname());
        host.put("platform", System.getProperty("os.name") + " " + System.getProperty("os.version"));
        host.put("arch", System.getProperty("os.arch"));
        host.put("cores", Runtime.getRuntime().availableProcessors());
        host.put("uptimeSeconds", uptimeSeconds());
        out.put("host", host);

        // ---- CPU:两次 tick 差
        long[] cpu = readCpuTicks();
        if (cpu != null)
        {
            if (lastCpuTotal >= 0)
            {
                long totalDelta = cpu[0] - lastCpuTotal;
                long idleDelta = cpu[1] - lastCpuIdle;
                if (totalDelta > 0)
                {
                    lastCpuPercent = round2(100.0 * (totalDelta - idleDelta) / totalDelta);
                }
            }
            lastCpuTotal = cpu[0];
            lastCpuIdle = cpu[1];
        }
        Map<String, Object> cpuOut = new LinkedHashMap<>();
        cpuOut.put("percent", lastCpuPercent);
        cpuOut.put("cores", Runtime.getRuntime().availableProcessors());
        out.put("cpu", cpuOut);

        // ---- 内存:MemTotal / MemAvailable(kB)
        long[] mem = readMemoryKb();
        Map<String, Object> memory = new LinkedHashMap<>();
        if (mem != null && mem[0] > 0)
        {
            long totalBytes = mem[0] * 1024;
            long availableBytes = mem[1] * 1024;
            long usedBytes = Math.max(0, totalBytes - availableBytes);
            memory.put("totalBytes", totalBytes);
            memory.put("usedBytes", usedBytes);
            memory.put("percent", round2(100.0 * usedBytes / totalBytes));
        }
        out.put("memory", memory);

        // ---- 磁盘:根分区
        Map<String, Object> disk = new LinkedHashMap<>();
        try
        {
            FileStore store = Files.getFileStore(Paths.get("/"));
            long total = store.getTotalSpace();
            long usable = Math.max(0, store.getUsableSpace());
            long used = Math.max(0, total - usable);
            disk.put("totalBytes", total);
            disk.put("usedBytes", used);
            disk.put("percent", total > 0 ? round2(100.0 * used / total) : null);
        }
        catch (IOException e)
        {
            log.debug("读取磁盘用量失败: {}", e.getMessage());
        }
        out.put("disk", disk);

        // ---- 负载
        double[] load = readLoadAverage();
        if (load != null)
        {
            Map<String, Object> loadOut = new LinkedHashMap<>();
            loadOut.put("one", load[0]);
            loadOut.put("five", load[1]);
            loadOut.put("fifteen", load[2]);
            out.put("load", loadOut);
        }

        // ---- 网络:所有非 lo 网卡的字节数之和
        long[] net = readNetBytes();
        Map<String, Object> network = new LinkedHashMap<>();
        if (net != null)
        {
            if (lastNetRx >= 0 && now > lastSampleAt)
            {
                double seconds = (now - lastSampleAt) / 1000.0;
                if (seconds > 0)
                {
                    lastRxPerSec = round2(Math.max(0, net[0] - lastNetRx) / seconds);
                    lastTxPerSec = round2(Math.max(0, net[1] - lastNetTx) / seconds);
                }
            }
            lastNetRx = net[0];
            lastNetTx = net[1];
            network.put("rxBytesPerSec", lastRxPerSec);
            network.put("txBytesPerSec", lastTxPerSec);
            network.put("rxBytesTotal", net[0]);
            network.put("txBytesTotal", net[1]);
        }
        out.put("network", network);

        lastSampleAt = now;
        out.put("collectedAt", now);
        lastSample = out;
        return out;
    }

    /** @return {total, idle} jiffies;读不到返回 null */
    private long[] readCpuTicks()
    {
        try
        {
            String text = Files.readString(Paths.get("/proc/stat"), StandardCharsets.UTF_8);
            for (String line : text.split("\n"))
            {
                if (!line.startsWith("cpu "))
                {
                    continue;
                }
                String[] parts = line.trim().split("\\s+");
                long total = 0;
                long idle = 0;
                // guest 和 guest_nice 已包含在 user 和 nice 中。
                for (int i = 1; i < Math.min(parts.length, 9); i++)
                {
                    long value = Long.parseLong(parts[i]);
                    total += value;
                    if (i == 4 || i == 5)
                    {
                        // idle(4) + iowait(5):两者都算「没干活」
                        idle += value;
                    }
                }
                return new long[] { total, idle };
            }
        }
        catch (IOException | RuntimeException e)
        {
            log.debug("读取 /proc/stat 失败: {}", e.getMessage());
        }
        return null;
    }

    /** @return {totalKb, availableKb};读不到返回 null */
    private long[] readMemoryKb()
    {
        try
        {
            List<String> lines = Files.readAllLines(Paths.get("/proc/meminfo"), StandardCharsets.UTF_8);
            long total = 0;
            long available = -1;
            for (String line : lines)
            {
                if (line.startsWith("MemTotal:"))
                {
                    total = firstNumber(line);
                }
                else if (line.startsWith("MemAvailable:"))
                {
                    available = firstNumber(line);
                }
            }
            if (total > 0)
            {
                return new long[] { total, available >= 0 ? available : 0 };
            }
        }
        catch (IOException | RuntimeException e)
        {
            log.debug("读取 /proc/meminfo 失败: {}", e.getMessage());
        }
        return null;
    }

    private double[] readLoadAverage()
    {
        try
        {
            String text = Files.readString(Paths.get("/proc/loadavg"), StandardCharsets.UTF_8).trim();
            String[] parts = text.split("\\s+");
            if (parts.length >= 3)
            {
                return new double[] {
                        Double.parseDouble(parts[0]),
                        Double.parseDouble(parts[1]),
                        Double.parseDouble(parts[2]) };
            }
        }
        catch (IOException | RuntimeException e)
        {
            log.debug("读取 /proc/loadavg 失败: {}", e.getMessage());
        }
        return null;
    }

    /** @return {rxBytes, txBytes}(所有非 lo 网卡之和);读不到返回 null */
    private long[] readNetBytes()
    {
        try
        {
            List<String> lines = Files.readAllLines(Paths.get("/proc/net/dev"), StandardCharsets.UTF_8);
            long rx = 0;
            long tx = 0;
            for (String line : lines)
            {
                int colon = line.indexOf(':');
                if (colon <= 0)
                {
                    continue;
                }
                String name = line.substring(0, colon).trim();
                if ("lo".equals(name))
                {
                    continue;
                }
                String[] fields = line.substring(colon + 1).trim().split("\\s+");
                // 接收:bytes(0);发送:bytes(8)
                if (fields.length >= 9)
                {
                    rx += Long.parseLong(fields[0]);
                    tx += Long.parseLong(fields[8]);
                }
            }
            return new long[] { rx, tx };
        }
        catch (IOException | RuntimeException e)
        {
            log.debug("读取 /proc/net/dev 失败: {}", e.getMessage());
        }
        return null;
    }

    private Long uptimeSeconds()
    {
        try
        {
            String text = Files.readString(Paths.get("/proc/uptime"), StandardCharsets.UTF_8).trim();
            return (long) Double.parseDouble(text.split("\\s+")[0]);
        }
        catch (IOException | RuntimeException e)
        {
            return null;
        }
    }

    private String hostname()
    {
        try
        {
            return InetAddress.getLocalHost().getHostName();
        }
        catch (IOException e)
        {
            try
            {
                return Files.readString(Paths.get("/proc/sys/kernel/hostname"), StandardCharsets.UTF_8).trim();
            }
            catch (IOException ignored)
            {
                return null;
            }
        }
    }

    private static long firstNumber(String line)
    {
        String[] parts = line.trim().split("\\s+");
        if (parts.length >= 2)
        {
            try
            {
                return Long.parseLong(parts[1]);
            }
            catch (NumberFormatException ignored)
            {
                return 0;
            }
        }
        return 0;
    }

    private static double round2(double value)
    {
        return Math.round(value * 100.0) / 100.0;
    }
}
