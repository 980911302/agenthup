package com.ruoyi.system.service.impl;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.system.ai.app.AiAppProperties;
import com.ruoyi.system.ai.app.AiAppTemplatePackage;
import com.ruoyi.system.domain.AiAppTemplate;
import com.ruoyi.system.mapper.AiAppTemplateMapper;
import com.ruoyi.system.service.IAiAppTemplateService;

/**
 * 应用模版 服务层实现。
 *
 * <p>包体落盘 {@code {ruoyi.ai.app.template-root}/{templateId}/package.zip}:
 * 先写临时文件再原子改名,避免半截文件;写失败抛异常让事务回滚数据库行。
 *
 * @author ruoyi
 */
@Service
public class AiAppTemplateServiceImpl implements IAiAppTemplateService
{
    private static final Logger log = LoggerFactory.getLogger(AiAppTemplateServiceImpl.class);

    /** 模版包在模版目录内的固定文件名 */
    static final String PACKAGE_FILE_NAME = "package.zip";

    private static final int MAX_FILE_NAME_LENGTH = 200;

    @Autowired
    private AiAppTemplateMapper aiAppTemplateMapper;

    @Autowired
    private AiAppProperties aiAppProperties;

    @Override
    public List<AiAppTemplate> selectAiAppTemplateList(AiAppTemplate query)
    {
        return aiAppTemplateMapper.selectAiAppTemplateList(query);
    }

    @Override
    public AiAppTemplate selectAiAppTemplateById(Long templateId)
    {
        return aiAppTemplateMapper.selectAiAppTemplateById(templateId);
    }

