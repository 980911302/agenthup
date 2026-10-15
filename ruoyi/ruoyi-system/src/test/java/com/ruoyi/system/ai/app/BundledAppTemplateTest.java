package com.ruoyi.system.ai.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

/**
 * 仓库内模版源码(app-templates/ 下每个带 agenthub.template.json 的目录)必须始终能通过上传校验:
 * 谁先改坏模版源码、或先收紧校验规则,这个测试就会亮灯。
 *
 * <p>测试从模块目录(ruoyi/ruoyi-system)向上两级定位仓库根,找不到模版目录则跳过
 * (例如在只含模块的构建环境里)。
 */
class BundledAppTemplateTest
{
    @Test
    void allBundledTemplatesPassPackageValidation() throws Exception
    {
        Path repoRoot = Paths.get(System.getProperty("user.dir")).toAbsolutePath().normalize();
        Path templatesRoot = repoRoot.resolve("../..").normalize().resolve("app-templates");
        Assumptions.assumeTrue(Files.isDirectory(templatesRoot), "仓库内模版目录不存在,跳过: " + templatesRoot);

        List<Path> templateDirs;
        try (Stream<Path> stream = Files.list(templatesRoot))
        {
            templateDirs = stream.filter(Files::isDirectory)
                    .filter(dir -> Files.isRegularFile(dir.resolve("agenthub.template.json")))
                    .sorted()
                    .toList();
        }
        assertFalse(templateDirs.isEmpty(), "app-templates 下应至少有一个模版目录: " + templatesRoot);

        for (Path dir : templateDirs)
        {
            AiAppTemplatePackage.ParsedPackage parsed = AiAppTemplatePackage.parse(zipDirectory(dir));
            String name = dir.getFileName().toString();
            assertEquals(name, parsed.manifest().code(), "模版目录名应与清单 code 一致: " + dir);
            assertTrue(parsed.manifest().platformFiles().contains("AGENTS.md"),
                    "AGENTS.md 应在 platformFiles 中: " + dir);
            assertTrue(parsed.manifest().platformFiles().contains("check.sh"),
                    "check.sh 应在 platformFiles 中: " + dir);
            assertTrue(parsed.manifest().platformFiles().contains(parsed.manifest().appConfigFile()),
                    "appConfigFile 应在 platformFiles 中: " + dir);
        }
    }

    private static byte[] zipDirectory(Path dir) throws IOException
    {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out, StandardCharsets.UTF_8);
                Stream<Path> paths = Files.walk(dir))
        {
            for (Path path : paths.filter(Files::isRegularFile).sorted().toList())
            {
                String name = dir.relativize(path).toString().replace('\\', '/');
                zip.putNextEntry(new ZipEntry(name));
                zip.write(Files.readAllBytes(path));
                zip.closeEntry();
            }
        }
        return out.toByteArray();
    }
}
