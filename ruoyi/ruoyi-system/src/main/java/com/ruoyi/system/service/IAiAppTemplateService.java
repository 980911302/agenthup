package com.ruoyi.system.service;

import java.util.List;
import org.springframework.web.multipart.MultipartFile;
import com.ruoyi.system.domain.AiAppTemplate;

/**
 * 应用模版 服务层
 *
 * @author ruoyi
 */
public interface IAiAppTemplateService
{
    /** 列表查询(名称/编码模糊、状态精确;默认优先) */
    List<AiAppTemplate> selectAiAppTemplateList(AiAppTemplate query);

    /** 按 ID 查(未删) */
    AiAppTemplate selectAiAppTemplateById(Long templateId);

    /** 默认模版(未删、启用、is_default=1;无则返回 null)。应用创建流程用它初始化脚手架。 */
    AiAppTemplate selectDefaultTemplate();

    /**
     * 新建模版:解析并校验 zip 包,落库元数据 + 包写磁盘。
     * 编码来自包内清单且全局唯一(软删命中则复活旧行)。
     */
    void createAiAppTemplate(AiAppTemplate template, MultipartFile file, String createBy);

    /** 编辑可编辑字段(名称/描述/排序/状态/默认/备注);不改包。 */
    void updateAiAppTemplate(AiAppTemplate template, String updateBy);

    /**
     * 替换模版包(编辑时重新上传 zip):重新解析校验,包内编码必须与库内一致。
     * 停用/默认标记不受影响。
     */
    void replacePackage(Long templateId, MultipartFile file, String updateBy);

    /** 启停;停用会自动清掉默认标记。 */
    void updateAiAppTemplateStatus(Long templateId, String status, String updateBy);

    /** 批量软删;磁盘包保留(供已用该模版的应用追查)。 */
    void deleteAiAppTemplateByIds(Long[] templateIds);

    /** 读取模版包字节(供下载;包是原样上传的 zip)。 */
    byte[] readPackage(Long templateId);
}
