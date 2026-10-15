package com.ruoyi.system.ai.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import com.ruoyi.system.ai.appdata.AppDataProperties;

/**
 * 配置前缀隔离:{@code ruoyi.ai.app} 与 {@code ruoyi.ai.app-data} 是两个独立命名空间,
 * 不能让「应用模版」的绑定吃掉数据层配置(反之亦然)——这是两个 Properties 类能共存的前提。
 */
class AiAppPropertiesBindingTest
{
    private static Binder binderOf(Map<String, String> properties)
    {
        return new Binder(new MapConfigurationPropertySource(properties));
    }

    @Test
    void templateRootBindsAndAppDataStaysIndependent()
    {
        Binder binder = binderOf(Map.of(
                "ruoyi.ai.app.template-root", "/data/templates",
                "ruoyi.ai.app-data.enabled", "true",
                "ruoyi.ai.app-data.token-ttl-seconds", "7200"));

        AiAppProperties app = binder.bind("ruoyi.ai.app", AiAppProperties.class).get();
        assertEquals("/data/templates", app.getTemplateRoot());

        AppDataProperties appData = binder.bind("ruoyi.ai.app-data", AppDataProperties.class).get();
        assertTrue(appData.isEnabled());
        assertEquals(7200L, appData.getTokenTtlSeconds());
    }

    @Test
    void appDataOnlyPropertiesDoNotLeakIntoAppProperties()
    {
        Binder binder = binderOf(Map.of("ruoyi.ai.app-data.enabled", "true"));
        // app 命名空间下没有任何属性:绑定结果应为默认值,而不是被 app-data 的内容污染
        AiAppProperties app = binder.bind("ruoyi.ai.app", AiAppProperties.class).orElse(new AiAppProperties());
        assertEquals("", app.getTemplateRoot());
    }
}
