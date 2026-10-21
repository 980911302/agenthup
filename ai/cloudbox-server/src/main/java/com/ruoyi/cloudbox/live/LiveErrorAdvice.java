package com.ruoyi.cloudbox.live;

import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import com.ruoyi.common.exception.ServiceException;

/**
 * {@code /live/*} 的错误出口:把 {@link ServiceException} 的中文原因原样交给面板。
 *
 * <p>没有它时 Spring 默认回 {@code {"error":"Internal Server Error"}},面板底栏只能显示这一句英文 ——
 * 「没有可后退的页面」「缺少坐标 x」这类本该给人看的原因全被吞掉。
 * 只管 {@link LiveViewController}:MCP 那条路的错误由 {@code McpCloudboxBootstrap} 映射成 isError。
 */
@RestControllerAdvice(assignableTypes = LiveViewController.class)
public class LiveErrorAdvice
{
    @ExceptionHandler(ServiceException.class)
    public ResponseEntity<Map<String, Object>> serviceError(ServiceException e)
    {
        String message = e.getMessage();
        return ResponseEntity.badRequest()
                .body(Map.of("error", message == null || message.isBlank() ? "操作未完成" : message));
    }
}
