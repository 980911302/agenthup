package com.ruoyi.web.controller.ai.dto;

/**
 * 应用发布请求。
 *
 * <p>只收「域名前缀」(如 {@code my-notes}),完整域名由平台拼固定后缀;也接受整段
 * {@code https://my-notes.zhanglinlin.top/}(协议/路径/后缀会被规范化剥掉)。
 * 域名规则与保留字见 docs/应用模块.md §「发布」。
 *
 * @author ruoyi
 */
public class AppPublishRequest
{
    /** 域名前缀;为空时报「请填写域名前缀」 */
    private String domain;

    public String getDomain()
    {
        return domain;
    }

    public void setDomain(String domain)
    {
        this.domain = domain;
    }
}
