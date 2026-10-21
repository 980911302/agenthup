package com.ruoyi.cloudbox.live;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import com.ruoyi.common.exception.ServiceException;

/** 面板底栏要显示的是中文原因,不是 "Internal Server Error" */
class LiveErrorAdviceTest
{
    @Test
    void serviceExceptionReachesPanelAsReadableReason()
    {
        ResponseEntity<Map<String, Object>> response =
                new LiveErrorAdvice().serviceError(new ServiceException("没有可后退的页面"));

        assertEquals(400, response.getStatusCode().value());
        assertEquals("没有可后退的页面", response.getBody().get("error"));
    }
}
