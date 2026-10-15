package com.ruoyi.system.mapper;

import java.util.List;
import com.ruoyi.system.domain.AiAppTemplate;

/**
 * 应用模版 数据层
 *
 * @author ruoyi
 */
public interface AiAppTemplateMapper
{
    /** 按 ID 查未删模版 */
    AiAppTemplate selectAiAppTemplateById(Long templateId);

    /** 按编码查(含软删,用于软删后同码复活的判定) */
    AiAppTemplate selectAiAppTemplateByCodeIncludeDeleted(String templateCode);

    /** 列表查询(名称/编码模糊、状态精确;默认优先、sort 升序) */
    List<AiAppTemplate> selectAiAppTemplateList(AiAppTemplate query);

    /** 默认模版(未删、启用、is_default=1;至多一个,无则返回 null) */
    AiAppTemplate selectDefault();

    /** 新增(useGeneratedKeys 回填 templateId) */
    int insertAiAppTemplate(AiAppTemplate template);

    /** 复活软删行并覆盖为本次上传的包与本组可编辑字段 */
    int reactivateAiAppTemplate(AiAppTemplate template);

    /** 动态更新(仅更新非空字段) */
    int updateAiAppTemplate(AiAppTemplate template);

    /** 清掉除指定模版外的默认标记(单默认约束) */
    int clearDefaultExcept(Long templateId);

    /** 批量软删(磁盘包保留,供已用该模版的应用追查) */
    int deleteAiAppTemplateByIds(Long[] templateIds);
}
