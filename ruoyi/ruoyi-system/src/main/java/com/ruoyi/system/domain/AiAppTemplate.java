package com.ruoyi.system.domain;

import jakarta.validation.constraints.Size;
import org.apache.commons.lang3.builder.ToStringBuilder;
import org.apache.commons.lang3.builder.ToStringStyle;
import com.ruoyi.common.core.domain.BaseEntity;

/**
 * 应用模版表 ai_app_template
 *
 * <p>模版 = 生成应用的脚手架包(zip),不绑定智能体。包体落磁盘
 * {@code {ruoyi.ai.app.template-root}/{templateId}/package.zip},本对象只承载元数据;
 * 包规范与校验规则见 {@code com.ruoyi.system.ai.app.AiAppTemplatePackage} 与 docs/应用模版管理.md。
 *
 * <p><b>templateCode / version / fileName / fileMd5 / fileSize / manifest 是服务端从包内解析出来的,
 * 不接受客户端传值</b>;客户端只能编辑 templateName / description / sort / status / isDefault / remark。
 *
 * @author ruoyi
 */
public class AiAppTemplate extends BaseEntity
{
    private static final long serialVersionUID = 1L;

    /** 模版ID */
    private Long templateId;

    /** 模版编码(来自包内清单,创建后不可变,全局唯一) */
    private String templateCode;

    /** 模版名称(默认取清单,可改) */
    private String templateName;

    /** 模版描述 */
    private String description;

    /** 版本(来自包内清单) */
    private String version;

    /** 包原始文件名 */
    private String fileName;

    /** 包 MD5 */
    private String fileMd5;

    /** 包字节数 */
    private Long fileSize;

    /** 规范化后的清单 JSON */
    private String manifest;

    /** 是否默认模版(0否 1是,全表至多一个) */
    private String isDefault;

    /** 显示顺序 */
    private Integer sort;

    /** 状态(0正常 1停用) */
    private String status;

    /** 删除标志(0存在 2删除) */
    private String delFlag;

    public Long getTemplateId()
    {
        return templateId;
    }

    public void setTemplateId(Long templateId)
    {
        this.templateId = templateId;
    }

    public String getTemplateCode()
    {
        return templateCode;
    }

    public void setTemplateCode(String templateCode)
    {
        this.templateCode = templateCode;
    }

    @Size(min = 0, max = 100, message = "模版名称不能超过100个字符")
    public String getTemplateName()
    {
        return templateName;
    }

    public void setTemplateName(String templateName)
    {
        this.templateName = templateName;
    }

    @Size(min = 0, max = 500, message = "模版描述不能超过500个字符")
    public String getDescription()
    {
        return description;
    }

    public void setDescription(String description)
    {
        this.description = description;
    }

    public String getVersion()
    {
        return version;
    }

    public void setVersion(String version)
    {
        this.version = version;
    }

    public String getFileName()
    {
        return fileName;
    }

    public void setFileName(String fileName)
    {
        this.fileName = fileName;
    }

    public String getFileMd5()
    {
        return fileMd5;
    }

    public void setFileMd5(String fileMd5)
    {
        this.fileMd5 = fileMd5;
    }

    public Long getFileSize()
    {
        return fileSize;
    }

    public void setFileSize(Long fileSize)
    {
        this.fileSize = fileSize;
    }

    public String getManifest()
    {
        return manifest;
    }

    public void setManifest(String manifest)
    {
        this.manifest = manifest;
    }

    public String getIsDefault()
    {
        return isDefault;
    }

    public void setIsDefault(String isDefault)
    {
        this.isDefault = isDefault;
    }

    public Integer getSort()
    {
        return sort;
    }

    public void setSort(Integer sort)
    {
        this.sort = sort;
    }

    public String getStatus()
    {
        return status;
    }

    public void setStatus(String status)
    {
        this.status = status;
    }

    public String getDelFlag()
    {
        return delFlag;
    }

    public void setDelFlag(String delFlag)
    {
        this.delFlag = delFlag;
    }

    @Override
    public String toString()
    {
        return new ToStringBuilder(this, ToStringStyle.MULTI_LINE_STYLE)
            .append("templateId", getTemplateId())
            .append("templateCode", getTemplateCode())
            .append("templateName", getTemplateName())
            .append("description", getDescription())
            .append("version", getVersion())
            .append("fileName", getFileName())
            .append("fileMd5", getFileMd5())
            .append("fileSize", getFileSize())
            .append("isDefault", getIsDefault())
            .append("sort", getSort())
            .append("status", getStatus())
            .append("createBy", getCreateBy())
            .append("createTime", getCreateTime())
            .append("updateBy", getUpdateBy())
            .append("updateTime", getUpdateTime())
            .append("remark", getRemark())
            .toString();
    }
}
