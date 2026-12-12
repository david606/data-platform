package com.mtx.dataplatform.dataservice.publication;

import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionDeadline;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionService;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.Objects;
import java.util.function.Function;

/**
 * 把查询执行入口的 Deadline 应用到一次 Publication HTTP 调用。
 *
 * <p>有 Deadline 时，在创建请求前重新读取剩余纳秒。剩余为零则抛出执行超时，不进入传输层。
 * 剩余为正时，把 {@code Duration.ofNanos(remaining)} 原样交给传输层，不换算成固定超时，
 * 也不从零重新启动完整预算。无 Deadline 的读取解析 API 继续使用构造时的 RestClient。</p>
 *
 * <p>只有传输层抛出的、原因链中包含 {@link HttpTimeoutException}
 * （含 {@code HttpConnectTimeoutException}）的访问失败，才归类为执行超时。
 * 连接拒绝、DNS 失败和其他 I/O 错误保持 {@link ResourceAccessException}。
 * HTTP 状态错误由调用方处理，不会进入这里。测试注入的 RestClient 不经过这条归类，
 * 以免改变 MockRestServiceServer 现有的异常语义。</p>
 */
final class DeadlineBoundPublicationCaller {

    private final String baseUrl;
    private final RestClient plainClient;
    private final PublicationHttpTransport transport;

    private DeadlineBoundPublicationCaller(
            String baseUrl,
            RestClient plainClient,
            PublicationHttpTransport transport
    ) {
        this.baseUrl = baseUrl;
        this.plainClient = Objects.requireNonNull(plainClient, "plainClient");
        this.transport = transport;
    }

    /** 生产路径：无预算调用复用普通 RestClient，有预算调用走 JDK 超时传输。 */
    static DeadlineBoundPublicationCaller forBaseUrl(String baseUrl, PublicationHttpTransport transport) {
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalArgumentException("baseUrl must not be blank");
        }
        Objects.requireNonNull(transport, "transport");
        return new DeadlineBoundPublicationCaller(
                baseUrl, RestClient.builder().baseUrl(baseUrl).build(), transport);
    }

    /**
     * 测试路径：保持调用方已经绑定的 RestClient 及其请求工厂。
     * 仍会在有 Deadline 且预算耗尽时拒绝发起请求。
     */
    static DeadlineBoundPublicationCaller forInjectedClient(RestClient restClient) {
        Objects.requireNonNull(restClient, "restClient");
        return new DeadlineBoundPublicationCaller(null, restClient, null);
    }

    <T> T invoke(QueryExecutionDeadline deadline, Function<RestClient, T> request) {
        if (deadline == null) {
            return request.apply(plainClient);
        }
        long remainingNanos = deadline.remainingNanos();
        if (remainingNanos <= 0L) {
            throw new QueryExecutionService.QueryExecutionTimeoutException();
        }
        if (transport == null) {
            return request.apply(plainClient);
        }
        try {
            return transport.execute(baseUrl, Duration.ofNanos(remainingNanos), request);
        } catch (ResourceAccessException exception) {
            throw mapBudgetHttpTimeout(exception);
        }
    }

    private static RuntimeException mapBudgetHttpTimeout(ResourceAccessException exception) {
        Throwable current = exception;
        while (current != null) {
            if (current instanceof HttpTimeoutException) {
                return new QueryExecutionService.QueryExecutionTimeoutException(exception);
            }
            Throwable next = current.getCause();
            if (next == current) {
                break;
            }
            current = next;
        }
        return exception;
    }
}
