package com.agenthub.protocol.chat;

/** 创建运行时提交的附件元数据；文件内容不进入协议消息。 */
public record AttachmentInput(String name, String path, String mime, Long size)
{
    public AttachmentInput
    {
        if (name == null || name.isBlank() || path == null || path.isBlank())
        {
            throw new IllegalArgumentException("附件 name/path 不能为空");
        }
        if (size != null && size < 0)
        {
            throw new IllegalArgumentException("附件 size 不能为负数");
        }
    }
}
