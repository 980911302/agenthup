package com.ruoyi.system.ai.context;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

/**
 * 前情提要的「附录」格式 —— 摘要正文之后那几段<b>不经摘要模型、由代码直接拼接</b>的内容。
 *
 * <p>一份落库的 SUMMARY 行长这样:
 * <pre>
 * {模型写的结构化提要}
 *
 * &lt;read-files&gt;…&lt;/read-files&gt;
 * &lt;modified-files&gt;…&lt;/modified-files&gt;
 *
 * ## 已加载的技能规则(原文保留,继续按其执行)
 * {规则原文}
 * </pre>
 *
 * <p><b>为什么附录要能被反向解析</b>:第二次压缩是<b>增量更新</b>(对标 pi 的
 * {@code UPDATE_SUMMARIZATION_INSTRUCTIONS}),要把上一份提要交给模型续写。附录如果跟着
 * 一起喂进去,模型会把文件清单和技能规则原文抄进新提要,然后代码再拼一次 —— 一份提要里
 * 两套清单、两份规则,越压越肥。所以这里负责把附录从正文上<b>摘下来</b>:
 * 正文给模型续写,清单由代码累计合并,规则原文原封不动搬过去。
 *
 * <p><b>为什么文件清单要跨压缩累计</b>:{@code selectVisible} 只返回上一次压缩点之后的消息,
 * 第二次压缩看不见第一次读过的文件。不累计的话,一次压缩就把「这个会话碰过哪些文件」
 * 清零 —— 而这正是写代码会话里最该留下的线索。
 *
 * @author ruoyi
 */
public final class SummaryAppendix
{
    /** 只读过的文件清单段标签(沿用 pi 的标签名,机器可解析) */
    static final String READ_FILES_TAG = "read-files";

    /** 改动过的文件清单段标签 */
    static final String MODIFIED_FILES_TAG = "modified-files";

    /** 技能规则保留段的小标题,{@link #parse} 靠它切出附录尾部 */
    static final String PRESERVED_HEADER = "## 已加载的技能规则(原文保留,继续按其执行)";

    /**
     * 单个清单最多列几个路径。
     *
     * <p>清单是<b>跨压缩累计</b>的,不设上限的话长会话里它会单调增长,最后提要的大头
     * 变成一张文件名列表 —— 压缩反而成了上下文的新增来源。超出部分只报个数:
     * 模型需要的是「碰过哪些文件」的线索,不是完整索引。
     */
    static final int MAX_FILES_PER_LIST = 100;

    /** 读取类工具(含历史别名):只读不改 */
    private static final Set<String> READ_TOOLS = Set.of("read", "readfile");

    /** 整文件写入类工具 */
    private static final Set<String> WRITE_TOOLS = Set.of("write", "writefile");

    /** 局部编辑类工具 */
    private static final Set<String> EDIT_TOOLS = Set.of("edit", "editfile");

    private SummaryAppendix()
    {
    }

    /** 一份落库提要拆出来的四部分。 */
    public record Parsed(String body, List<String> readFiles, List<String> modifiedFiles,
                         String preservedSection)
    {
        public boolean isEmpty()
        {
            return (body == null || body.isBlank()) && readFiles.isEmpty()
                    && modifiedFiles.isEmpty() && preservedSection.isEmpty();
        }
    }

    /**
     * 把落库的提要拆成「正文 + 文件清单 + 技能规则段」。
     *
     * <p>老格式(没有任何附录)解析出来就是「正文 = 全文、清单为空」,不需要迁移。
     */
    public static Parsed parse(String stored)
    {
        if (stored == null || stored.isBlank())
        {
            return new Parsed("", List.of(), List.of(), "");
        }
        int cut = stored.length();
        for (String marker : new String[]{"<" + READ_FILES_TAG + ">", "<" + MODIFIED_FILES_TAG + ">",
                PRESERVED_HEADER})
        {
            int at = stored.indexOf(marker);
            if (at >= 0 && at < cut)
            {
                cut = at;
            }
        }
        String body = stored.substring(0, cut).trim();
        int preservedAt = stored.indexOf(PRESERVED_HEADER);
        String preserved = preservedAt >= 0 ? stored.substring(preservedAt) : "";
        return new Parsed(body, parseList(stored, READ_FILES_TAG),
                parseList(stored, MODIFIED_FILES_TAG), preserved);
    }

