package com.ruoyi.system.mapper;

import java.util.List;

import org.apache.ibatis.annotations.Param;

import com.ruoyi.system.domain.AiAppPublish;

/**
 * 应用发布 数据层
 *
 * @author ruoyi
 */
public interface AiAppPublishMapper
{
    /** 按应用查发布记录(一个应用至多一条) */
    AiAppPublish selectByAppId(Long appId);

    /** 按完整域名查发布记录 —— 公网静态服务按 Host 反查应用就靠它 */
    AiAppPublish selectByDomain(String domain);

    /** 某用户已发布的全部记录(列表页回填发布状态用) */
    List<AiAppPublish> selectByOwner(Long ownerUserId);

    /** 某用户已发布条数(配额校验) */
    int countByOwner(Long ownerUserId);

    /** 新增(useGeneratedKeys 回填 publishId) */
    int insertAiAppPublish(AiAppPublish publish);

    /** 按应用更新发布记录(重新发布/换域名/回写校验结论) */
    int updateByAppId(AiAppPublish publish);

    /**
     * 按应用物理删除发布记录。
     *
     * <p>刻意不是软删:{@code uk_ai_app_publish_domain} 是唯一键,软删的行会继续占住域名,
     * 让「撤销发布后把域名让给别的应用」永远失败。
     */
    int deleteByAppId(@Param("appId") Long appId);
}
