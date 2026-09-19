package com.agenthub.protocol.event;

import com.fasterxml.jackson.annotation.JsonInclude;

/** 失败、取消和中断事件共用的终态载荷。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record RunTerminalData(String status, String code, String message) { }