    /** 取一个清单段里的路径(一行一个);段缺失或为空返回空表。 */
    private static List<String> parseList(String stored, String tag)
    {
        String open = "<" + tag + ">";
        String close = "</" + tag + ">";
        int from = stored.indexOf(open);
        if (from < 0)
        {
            return List.of();
        }
        int to = stored.indexOf(close, from);
        if (to < 0)
        {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (String line : stored.substring(from + open.length(), to).split("\n"))
        {
            String path = line.trim();
            // 溢出提示行(「…另有 N 个文件」)不是路径,不能回灌成清单项
            if (!path.isEmpty() && !path.startsWith("…"))
            {
                out.add(path);
            }
        }
        return out;
    }

    /**
     * 渲染文件清单段,接在提要正文之后。两个清单都空时返回空串 ——
     * 没碰过文件的会话不该因为压缩多出一截空壳。
     */
    public static String formatFileOperations(List<String> readFiles, List<String> modifiedFiles)
    {
        StringBuilder sb = new StringBuilder();
        appendList(sb, READ_FILES_TAG, readFiles);
        appendList(sb, MODIFIED_FILES_TAG, modifiedFiles);
        return sb.toString();
    }

    private static void appendList(StringBuilder sb, String tag, List<String> files)
    {
        if (files == null || files.isEmpty())
        {
            return;
        }
        sb.append("\n\n<").append(tag).append('>');
        int shown = Math.min(files.size(), MAX_FILES_PER_LIST);
        for (int i = 0; i < shown; i++)
        {
            sb.append('\n').append(files.get(i));
        }
        if (files.size() > shown)
        {
            sb.append("\n…另有 ").append(files.size() - shown).append(" 个文件未列出");
        }
        sb.append("\n</").append(tag).append('>');
    }

    /**
     * 压缩范围内的文件读写台账。
     *
     * <p>路径从 {@code tool_args} 的 {@code path} 参数取 —— 压缩器本来就要遍历这批行渲染历史,
     * 顺手算完,不额外查库。
     */
    public static final class FileOps
    {
        private final Set<String> read = new LinkedHashSet<>();
        private final Set<String> modified = new LinkedHashSet<>();

        /** @param seedRead/seedModified 上一份提要里的清单,用于跨压缩累计 */
        public FileOps(Collection<String> seedRead, Collection<String> seedModified)
        {
            if (seedRead != null)
            {
                read.addAll(seedRead);
            }
            if (seedModified != null)
            {
                modified.addAll(seedModified);
            }
        }

        /**
         * 记一笔工具调用。只认 read/write/edit 三类 ——
         * grep/find/ls 的 {@code path} 是搜索目录而不是具体文件,收进来只会把清单灌满目录名。
         */
        public void record(String toolName, String argsJson)
        {
            if (toolName == null || argsJson == null || argsJson.isBlank())
            {
                return;
            }
            String name = toolName.trim().toLowerCase(Locale.ROOT);
            boolean isRead = READ_TOOLS.contains(name);
            boolean isWrite = WRITE_TOOLS.contains(name) || EDIT_TOOLS.contains(name);
            if (!isRead && !isWrite)
            {
                return;
            }
            String path = extractPath(argsJson);
            if (path == null)
            {
                return;
            }
            if (isWrite)
            {
                modified.add(path);
            }
            else
            {
                read.add(path);
            }
        }

        /** 只读过的文件(改过的归到 modified,不在这里重复出现),按路径排序保证提要稳定。 */
        public List<String> readFiles()
        {
            Set<String> sorted = new TreeSet<>(read);
            sorted.removeAll(modified);
            return List.copyOf(sorted);
        }

        public List<String> modifiedFiles()
        {
            return List.copyOf(new TreeSet<>(modified));
        }

        public boolean isEmpty()
        {
            return read.isEmpty() && modified.isEmpty();
        }

        /** 入参 JSON 畸形(被截断、非 JSON)时返回 null:台账是锦上添花,不能掀翻压缩。 */
        private static String extractPath(String argsJson)
        {
            try
            {
                JSONObject obj = JSON.parseObject(argsJson);
                String path = obj == null ? null : obj.getString("path");
                return path == null || path.isBlank() ? null : path.trim();
            }
            catch (Exception e)
            {
                return null;
            }
        }
    }
}
