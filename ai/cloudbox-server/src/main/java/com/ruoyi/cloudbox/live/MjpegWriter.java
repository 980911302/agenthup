package com.ruoyi.cloudbox.live;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/**
 * 实时流的 MJPEG 分帧({@code multipart/x-mixed-replace}),{@code <img src>} 可直接播放。
 *
 * <p><b>每帧之后紧跟「下一段的分隔线 + 段头」</b>,而不是等下一帧来了再写:浏览器
 * (Chromium 的 MultipartImageResourceParser,WebKit 同理)读到<b>下一段的段头</b>才把当前这段
 * 交给解码器显示。按「分隔线 + 段头 + 图」的教科书顺序排,画面永远慢一帧;页面一静止,
 * 最后那一帧就一直出不来,直到保活补帧才露面。
 *
 * <p>所以段头里不带 Content-Length —— 写段头的时候下一帧还不存在。浏览器与常见 MJPEG
 * 客户端都靠分隔线切段,不依赖它。
 */
final class MjpegWriter
{
    static final String BOUNDARY = "cloudboxframe";

    static final String CONTENT_TYPE = "multipart/x-mixed-replace; boundary=" + BOUNDARY;

    private static final byte[] HEAD =
            ("--" + BOUNDARY + "\r\nContent-Type: image/jpeg\r\n\r\n").getBytes(StandardCharsets.US_ASCII);

    private static final byte[] NEXT =
            ("\r\n--" + BOUNDARY + "\r\nContent-Type: image/jpeg\r\n\r\n").getBytes(StandardCharsets.US_ASCII);

    private MjpegWriter()
    {
    }

    /** 流的开头:第一段的分隔线与段头。写完 flush,浏览器就开始等图 */
    static void writeHead(OutputStream out) throws IOException
    {
        out.write(HEAD);
    }

    /** 一帧:图本身 + 下一段的分隔线与段头(见类注释,这是这一帧能立刻显示的前提) */
    static void writeFrame(OutputStream out, byte[] jpeg) throws IOException
    {
        out.write(jpeg);
        out.write(NEXT);
    }
}
