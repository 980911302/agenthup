package com.ruoyi.system.ai.app;

import java.util.Locale;
import java.util.regex.Pattern;

import com.ruoyi.common.exception.ServiceException;

/**
 * 发布域名规则:把用户/模型给的「域名前缀」规范化成可用的子域名。
 *
 * <p>为什么单独抽出来:校验结论要同时出现在三处 —— REST 接口的报错、模型工具
 * ({@code appPublish})的返回值、前端表单的提示。三处口径必须一致,否则
 * 「界面说可以、接口说不行」这类扯皮最难查。
 *
 * <p>规则(见 docs/应用模块.md §「发布」):
 * <ul>
 *   <li>只允许小写字母/数字/连字符:中文、下划线、空格、大写一律拒绝(域名不能用中文,
 *       这是模型最常犯的错,报错必须点明);</li>
 *   <li>长度 {min}~{max};不能以连字符开头或结尾;</li>
 *   <li>保留前缀(www/admin/oauth2/...)不允许占用;</li>
 *   <li>宽容输入:可整段粘贴 {@code https://demo.zhanglinlin.top/}(协议、路径、后缀自动去掉);
 *       后缀不是本平台后缀时明确报错,而不是悄悄改成一个别的域名。</li>
 * </ul>
 *
 * @author ruoyi
 */
public final class AppPublishDomains
{
    /** 合法字符:小写字母、数字、连字符 */
    private static final Pattern VALID = Pattern.compile("^[a-z0-9]([a-z0-9-]*[a-z0-9])?$");

    /** 是否含非 ASCII(中文/全角等);用于给出「不能用中文」的定向提示 */
    private static final Pattern NON_ASCII = Pattern.compile("[^\\x00-\\x7F]");

    private AppPublishDomains()
    {
    }

    /**
     * 规范化 + 校验域名前缀。
     *
     * @param raw   用户填写的原文(前缀或完整域名都接受)
     * @param props 发布配置(后缀、长度、保留字)
     * @return 规范化后的前缀(小写)
     */
    public static String normalize(String raw, AiAppPublishProperties props)
    {
        String suffix = props == null || props.getDomainSuffix() == null
                ? "" : props.getDomainSuffix().trim().toLowerCase(Locale.ROOT);
        String value = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        if (value.isEmpty())
        {
            throw new ServiceException("请填写域名前缀(例如 my-notes)");
        }

        // 宽容一点:整段 URL / 带路径 / 带通配符的输入都剥掉,只留前缀
        int scheme = value.indexOf("://");
        if (scheme >= 0)
        {
            value = value.substring(scheme + 3);
        }
        int slash = value.indexOf('/');
        if (slash >= 0)
        {
            value = value.substring(0, slash);
        }
        int colon = value.indexOf(':');
        if (colon >= 0)
        {
            value = value.substring(0, colon);
        }
        value = value.replace("*.", "").replaceAll("^\\.+|\\.+$", "").trim();

        if (!suffix.isEmpty() && value.endsWith("." + suffix))
        {
            value = value.substring(0, value.length() - suffix.length() - 1);
        }
        else if (!suffix.isEmpty() && value.equals(suffix))
        {
            throw new ServiceException("不能占用根域名 " + suffix + ",请换一个前缀");
        }
        else if (value.contains("."))
        {
            // 带点但后缀对不上:明确拒绝,不要"猜"用户的意图
            throw new ServiceException("只支持 " + suffix + " 下的子域名,例如 my-notes." + suffix);
        }

        if (NON_ASCII.matcher(value).find())
        {
            throw new ServiceException("域名前缀只能用英文小写字母、数字和连字符(不能用中文),例如 my-notes");
        }
        int min = props == null ? 3 : Math.max(1, props.getMinSubdomainLength());
        int max = props == null ? 40 : Math.max(min, props.getMaxSubdomainLength());
        if (value.length() < min || value.length() > max)
        {
            throw new ServiceException("域名前缀长度需在 " + min + "~" + max + " 个字符之间");
        }
        if (value.startsWith("-") || value.endsWith("-"))
        {
            throw new ServiceException("域名前缀不能以连字符开头或结尾");
        }
        if (!VALID.matcher(value).matches())
        {
            throw new ServiceException("域名前缀只能用小写字母、数字和连字符(不能有下划线或空格),例如 my-notes");
        }
        String candidate = value;
        if (props != null && props.getReservedSubdomains() != null
                && props.getReservedSubdomains().stream().anyMatch(r -> r != null && r.equalsIgnoreCase(candidate)))
        {
            throw new ServiceException(value + " 是保留域名,换一个前缀吧");
        }
        return value;
    }

    /** 拼完整域名 */
    public static String fullDomain(String subdomain, AiAppPublishProperties props)
    {
        return subdomain + "." + props.getDomainSuffix();
    }

    /** 对外访问地址(带协议与结尾斜杠) */
    public static String entryUrl(String subdomain, AiAppPublishProperties props)
    {
        String scheme = props.getPublicScheme() == null || props.getPublicScheme().isBlank()
                ? "https" : props.getPublicScheme().trim();
        return scheme + "://" + fullDomain(subdomain, props) + "/";
    }
}
