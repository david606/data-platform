package com.mtx.dataplatform.workerruntime.execution;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * <pre>
 * Worker Runtime 执行结果异常映射
 * 用途：将执行结果请求中的业务冲突和参数错误转换为稳定 HTTP Problem Detail。
 * 1. 重复身份但内容不同映射为 409 Conflict。
 * 2. 请求字段或格式不合法映射为 400 Bad Request。
 * 3. 不在此处吞掉基础设施异常，避免将服务故障伪装成客户端输入错误。
 * </pre>
 */
@RestControllerAdvice
public class ExecutionResultExceptionHandler {

    /**
     * <pre>
     * 处理执行结果身份冲突
     * 用途：将相同执行身份对应不同结果内容的冲突转换为 HTTP 409，提示调用方不得覆盖既有事实。
     * </pre>
     */
    @ExceptionHandler(ExecutionResultService.ExecutionConflictException.class)
    ProblemDetail conflict(RuntimeException exception) {
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, exception.getMessage());
        detail.setTitle("Execution result conflict");
        return detail;
    }

    /**
     * <pre>
     * 处理执行结果请求参数错误
     * 用途：将字段缺失或格式不合法映射为 HTTP 400。
     * </pre>
     */
    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail badRequest(IllegalArgumentException exception) {
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, exception.getMessage());
        detail.setTitle("Invalid execution result");
        return detail;
    }
}
