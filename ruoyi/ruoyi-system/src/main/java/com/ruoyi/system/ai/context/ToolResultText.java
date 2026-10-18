package com.ruoyi.system.ai.context;

import java.util.Locale;
import java.util.Set;

/**
 * 「一条工具结果进上下文时长什么样」的<b>唯一产出点</b>。
 *
 * <p>这个量原先在三个地方各算一遍,公式还不一致:
 * <ul>
 *   <li>本轮装配({@code RecordingToolCallback.capForModel})—— 行数 + 字符两道截断</li>
 *   <li>跨轮重建({@code DbChatMemory.resolveToolData})—— 只有字符截断</li>
 *   <li>tokens 列({@code ChatMessageRecorder.recordToolCall})—— 只有字符截断</li>
 * </ul>
 * 于是「行多字符少」的输出(ls -R / find / 大 CSV,正是加行数截断要治的那类)本轮被截到
 * 2000 行,下一轮重建时又自己长回全量:重建出的不是模型当时看到的那条消息,
 * 消息前缀也从这里断掉,上游 KV-cache 白维护。
 *
 * <p>所以规则收在这一处,三个调用方都从这里取。<b>以后再加截断维度(按 token、按结构……)
 * 只改这里</b>,计量与重建自动跟上 —— 不必再记得同步另外两个文件。
 *
 * <p>幂等:{@code cap(cap(x)) == cap(x)}。跨轮重建对已截断的文本再跑一次不会二次劣化,
 * 「重建结果 == 本轮所见」这条不变量才立得住。<b>方向必须随工具名推导</b>(见 {@link #keepFor}):
 * 若本轮按保尾裁、重建时按两端裁,同一条结果每轮长得不一样,前缀照样断。
 *
 * @author ruoyi
 */
public final class ToolResultText
{
    /** 与 {@code ai.chat.tool.max-result-chars} 的缺省值同源,供 @Value 占位符复用 */
    public static final int DEFAULT_MAX_CHARS = 30000;

    /** 与 {@code ai.chat.tool.max-result-lines} 的缺省值同源,供 @Value 占位符复用 */
    public static final int DEFAULT_MAX_LINES = 2000;

    /**
     * 超限时往哪一侧保留 —— 对标 pi 的 {@code truncateHead} / {@code truncateTail}。
     *
     * <p><b>为什么不是 100% / 0%</b>:工具自己已经按同一方向裁过一次(bash 保尾 2000 行、
     * read 保头 2000 行),并把<b>唯一的找回线索放在相反的一端</b> —— bash 把退出码与
     * 「全文:xxx」写在头部,read 把「Continue with offset=N」写在尾部。这一层若一刀切,
     * 裁掉的正是那条线索:模型既不知道结果不全,也不知道怎么拿到剩下的部分。
     * 所以给相反端留一小块余量(几千字符,足够装下那几行提示),其余给主方向。
     */
    public enum Keep
    {
        /** 保头:文件读取、检索类,正文从头往下排,尾部只有工具自己的「继续读」提示 */
        HEAD(0.85),

        /** 保尾:命令执行类,结论(编译错误、失败断言、堆栈、退出码)全在末尾 */
        TAIL(0.15),

        /** 两端各留一半:未知工具(MCP / 渠道工具)没有方向证据,维持改造前的行为 */
        BOTH(0.5);

        private final double headRatio;

        Keep(double headRatio)
        {
            this.headRatio = headRatio;
        }
    }

    /** 命令执行类工具名(含历史别名):输出结论在尾部。 */
    private static final Set<String> TAIL_TOOLS = Set.of(
            "bash", "shell", "runshell", "runcommand", "powershell", "cmd", "exec", "runpython");

    /** 读取/检索类工具名(含历史别名):输出从头往下排,且「怎么接着读」的提示在尾部。 */
    private static final Set<String> HEAD_TOOLS = Set.of(
            "read", "readfile", "grep", "find", "ls", "listfiles", "glob", "search", "tree");

    private ToolResultText()
    {
    }

    /**
     * 按工具名推导截断方向。<b>三个调用方都必须经这里取</b>,否则同一条结果在本轮与跨轮
     * 重建时方向不同,等于每轮都把消息前缀改一遍。
     *
     * <p>名字匹配而不是按 {@code toolSource} 判断:{@code exec-tools-mode=mcp} 时 bash/read
     * 这批工具的 source 是 "mcp",但它们就是同一批类(远端复用 {@code ShellTool}/{@code FileTools}),
     * 输出形状与本地完全一致。按 source 判断会在切换部署模式时整批退化成 BOTH。
     *
     * @param toolName 工具名,null / 未知名一律 {@link Keep#BOTH}
     */
    public static Keep keepFor(String toolName)
    {
        if (toolName == null || toolName.isBlank())
        {
            return Keep.BOTH;
        }
        String name = toolName.trim().toLowerCase(Locale.ROOT);
        if (TAIL_TOOLS.contains(name))
        {
            return Keep.TAIL;
        }
        return HEAD_TOOLS.contains(name) ? Keep.HEAD : Keep.BOTH;
    }

