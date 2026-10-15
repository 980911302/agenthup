package com.ruoyi.system.ai.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.Test;
import org.springframework.util.DigestUtils;

import com.ruoyi.common.exception.ServiceException;

/**
 * 模版包校验规则:清单位置/必需文件/编码与版本/路径安全/大小限制/编码。
 *
 * <p>这些规则是「管理端上传任意 zip」的唯一防线,用测试逐条锁住。
 */
class AiAppTemplatePackageTest
{
    private static final String MANIFEST = "{\"code\":\"html-app\",\"name\":\"测试模版\",\"version\":\"1.0.0\","
            + "\"platformFiles\":[\"AGENTS.md\",\"check.sh\",\"assets/sdk\"]}";

    @Test
    void parsesValidPackage() throws Exception
    {
        byte[] zip = zipOf(Map.of(
                "agenthub.template.json", MANIFEST,
                "index.html", "<html></html>",
                "AGENTS.md", "# 约定",
                "check.sh", "#!/bin/sh\ntrue\n",
                "assets/sdk/runtime.js", "// sdk"));

        AiAppTemplatePackage.ParsedPackage parsed = AiAppTemplatePackage.parse(zip);

        assertEquals("html-app", parsed.manifest().code());
        assertEquals("测试模版", parsed.manifest().name());
        assertEquals("1.0.0", parsed.manifest().version());
        assertEquals(AiAppTemplatePackage.DEFAULT_APP_CONFIG_FILE, parsed.manifest().appConfigFile());
        assertTrue(parsed.manifest().platformFiles().contains("assets/sdk"), parsed.manifest().platformFiles().toString());
        assertEquals(DigestUtils.md5DigestAsHex(zip), parsed.md5());
        assertEquals(zip.length, parsed.sizeBytes());
        assertTrue(parsed.manifestJson().contains("\"code\":\"html-app\""), parsed.manifestJson());
    }

    @Test
    void rejectsMissingManifest() throws Exception
    {
        ServiceException e = assertThrows(ServiceException.class, () -> AiAppTemplatePackage.parse(zipOf(Map.of(
                "index.html", "x", "AGENTS.md", "x"))));
        assertTrue(e.getMessage().contains("agenthub.template.json"), e.getMessage());
    }

    @Test
    void rejectsNestedManifest() throws Exception
    {
        ServiceException e = assertThrows(ServiceException.class, () -> AiAppTemplatePackage.parse(zipOf(Map.of(
                "docs/agenthub.template.json", MANIFEST, "index.html", "x", "AGENTS.md", "x"))));
        assertTrue(e.getMessage().contains("根目录"), e.getMessage());
    }

    @Test
    void rejectsMissingRequiredFiles() throws Exception
    {
        ServiceException e = assertThrows(ServiceException.class, () -> AiAppTemplatePackage.parse(zipOf(Map.of(
                "agenthub.template.json", MANIFEST, "index.html", "x"))));
        assertTrue(e.getMessage().contains("AGENTS.md"), e.getMessage());
    }

    @Test
    void rejectsBadCodeAndVersion() throws Exception
    {
        assertThrows(ServiceException.class, () -> AiAppTemplatePackage.parse(zipOf(Map.of(
                "agenthub.template.json", MANIFEST.replace("\"html-app\"", "\"Bad_Code\""),
                "index.html", "x", "AGENTS.md", "x"))));
        assertThrows(ServiceException.class, () -> AiAppTemplatePackage.parse(zipOf(Map.of(
                "agenthub.template.json", MANIFEST.replace("\"1.0.0\"", "\"1.0\""),
                "index.html", "x", "AGENTS.md", "x"))));
    }

    @Test
    void rejectsUnsafePaths() throws Exception
    {
        assertThrows(ServiceException.class, () -> AiAppTemplatePackage.parse(zipOf(Map.of(
                "agenthub.template.json", MANIFEST, "index.html", "x", "AGENTS.md", "x", "../evil.js", "x"))));
        assertThrows(ServiceException.class, () -> AiAppTemplatePackage.parse(zipOf(Map.of(
                "agenthub.template.json", MANIFEST, "index.html", "x", "AGENTS.md", "x", "/etc/passwd", "x"))));
    }

    @Test
    void rejectsNodeModules() throws Exception
    {
        ServiceException e = assertThrows(ServiceException.class, () -> AiAppTemplatePackage.parse(zipOf(Map.of(
                "agenthub.template.json", MANIFEST, "index.html", "x", "AGENTS.md", "x",
                "node_modules/x/index.js", "x"))));
        assertTrue(e.getMessage().contains("node_modules"), e.getMessage());
    }

    @Test
    void rejectsMissingPlatformFile() throws Exception
    {
        ServiceException e = assertThrows(ServiceException.class, () -> AiAppTemplatePackage.parse(zipOf(Map.of(
                "agenthub.template.json", MANIFEST, "index.html", "x", "AGENTS.md", "x", "check.sh", "x"))));
        // 清单声明的 assets/sdk 不在包里
        assertTrue(e.getMessage().contains("assets/sdk"), e.getMessage());
    }

    @Test
    void rejectsOversizePackage()
    {
        byte[] huge = new byte[(int) AiAppTemplatePackage.MAX_PACKAGE_BYTES + 1];
        ServiceException e = assertThrows(ServiceException.class, () -> AiAppTemplatePackage.parse(huge));
        assertTrue(e.getMessage().contains("20MB"), e.getMessage());
    }

    @Test
    void rejectsOversizeManifest() throws Exception
    {
        String big = "{\"code\":\"html-app\",\"version\":\"1.0.0\",\"description\":\"" + "x".repeat(70_000) + "\"}";
        ServiceException e = assertThrows(ServiceException.class, () -> AiAppTemplatePackage.parse(zipOf(Map.of(
                "agenthub.template.json", big, "index.html", "x", "AGENTS.md", "x"))));
        assertTrue(e.getMessage().contains("64KB"), e.getMessage());
    }

    /** 非 UTF-8(如 GBK)文件名:JDK 抛异常或落替换字符,两条路都要变成可读的中文报错 */
    @Test
    void rejectsNonUtf8EntryNames() throws Exception
    {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out, Charset.forName("GBK")))
        {
            for (String name : new String[] {"agenthub.template.json", "index.html", "AGENTS.md", "说明.txt"})
            {
                zip.putNextEntry(new ZipEntry(name));
                zip.write("x".getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        ServiceException e = assertThrows(ServiceException.class,
                () -> AiAppTemplatePackage.parse(out.toByteArray()));
        assertTrue(e.getMessage().contains("编码"), e.getMessage());
    }

    private static byte[] zipOf(Map<String, String> entries) throws IOException
    {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out, StandardCharsets.UTF_8))
        {
            for (Map.Entry<String, String> entry : new LinkedHashMap<>(entries).entrySet())
            {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return out.toByteArray();
    }
}
