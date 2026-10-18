package com.ruoyi.system.ai.app;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipInputStream;

import org.springframework.util.DigestUtils;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ruoyi.common.exception.ServiceException;

/**
 * 应用模版包解析与校验。
 *
 * <p>规则(与 baize 的 light-app 模版体系同构,去掉平台特有部分):
 * <ul>
 *   <li>zip ≤ 20MB、条目 ≤ 2000、解压后 ≤ 100MB、清单 ≤ 64KB;</li>
 *   <li>清单 {@code agenthub.template.json} 必须在根目录;必需文件 {@code index.html}、{@code AGENTS.md};</li>
 *   <li>{@code platformFiles} 声明的条目必须在包内真实存在(文件或目录);</li>
 *   <li>拒绝绝对路径 / 盘符 / {@code ..} / {@code node_modules}(zip-slip 与依赖目录防护),
 *       忽略 {@code __MACOSX} 与 {@code .DS_Store};</li>
 *   <li>文件名按 UTF-8 读取,非 UTF-8 打包(常见于 Windows 工具)直接拒绝并提示用打包脚本重打。</li>
 * </ul>
 *
 * <p>校验失败一律 {@link ServiceException},消息面向管理员可读。
 *
 * @author ruoyi
 */
public final class AiAppTemplatePackage
{
    /** 清单文件名(必须位于 zip 根目录) */
    public static final String MANIFEST_FILE = "agenthub.template.json";

    /** 默认运行期配置文件(清单可覆盖) */
    public static final String DEFAULT_APP_CONFIG_FILE = "agenthub.app.json";

    /** 必需文件(相对 zip 根) */
    static final List<String> REQUIRED_FILES = List.of("index.html", "AGENTS.md");

    static final long MAX_PACKAGE_BYTES = 20L * 1024 * 1024;
    static final int MAX_ENTRIES = 2000;
    static final long MAX_UNCOMPRESSED_BYTES = 100L * 1024 * 1024;
    static final int MAX_MANIFEST_BYTES = 64 * 1024;
    static final int MAX_NAME_LENGTH = 64;
    static final int MAX_DESCRIPTION_LENGTH = 512;

    static final Pattern CODE_PATTERN = Pattern.compile("[a-z][a-z0-9-]{1,63}");
    static final Pattern VERSION_PATTERN = Pattern.compile("\\d+\\.\\d+\\.\\d+(?:[-+][0-9A-Za-z.-]+)?");
    static final Pattern WINDOWS_DRIVE_PATTERN = Pattern.compile("^[A-Za-z]:");

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    /**
     * 文件名编码问题的统一文案 —— JDK 有三条路会走到这里(REPLACE 落 \uFFFD、
     * REPORT 抛 IllegalArgumentException、读 LOC header 抛 ZipException),
     * 抽成常量免得改文案时漏掉其中一条。
     */
    private static final String ENTRY_NAME_ENCODING_ERROR =
            "模版包文件名编码非法,请用 app-templates/pack.sh 重新打包(UTF-8)";

    /** 解析结果:规范化清单 + 落库用 JSON + 包指纹 */
    public record ParsedPackage(AiAppTemplateManifest manifest, String manifestJson, String md5, long sizeBytes)
    {
    }

    private AiAppTemplatePackage()
    {
    }

    /**
     * 这个 {@link ZipException} 是不是「条目名不是合法 UTF-8」。
     *
     * <p><b>只能按消息文本认</b>:JDK 没为它单设异常类型,而真正损坏的 zip 抛的也是
     * ZipException,看类型区分不出来。措辞随 JDK 变时这里会退回「非法 zip」那条文案,
     * 也就是退化成改造前的行为,不会误判成别的东西。{@code AiAppTemplatePackageTest} 守着这条线。
     */
    private static boolean isBadEntryName(IOException e)
    {
        if (!(e instanceof ZipException))
        {
            return false;
        }
        String message = e.getMessage();
        return message != null && message.contains("bad entry name");
    }

