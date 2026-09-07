package com.agenthub.protocol.artifact;

import java.util.Map;

/** UI 产物的跨端兼容范围；存储、合并、节流策略不属于协议 SDK。 */
public record UiArtifactSpec(String name, int schemaVersion, int minSchemaVersion)
{
    private static final Map<String, UiArtifactSpec> SPECS = Map.of(
            UiArtifactNames.KB_REFERENCES,
            new UiArtifactSpec(UiArtifactNames.KB_REFERENCES,
                    UiArtifactNames.KB_REFERENCES_VERSION,
                    UiArtifactNames.KB_REFERENCES_MIN_VERSION),
            UiArtifactNames.RUN_TOKEN_USAGE,
            new UiArtifactSpec(UiArtifactNames.RUN_TOKEN_USAGE,
                    UiArtifactNames.RUN_TOKEN_USAGE_VERSION, 1),
            UiArtifactNames.WORKSPACE_CHANGES,
            new UiArtifactSpec(UiArtifactNames.WORKSPACE_CHANGES,
                    UiArtifactNames.WORKSPACE_CHANGES_VERSION, 1));

    public UiArtifactSpec
    {
        if (name == null || name.isBlank() || minSchemaVersion < 1
                || schemaVersion < minSchemaVersion)
        {
            throw new IllegalArgumentException("UI 产物规格非法");
        }
    }

    public static UiArtifactSpec find(String name)
    {
        return name == null ? null : SPECS.get(name);
    }

    public boolean supports(int version)
    {
        return version >= minSchemaVersion && version <= schemaVersion;
    }
}