    @Override
    public AiAppTemplate selectDefaultTemplate()
    {
        return aiAppTemplateMapper.selectDefault();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void createAiAppTemplate(AiAppTemplate template, MultipartFile file, String createBy)
    {
        byte[] content = readBytes(file);
        AiAppTemplatePackage.ParsedPackage parsed = AiAppTemplatePackage.parse(content);

        AiAppTemplate existing = aiAppTemplateMapper.selectAiAppTemplateByCodeIncludeDeleted(parsed.manifest().code());
        if (existing != null && !"2".equals(existing.getDelFlag()))
        {
            throw new ServiceException("模版编码已存在: " + parsed.manifest().code());
        }

        String status = normalizeStatus(template.getStatus());
        String isDefault = effectiveDefault(status, normalizeIsDefault(template.getIsDefault()));

        AiAppTemplate row = new AiAppTemplate();
        // 包内解析结果:不信任客户端传值
        row.setTemplateCode(parsed.manifest().code());
        row.setVersion(parsed.manifest().version());
        row.setFileName(originalFileName(file, parsed));
        row.setFileMd5(parsed.md5());
        row.setFileSize(parsed.sizeBytes());
        row.setManifest(parsed.manifestJson());
        // 可编辑字段:客户端没填就从清单取
        row.setTemplateName(StringUtils.hasText(template.getTemplateName())
                ? template.getTemplateName().trim() : parsed.manifest().name());
        row.setDescription(StringUtils.hasText(template.getDescription())
                ? template.getDescription().trim() : parsed.manifest().description());
        row.setSort(template.getSort() != null ? template.getSort() : 0);
        row.setStatus(status);
        row.setIsDefault(isDefault);
        row.setRemark(template.getRemark());
        row.setCreateBy(createBy);
        row.setUpdateBy(createBy);

        if (existing != null)
        {
            // 软删后同码重建:复活旧行,避免撞 uk_ai_app_template_code
            row.setTemplateId(existing.getTemplateId());
            aiAppTemplateMapper.reactivateAiAppTemplate(row);
        }
        else
        {
            aiAppTemplateMapper.insertAiAppTemplate(row);
        }

        writePackage(row.getTemplateId(), content);
        if ("1".equals(isDefault))
        {
            aiAppTemplateMapper.clearDefaultExcept(row.getTemplateId());
        }
        log.info("应用模版已创建: id={} code={} version={}", row.getTemplateId(), row.getTemplateCode(), row.getVersion());
    }

    @Override
    public void updateAiAppTemplate(AiAppTemplate template, String updateBy)
    {
        AiAppTemplate current = requireTemplate(template.getTemplateId());
        String status = StringUtils.hasText(template.getStatus())
                ? normalizeStatus(template.getStatus()) : current.getStatus();
        String isDefault = effectiveDefault(status, StringUtils.hasText(template.getIsDefault())
                ? normalizeIsDefault(template.getIsDefault()) : current.getIsDefault());

        AiAppTemplate row = new AiAppTemplate();
        row.setTemplateId(current.getTemplateId());
        row.setTemplateName(StringUtils.hasText(template.getTemplateName()) ? template.getTemplateName().trim() : null);
        row.setDescription(template.getDescription() == null ? null : template.getDescription().trim());
        row.setSort(template.getSort());
        row.setStatus(status);
        row.setIsDefault(isDefault);
        row.setRemark(template.getRemark());
        row.setUpdateBy(updateBy);
        aiAppTemplateMapper.updateAiAppTemplate(row);
        if ("1".equals(isDefault))
        {
            aiAppTemplateMapper.clearDefaultExcept(current.getTemplateId());
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void replacePackage(Long templateId, MultipartFile file, String updateBy)
    {
        AiAppTemplate current = requireTemplate(templateId);
        byte[] content = readBytes(file);
        AiAppTemplatePackage.ParsedPackage parsed = AiAppTemplatePackage.parse(content);
        if (!parsed.manifest().code().equals(current.getTemplateCode()))
        {
            throw new ServiceException("模版编码与包内清单不一致(" + current.getTemplateCode() + " ≠ "
                    + parsed.manifest().code() + "),如需换编码请新建模版");
        }

        AiAppTemplate row = new AiAppTemplate();
        row.setTemplateId(templateId);
        row.setVersion(parsed.manifest().version());
        row.setFileName(originalFileName(file, parsed));
        row.setFileMd5(parsed.md5());
        row.setFileSize(parsed.sizeBytes());
        row.setManifest(parsed.manifestJson());
        row.setUpdateBy(updateBy);
        aiAppTemplateMapper.updateAiAppTemplate(row);
        writePackage(templateId, content);
        log.info("应用模版包已替换: id={} version={}", templateId, row.getVersion());
    }

    @Override
    public void updateAiAppTemplateStatus(Long templateId, String status, String updateBy)
    {
        requireTemplate(templateId);
        String normalized = normalizeStatus(status);
        AiAppTemplate row = new AiAppTemplate();
        row.setTemplateId(templateId);
        row.setStatus(normalized);
        row.setUpdateBy(updateBy);
        if ("1".equals(normalized))
        {
            // 停用即清默认:停用的模版不能继续作为默认
            row.setIsDefault("0");
        }
        aiAppTemplateMapper.updateAiAppTemplate(row);
    }

    @Override
    public void deleteAiAppTemplateByIds(Long[] templateIds)
    {
        if (templateIds != null)
        {
            for (Long templateId : templateIds)
            {
                requireTemplate(templateId);
            }
        }
        aiAppTemplateMapper.deleteAiAppTemplateByIds(templateIds);
    }

    @Override
    public byte[] readPackage(Long templateId)
    {
        requireTemplate(templateId);
        Path path = templateDir(templateId).resolve(PACKAGE_FILE_NAME);
        if (!Files.isRegularFile(path))
        {
            throw new ServiceException("模版包文件不存在(可能未随库迁移或已被清理): " + path);
        }
        try
        {
            return Files.readAllBytes(path);
        }
        catch (IOException e)
        {
            throw new ServiceException("模版包读取失败: " + e.getMessage());
        }
    }

    // ==================== 内部 ====================

    private AiAppTemplate requireTemplate(Long templateId)
    {
        if (templateId == null)
        {
            throw new ServiceException("模版不存在");
        }
        AiAppTemplate template = aiAppTemplateMapper.selectAiAppTemplateById(templateId);
        if (template == null)
        {
            throw new ServiceException("模版不存在");
        }
        return template;
    }

    private static String normalizeStatus(String status)
    {
        String value = StringUtils.hasText(status) ? status.trim() : "0";
        if (!"0".equals(value) && !"1".equals(value))
        {
            throw new ServiceException("模版状态只能是 0(正常)或 1(停用)");
        }
        return value;
    }

    private static String normalizeIsDefault(String isDefault)
    {
        String value = StringUtils.hasText(isDefault) ? isDefault.trim() : "0";
        if (!"0".equals(value) && !"1".equals(value))
        {
            throw new ServiceException("默认标记只能是 0 或 1");
        }
        return value;
    }

    /** 停用即清默认(与启停接口一致),避免出现「停用的默认模版」 */
    private static String effectiveDefault(String status, String isDefault)
    {
        if ("1".equals(status) && "1".equals(isDefault))
        {
            log.info("模版处于停用状态,已自动清除默认标记");
            return "0";
        }
        return isDefault;
    }

    private byte[] readBytes(MultipartFile file)
    {
        if (file == null || file.isEmpty())
        {
            throw new ServiceException("模版包不能为空");
        }
        try
        {
            return file.getBytes();
        }
        catch (IOException e)
        {
            throw new ServiceException("模版包读取失败: " + e.getMessage());
        }
    }

    /** 包原始文件名:去掉目录与过长部分;为空兜底 {code}-{version}.zip */
    private static String originalFileName(MultipartFile file, AiAppTemplatePackage.ParsedPackage parsed)
    {
        String name = file.getOriginalFilename();
        if (name != null)
        {
            name = name.replace('\\', '/');
            int slash = name.lastIndexOf('/');
            if (slash >= 0)
            {
                name = name.substring(slash + 1);
            }
            name = name.trim();
        }
        if (!StringUtils.hasText(name))
        {
            name = parsed.manifest().code() + "-" + parsed.manifest().version() + ".zip";
        }
        return name.length() > MAX_FILE_NAME_LENGTH
                ? name.substring(name.length() - MAX_FILE_NAME_LENGTH) : name;
    }

    /** 写包:先写临时文件再原子改名,失败不留半截文件 */
    private void writePackage(Long templateId, byte[] content)
    {
        Path dir = templateDir(templateId);
        try
        {
            Files.createDirectories(dir);
            Path temp = Files.createTempFile(dir, "package", ".zip.tmp");
            Files.write(temp, content);
            Files.move(temp, dir.resolve(PACKAGE_FILE_NAME),
                    StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        }
        catch (IOException e)
        {
            throw new ServiceException("模版包落盘失败: " + e.getMessage());
        }
    }

    /** 模版目录:{template-root}/{templateId}/;root 未配置时回退 agent-java/ai/app-templates */
    private Path templateDir(Long templateId)
    {
        String root = aiAppProperties.getTemplateRoot();
        Path base = StringUtils.hasText(root) ? Paths.get(root)
                : Paths.get(System.getProperty("user.dir"), "agent-java", "ai", "app-templates");
        return base.toAbsolutePath().normalize().resolve(String.valueOf(templateId));
    }
}