    public static ParsedPackage parse(byte[] content)
    {
        if (content == null || content.length == 0)
        {
            throw new ServiceException("模版包为空");
        }
        if (content.length > MAX_PACKAGE_BYTES)
        {
            throw new ServiceException("模版包超过 20MB 上限");
        }

        Set<String> files = new HashSet<>();
        Set<String> dirs = new HashSet<>();
        byte[] manifestBytes = null;
        boolean nestedManifest = false;
        int entryCount = 0;
        long totalBytes = 0L;

        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(content), StandardCharsets.UTF_8))
        {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null)
            {
                String name = entry.getName() == null ? "" : entry.getName().replace('\\', '/');
                if (name.isBlank() || name.startsWith("__MACOSX/") || name.endsWith(".DS_Store"))
                {
                    continue;
                }
                // UTF-8 解码失败时 Java 用替换字符兜底而不是报错,这里显式拦掉(常见于 Windows 工具打的中文名包)
                if (name.indexOf('\uFFFD') >= 0)
                {
                    throw new ServiceException(ENTRY_NAME_ENCODING_ERROR);
                }
                boolean directory = name.endsWith("/");
                String normalized = directory ? name.substring(0, name.length() - 1) : name;
                validateEntryPath(normalized);
                if (hasSegment(normalized, "node_modules"))
                {
                    throw new ServiceException("模版包不能包含 node_modules 目录: " + normalized);
                }

                if (++entryCount > MAX_ENTRIES)
                {
                    throw new ServiceException("模版包条目数超过 " + MAX_ENTRIES + " 上限");
                }

                // 完整读出统计真实解压体积(ZipInputStream 的 size 字段不可靠),顺带收集清单内容
                boolean isManifest = !directory && MANIFEST_FILE.equals(normalized);
                if (!isManifest && normalized.endsWith("/" + MANIFEST_FILE))
                {
                    nestedManifest = true;
                }
                ByteArrayOutputStream manifestBuffer = isManifest ? new ByteArrayOutputStream() : null;
                byte[] buffer = new byte[8192];
                int read;
                while ((read = zip.read(buffer)) != -1)
                {
                    totalBytes += read;
                    if (totalBytes > MAX_UNCOMPRESSED_BYTES)
                    {
                        throw new ServiceException("模版包解压后超过 100MB 上限");
                    }
                    if (manifestBuffer != null)
                    {
                        manifestBuffer.write(buffer, 0, read);
                    }
                }
                if (manifestBuffer != null)
                {
                    if (manifestBuffer.size() > MAX_MANIFEST_BYTES)
                    {
                        throw new ServiceException("模版清单超过 64KB 上限");
                    }
                    manifestBytes = manifestBuffer.toByteArray();
                }
                if (directory)
                {
                    dirs.add(normalized);
                }
                else
                {
                    files.add(normalized);
                }
            }
        }
        catch (IllegalArgumentException e)
        {
            // 第二条路:解码器设 REPORT 时抛 IllegalArgumentException(第一条是 REPLACE 落 \uFFFD,循环里已拦)
            throw new ServiceException(ENTRY_NAME_ENCODING_ERROR);
        }
        catch (IOException e)
        {
            // 第三条路:条目名字节不是合法 UTF-8 时,ZipInputStream 读 LOC header 当场抛 ZipException。
            // 它是 IOException 子类,不单独接住就会被报成「非法 zip」—— 用户以为文件损坏,
            // 实际是打包工具(多见于 Windows)用了 GBK 文件名,照提示重新打包就行。
            if (isBadEntryName(e))
            {
                throw new ServiceException(ENTRY_NAME_ENCODING_ERROR);
            }
            throw new ServiceException("模版包解析失败(需为合法 zip): " + e.getMessage());
        }

        if (manifestBytes == null)
        {
            if (nestedManifest)
            {
                throw new ServiceException("模版清单 " + MANIFEST_FILE
                        + " 必须位于压缩包根目录,请用 app-templates/pack.sh 重新打包");
            }
            throw new ServiceException("模版包缺少清单文件 " + MANIFEST_FILE);
        }
        for (String required : REQUIRED_FILES)
        {
            if (!files.contains(required))
            {
                throw new ServiceException("模版包缺少必需文件: " + required);
            }
        }

        AiAppTemplateManifest manifest = parseManifest(manifestBytes);
        for (String platformFile : manifest.platformFiles())
        {
            if (!files.contains(platformFile) && !dirs.contains(platformFile) && !hasFileUnder(files, platformFile))
            {
                throw new ServiceException("清单 platformFiles 声明的条目在包内不存在: " + platformFile);
            }
        }
        return new ParsedPackage(manifest, toManifestJson(manifest),
                DigestUtils.md5DigestAsHex(content), content.length);
    }

    private static AiAppTemplateManifest parseManifest(byte[] bytes)
    {
        JsonNode root;
        try
        {
            root = OBJECT_MAPPER.readTree(new String(bytes, StandardCharsets.UTF_8));
        }
        catch (IOException e)
        {
            throw new ServiceException("模版清单不是合法 JSON: " + e.getMessage());
        }
        if (root == null || !root.isObject())
        {
            throw new ServiceException("模版清单必须是 JSON 对象");
        }

        String code = text(root, "code");
        if (code == null || !CODE_PATTERN.matcher(code).matches())
        {
            throw new ServiceException("模版清单 code 非法(小写字母开头,仅小写字母/数字/连字符,2-64 位): " + code);
        }
        String version = text(root, "version");
        if (version == null || !VERSION_PATTERN.matcher(version).matches())
        {
            throw new ServiceException("模版清单 version 非法(需形如 1.0.0): " + version);
        }
        String name = text(root, "name");
        if (name == null)
        {
            name = code;
        }
        if (name.length() > MAX_NAME_LENGTH)
        {
            throw new ServiceException("模版名称不能超过 " + MAX_NAME_LENGTH + " 个字符");
        }
        String description = text(root, "description");
        if (description != null && description.length() > MAX_DESCRIPTION_LENGTH)
        {
            throw new ServiceException("模版描述不能超过 " + MAX_DESCRIPTION_LENGTH + " 个字符");
        }

        String appConfigFile = text(root, "appConfigFile");
        if (appConfigFile == null)
        {
            appConfigFile = DEFAULT_APP_CONFIG_FILE;
        }
        validateRelativePath(appConfigFile, "appConfigFile");

        List<String> platformFiles = new ArrayList<>();
        JsonNode platformNode = root.get("platformFiles");
        if (platformNode != null && !platformNode.isNull())
        {
            if (!platformNode.isArray())
            {
                throw new ServiceException("清单 platformFiles 必须是数组");
            }
            for (JsonNode item : platformNode)
            {
                String value = item.isTextual() ? item.asText().trim() : "";
                while (value.endsWith("/"))
                {
                    value = value.substring(0, value.length() - 1);
                }
                validateRelativePath(value, "platformFiles 条目");
                platformFiles.add(value);
            }
        }
        return new AiAppTemplateManifest(code, name, description, version, List.copyOf(platformFiles), appConfigFile);
    }

    private static String toManifestJson(AiAppTemplateManifest manifest)
    {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("code", manifest.code());
        map.put("name", manifest.name());
        map.put("description", manifest.description());
        map.put("version", manifest.version());
        map.put("platformFiles", manifest.platformFiles());
        map.put("appConfigFile", manifest.appConfigFile());
        try
        {
            return OBJECT_MAPPER.writeValueAsString(map);
        }
        catch (IOException e)
        {
            throw new ServiceException("模版清单序列化失败: " + e.getMessage());
        }
    }

    /** 读取字符串字段:非文本/空白一律视为缺省 */
    private static String text(JsonNode root, String field)
    {
        JsonNode node = root.get(field);
        if (node == null || !node.isTextual())
        {
            return null;
        }
        String value = node.asText().trim();
        return value.isEmpty() ? null : value;
    }

    /** zip 条目路径安全:不允许绝对路径/盘符/空段/`.`/`..` */
    private static void validateEntryPath(String path)
    {
        if (path.isEmpty() || path.startsWith("/") || WINDOWS_DRIVE_PATTERN.matcher(path).find())
        {
            throw new ServiceException("模版包含非法路径: " + path);
        }
        for (String segment : path.split("/"))
        {
            if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment))
            {
                throw new ServiceException("模版包含非法路径: " + path);
            }
        }
    }

    /** 清单里的相对路径(platformFiles/appConfigFile):与 zip 条目同规则 */
    static void validateRelativePath(String path, String what)
    {
        if (path == null || path.isEmpty() || path.startsWith("/") || WINDOWS_DRIVE_PATTERN.matcher(path).find())
        {
            throw new ServiceException(what + " 非法: " + path);
        }
        for (String segment : path.split("/"))
        {
            if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment))
            {
                throw new ServiceException(what + " 非法: " + path);
            }
        }
    }

    private static boolean hasSegment(String path, String segment)
    {
        for (String part : path.split("/"))
        {
            if (segment.equals(part))
            {
                return true;
            }
        }
        return false;
    }

    /** 目录条目未必被显式打进 zip(部分工具只写文件条目),按前缀兜底判定目录存在 */
    private static boolean hasFileUnder(Set<String> files, String dir)
    {
        String prefix = dir + "/";
        for (String file : files)
        {
            if (file.startsWith(prefix))
            {
                return true;
            }
        }
        return false;
    }
}
