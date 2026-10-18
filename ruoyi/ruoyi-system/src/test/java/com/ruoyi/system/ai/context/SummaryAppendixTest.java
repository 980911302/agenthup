package com.ruoyi.system.ai.context;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 提要附录的格式不变量。
 *
 * <p>核心是<b>可往返</b>:第二次压缩要把上一份提要交给模型续写,附录必须先摘下来 ——
 * 跟着喂进去,模型会把文件清单与技能规则抄进新提要,代码再拼一次,一份提要里两套。
 */
class SummaryAppendixTest
{
    /** 老格式(压缩器还没有附录时落的库)解析出来就是「正文 = 全文」,不需要数据迁移。 */
    @Test
    void parse_legacySummaryWithoutAppendix_isAllBody()
    {
        SummaryAppendix.Parsed parsed = SummaryAppendix.parse("## 目标\n修一个 bug");

        assertEquals("## 目标\n修一个 bug", parsed.body());
        assertTrue(parsed.readFiles().isEmpty());
        assertTrue(parsed.modifiedFiles().isEmpty());
        assertEquals("", parsed.preservedSection());
    }

    @Test
    void parse_nullOrBlank_isEmpty()
    {
        assertTrue(SummaryAppendix.parse(null).isEmpty());
        assertTrue(SummaryAppendix.parse("   ").isEmpty());
    }

    /** 拼出去再读回来,四部分都不能串位 —— 这条一旦破,增量更新就会把附录喂给模型。 */
    @Test
    void composeThenParse_roundTrips()
    {
        String stored = "## 目标\n接着改"
                + SummaryAppendix.formatFileOperations(List.of("a/A.java"), List.of("b/B.java"))
                + "\n\n" + SummaryAppendix.PRESERVED_HEADER + "\n\n写作技能:第一步定选题。";

        SummaryAppendix.Parsed parsed = SummaryAppendix.parse(stored);

        assertEquals("## 目标\n接着改", parsed.body(), "正文不能带上附录");
        assertEquals(List.of("a/A.java"), parsed.readFiles());
        assertEquals(List.of("b/B.java"), parsed.modifiedFiles());
        assertTrue(parsed.preservedSection().startsWith(SummaryAppendix.PRESERVED_HEADER));
        assertTrue(parsed.preservedSection().contains("第一步定选题"), "规则原文要能原样搬走");
    }

    /** 两个清单都空时不能多出一截空壳:没碰过文件的会话提要应当与正文逐字相同。 */
    @Test
    void formatFileOperations_emptyLists_producesNothing()
    {
        assertEquals("", SummaryAppendix.formatFileOperations(List.of(), List.of()));
    }

    /**
     * 清单是跨压缩累计的,不设上限会单调增长,最后提要的大头变成一张文件名列表。
     * 超出部分只报个数,且那行提示不能在下一次压缩被当成路径读回来。
     */
    @Test
    void formatFileOperations_capsListAndOverflowLineIsNotReparsedAsPath()
    {
        List<String> many = new java.util.ArrayList<>();
        for (int i = 0; i < SummaryAppendix.MAX_FILES_PER_LIST + 30; i++)
        {
            many.add(String.format("src/F%03d.java", i));
        }

        String section = SummaryAppendix.formatFileOperations(many, List.of());

        assertTrue(section.contains("…另有 30 个文件未列出"), section);
        assertEquals(SummaryAppendix.MAX_FILES_PER_LIST,
                SummaryAppendix.parse("body" + section).readFiles().size(),
                "溢出提示行不是路径,不能回灌成清单项");
    }

    // —— 文件读写台账 ——

    /** read / write / edit 三类分开;grep、find、ls 的 path 是搜索目录,收进来只会灌满目录名。 */
    @Test
    void fileOps_classifiesByToolName()
    {
        SummaryAppendix.FileOps ops = new SummaryAppendix.FileOps(null, null);
        ops.record("read", "{\"path\":\"src/Read.java\"}");
        ops.record("write", "{\"path\":\"src/New.java\",\"content\":\"x\"}");
        ops.record("edit", "{\"path\":\"src/Edit.java\"}");
        ops.record("grep", "{\"pattern\":\"foo\",\"path\":\"src\"}");
        ops.record("ls", "{\"path\":\"src\"}");
        ops.record("find", "{\"pattern\":\"*.java\",\"path\":\"src\"}");

        assertEquals(List.of("src/Read.java"), ops.readFiles());
        assertEquals(List.of("src/Edit.java", "src/New.java"), ops.modifiedFiles(), "改动清单按路径排序");
        assertFalse(ops.readFiles().contains("src"), "检索类工具的目录不该进清单");
    }

    /** 读过又改过的文件只算「改动」:两张清单都列一遍纯属浪费提要空间。 */
    @Test
    void fileOps_readThenEdited_countsAsModifiedOnly()
    {
        SummaryAppendix.FileOps ops = new SummaryAppendix.FileOps(null, null);
        ops.record("read", "{\"path\":\"src/Same.java\"}");
        ops.record("edit", "{\"path\":\"src/Same.java\"}");

        assertTrue(ops.readFiles().isEmpty());
        assertEquals(List.of("src/Same.java"), ops.modifiedFiles());
    }

    /**
     * 跨压缩累计:{@code selectVisible} 只返回上次压缩点之后的消息,
     * 第二次压缩看不见第一次读过的文件 —— 不累计就等于一次压缩把会话碰过的文件清零。
     */
    @Test
    void fileOps_seedsFromPreviousSummary()
    {
        SummaryAppendix.FileOps ops = new SummaryAppendix.FileOps(
                List.of("old/Read.java"), List.of("old/Edit.java"));
        ops.record("read", "{\"path\":\"new/Read.java\"}");

        assertEquals(List.of("new/Read.java", "old/Read.java"), ops.readFiles());
        assertEquals(List.of("old/Edit.java"), ops.modifiedFiles());
    }

    /** 入参 JSON 畸形(被截断、根本不是 JSON)时安静跳过:台账不能掀翻压缩。 */
    @Test
    void fileOps_malformedArgs_ignored()
    {
        SummaryAppendix.FileOps ops = new SummaryAppendix.FileOps(null, null);
        ops.record("read", "{\"path\":\"a.java\"");
        ops.record("read", "not json at all");
        ops.record("read", "{}");
        ops.record("read", null);
        ops.record(null, "{\"path\":\"a.java\"}");

        assertTrue(ops.isEmpty(), "一条都不该记下来");
    }
}