    /**
     * 按上限裁出「进上下文的正文」,方向按 {@link Keep#BOTH}(未知工具)。
     *
     * @see #cap(String, int, int, Keep)
     */
    public static String cap(String raw, int maxLines, int maxChars)
    {
        return cap(raw, maxLines, maxChars, Keep.BOTH);
    }

    /**
     * 按上限裁出「进上下文的正文」。
     *
     * <p>两道截断是<b>独立维度</b>:行数管信息密度,字符数管上下文成本。先行后字符 ——
     * 反过来会先把长行切碎,行数统计跟着失真。
     *
     * @param raw      工具返回原文
     * @param maxLines 行数上限,{@code <= 0} 表示不限
     * @param maxChars 字符上限,{@code <= 0} 表示不限
     * @param keep     超限时保哪一侧,见 {@link #keepFor}
     */
    public static String cap(String raw, int maxLines, int maxChars, Keep keep)
    {
        if (raw == null)
        {
            return null;
        }
        Keep dir = keep == null ? Keep.BOTH : keep;
        String capped = maxLines > 0 ? truncateLines(raw, maxLines, dir) : raw;
        return maxChars > 0 ? truncateMiddle(capped, maxChars, dir) : capped;
    }

    /** 字符维度截断,两端各留一半。 */
    public static String truncateMiddle(String s, int max)
    {
        return truncateMiddle(s, max, Keep.BOTH);
    }

    /**
     * 字符维度截断,省略中间、按 {@code keep} 分配两端配额。
     *
     * <p>省略提示写明确切字符数并给出下一步建议:模型看到「中间省略」才知道信息不全,
     * 否则它会把截断处当成真实结尾继续推理。
     */
    public static String truncateMiddle(String s, int max, Keep keep)
    {
        if (s == null || s.length() <= max)
        {
            return s;
        }
        String probe = "\n…[中间省略 " + s.length() + " 字符。如需被省略的部分，请缩小查询范围后重新调用本工具]…\n";
        int keepChars = max - probe.length();
        if (keepChars <= 0)
        {
            return s.substring(0, max);
        }
        int head = splitHead(keepChars, keep);
        int tail = keepChars - head;
        String marker = "\n…[中间省略 " + (s.length() - keepChars) + " 字符。如需被省略的部分，请缩小查询范围后重新调用本工具]…\n";
        return s.substring(0, head) + marker + s.substring(s.length() - tail);
    }

    /** 行数维度截断,两端各留一半。 */
    public static String truncateLines(String s, int maxLines)
    {
        return truncateLines(s, maxLines, Keep.BOTH);
    }

    /**
     * 行数维度截断,省略中间、按 {@code keep} 分配两端配额。
     *
     * <p>与 {@link #truncateMiddle} 的字符上限互补:{@code ls -R} / {@code find} / 大 CSV
     * 这类输出行数极多但字符数未必超,只卡字符会让它们整段灌进上下文。
     */
    public static String truncateLines(String s, int maxLines, Keep keep)
    {
        if (s == null || maxLines <= 0)
        {
            return s;
        }
        String[] lines = s.split("\\n", -1);
        if (lines.length <= maxLines)
        {
            return s;
        }
        // keep = maxLines - 1:省略说明本身也占一行,不预留的话截出来会比上限多一行
        int keepLines = maxLines - 1;
        int head = splitHead(keepLines, keep);
        int tail = keepLines - head;
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < head; i++)
        {
            sb.append(lines[i]).append('\n');
        }
        sb.append("…[中间省略 ").append(lines.length - keepLines)
                .append(" 行。如需被省略的部分，请缩小查询范围后重新调用本工具]…\n");
        for (int i = lines.length - tail; i < lines.length; i++)
        {
            sb.append(lines[i]);
            if (i < lines.length - 1)
            {
                sb.append('\n');
            }
        }
        return sb.toString();
    }

    /**
     * 配额怎么分给头部。
     *
     * <p>两端都至少留 1(行 / 字符):方向比例再极端也不能把相反端整个抹掉 ——
     * 那一端装着工具自己给的找回线索(见 {@link Keep})。
     */
    private static int splitHead(int budget, Keep keep)
    {
        if (budget <= 1)
        {
            return budget;
        }
        int head = (int) Math.round(budget * keep.headRatio);
        return Math.max(1, Math.min(budget - 1, head));
    }
}
