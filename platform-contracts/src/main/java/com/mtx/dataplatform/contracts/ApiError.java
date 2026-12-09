package com.mtx.dataplatform.contracts;

/**
 * <pre>
 * 平台 API 错误响应契约
 * 用途：在不同服务之间传递与具体 Web 框架无关的错误码、说明和关联 ID。
 * 1. code 用于程序化识别错误类别，message 用于辅助定位。
 * 2. correlationId 用于串联同一次请求的跨服务日志。
 * </pre>
 */
public record ApiError(String code, String message, String correlationId) {
}
