package com.ruoyi.web.controller.ai;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import com.ruoyi.common.annotation.Log;
import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.core.page.TableDataInfo;
import com.ruoyi.common.enums.BusinessType;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.system.domain.AiAppTemplate;
import com.ruoyi.system.service.IAiAppTemplateService;

/**
 * 应用模版 管理端接口。
 *
 * <p>模版包上传走 multipart POST(PUT + multipart 在 Tomcat 上不会解析,编辑字段用独立 PUT);
 * 全部接口仅管理员权限点可见(菜单 SQL 只授 role 1)。
 *
 * @author ruoyi
 */
@RestController
@RequestMapping("/ai/app-template")
public class AiAppTemplateController extends BaseController
{
    @Autowired
    private IAiAppTemplateService aiAppTemplateService;

    /** 查询模版列表 */
    @PreAuthorize("@ss.hasPermi('ai:appTemplate:list')")
    @GetMapping("/list")
    public TableDataInfo list(AiAppTemplate query)
    {
        startPage();
        return getDataTable(aiAppTemplateService.selectAiAppTemplateList(query));
    }

    /** 模版详情 */
    @PreAuthorize("@ss.hasPermi('ai:appTemplate:query')")
    @GetMapping("/{templateId}")
    public AjaxResult getInfo(@PathVariable Long templateId)
    {
        AiAppTemplate template = aiAppTemplateService.selectAiAppTemplateById(templateId);
        if (template == null)
        {
            throw new ServiceException("模版不存在");
        }
        return success(template);
    }

    /**
     * 新建模版(multipart:file = zip 包,其余字段为可编辑项)。
     * 包内清单里的 code/version 由服务端解析,不取表单值。
     */
    @PreAuthorize("@ss.hasPermi('ai:appTemplate:add')")
    @Log(title = "应用模版", businessType = BusinessType.INSERT)
    @PostMapping
    public AjaxResult add(AiAppTemplate template, @RequestParam("file") MultipartFile file)
    {
        aiAppTemplateService.createAiAppTemplate(template, file, getUsername());
        return success();
    }

    /** 编辑可编辑字段(不改包;换包用下面的 package 接口) */
    @PreAuthorize("@ss.hasPermi('ai:appTemplate:edit')")
    @Log(title = "应用模版", businessType = BusinessType.UPDATE)
    @PutMapping
    public AjaxResult edit(AiAppTemplate template)
    {
        if (template.getTemplateId() == null)
        {
            throw new ServiceException("模版ID不能为空");
        }
        aiAppTemplateService.updateAiAppTemplate(template, getUsername());
        return success();
    }

    /** 替换模版包(重新上传 zip;包内编码必须与库内一致) */
    @PreAuthorize("@ss.hasPermi('ai:appTemplate:edit')")
    @Log(title = "应用模版", businessType = BusinessType.UPDATE)
    @PostMapping("/{templateId}/package")
    public AjaxResult replacePackage(@PathVariable Long templateId, @RequestParam("file") MultipartFile file)
    {
        aiAppTemplateService.replacePackage(templateId, file, getUsername());
        return success();
    }

    /** 启停(停用自动清默认) */
    @PreAuthorize("@ss.hasPermi('ai:appTemplate:edit')")
    @Log(title = "应用模版", businessType = BusinessType.UPDATE)
    @PutMapping("/{templateId}/status")
    public AjaxResult changeStatus(@PathVariable Long templateId, @RequestParam String status)
    {
        aiAppTemplateService.updateAiAppTemplateStatus(templateId, status, getUsername());
        return success();
    }

    /** 批量软删(磁盘包保留) */
    @PreAuthorize("@ss.hasPermi('ai:appTemplate:remove')")
    @Log(title = "应用模版", businessType = BusinessType.DELETE)
    @DeleteMapping("/{templateIds}")
    public AjaxResult remove(@PathVariable Long[] templateIds)
    {
        aiAppTemplateService.deleteAiAppTemplateByIds(templateIds);
        return success();
    }

    /** 下载模版包(受控,不走 /profile 静态路径) */
    @PreAuthorize("@ss.hasPermi('ai:appTemplate:query')")
    @GetMapping("/{templateId}/download")
    public void download(@PathVariable Long templateId, HttpServletResponse response)
    {
        AiAppTemplate template = aiAppTemplateService.selectAiAppTemplateById(templateId);
        if (template == null)
        {
            throw new ServiceException("模版不存在");
        }
        byte[] content = aiAppTemplateService.readPackage(templateId);
        String fileName = template.getTemplateCode() + "-" + template.getVersion() + ".zip";
        try
        {
            response.reset();
            response.setContentType("application/zip");
            response.setHeader("Content-Disposition",
                    "attachment; filename*=UTF-8''" + URLEncoder.encode(fileName, StandardCharsets.UTF_8));
            response.setContentLength(content.length);
            response.getOutputStream().write(content);
            response.getOutputStream().flush();
        }
        catch (IOException e)
        {
            throw new ServiceException("模版包下载失败: " + e.getMessage());
        }
    }
}
