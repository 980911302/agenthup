package com.ruoyi.cloudbox.live;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * MJPEG 分帧的字节契约。面板的解析器与浏览器的 {@code <img>} 都按这个切段,
 * 任何一处写歪,表现都是「流连着,画面就是不动」。
 */
class MjpegWriterTest
{
    private static final byte[] A = { (byte) 0xFF, (byte) 0xD8, 1, 2, 3, (byte) 0xFF, (byte) 0xD9 };
    private static final byte[] B = { (byte) 0xFF, (byte) 0xD8, 4, 5, (byte) 0xFF, (byte) 0xD9 };

    @Test
    void contentTypeDeclaresTheBoundary()
    {
        assertEquals("multipart/x-mixed-replace; boundary=cloudboxframe", MjpegWriter.CONTENT_TYPE);
    }

    @Test
    void everyFrameIsFollowedByTheNextPartsHeaders() throws Exception
    {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        MjpegWriter.writeHead(out);
        MjpegWriter.writeFrame(out, A);

        String text = new String(out.toByteArray(), StandardCharsets.ISO_8859_1);
        // 浏览器要读到下一段的段头(到空行为止)才显示当前这帧:帧后面必须紧跟完整的段头
        assertTrue(text.startsWith("--cloudboxframe\r\nContent-Type: image/jpeg\r\n\r\n"), text);
        assertTrue(text.endsWith("\r\n--cloudboxframe\r\nContent-Type: image/jpeg\r\n\r\n"),
                "最后一帧之后要立刻跟上下一段的段头,否则页面静止时它永远显示不出来");
    }

    @Test
    void framesCanBeRecoveredByBoundarySplitting() throws Exception
    {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        MjpegWriter.writeHead(out);
        MjpegWriter.writeFrame(out, A);
        MjpegWriter.writeFrame(out, B);

        List<byte[]> bodies = split(out.toByteArray());
        assertEquals(2, bodies.size());
        assertArrayEquals(A, bodies.get(0));
        assertArrayEquals(B, bodies.get(1));
    }

    /** 与面板解析器同样的切法:按分隔线切段,段头与正文以空行分开,正文去掉分隔线前的 CRLF */
    private static List<byte[]> split(byte[] stream)
    {
        String text = new String(stream, StandardCharsets.ISO_8859_1);
        List<byte[]> bodies = new ArrayList<>();
        String[] parts = text.split("--cloudboxframe", -1);
        // parts[0] 为空(流以分隔线开头),最后一段只有段头、正文还没来
        for (int i = 1; i < parts.length - 1; i++)
        {
            String part = parts[i];
            int bodyStart = part.indexOf("\r\n\r\n") + 4;
            String body = part.substring(bodyStart, part.length() - 2);
            bodies.add(Arrays.copyOf(body.getBytes(StandardCharsets.ISO_8859_1), body.length()));
        }
        return bodies;
    }
}
