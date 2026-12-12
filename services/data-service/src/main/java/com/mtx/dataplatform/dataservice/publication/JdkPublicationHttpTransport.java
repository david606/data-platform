package com.mtx.dataplatform.dataservice.publication;

import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Objects;
import java.util.function.Function;

/**
 * 用 JDK HttpClient 和 Spring Framework 7.0.1 的 JdkClientHttpRequestFactory 执行 Publication HTTP。
 *
 * <p>已核对当前依赖中的工厂 API：{@code JdkClientHttpRequestFactory} 只提供
 * {@code setReadTimeout}，没有连接超时设置。连接超时使用
 * {@code HttpClient.Builder.connectTimeout}，并且只能在构建客户端时指定。
 * 因此每次请求都按当时的剩余预算新建 HttpClient 和请求工厂，不复用上一次的超时，
 * 也不把剩余时间向上取整。</p>
 *
 * <p>本类不再包一层 Future、定时器或线程中断。Spring 7.0.1 的读取超时在工厂内部结束等待；
 * 请求返回后关闭本次客户端，只释放为该次剩余预算创建的选择器线程。
 * 这两件事都不能作为底层 HTTP 请求已被取消的证据。</p>
 */
final class JdkPublicationHttpTransport implements PublicationHttpTransport {

    @Override
    public <T> T execute(String baseUrl, Duration remaining, Function<RestClient, T> request) {
        try (ConfiguredDeadlineRequest configured = open(remaining)) {
            return request.apply(configured.restClient(baseUrl));
        }
    }

    /**
     * 按给定剩余预算创建一次请求所需的客户端和读取超时。
     * 调用方必须保证 {@code remaining} 是该次请求开始前的正剩余预算。
     */
    ConfiguredDeadlineRequest open(Duration remaining) {
        Objects.requireNonNull(remaining, "remaining");
        if (remaining.isZero() || remaining.isNegative()) {
            throw new IllegalArgumentException("remaining budget must be positive");
        }
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(remaining)
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(remaining);
        return new ConfiguredDeadlineRequest(httpClient, requestFactory);
    }

    /**
     * 一次按剩余预算配置好的 JDK 请求。
     * 关闭时只结束本次 HttpClient，不宣称对应的 HTTP 交换已经取消。
     */
    static final class ConfiguredDeadlineRequest implements AutoCloseable {

        private final HttpClient httpClient;
        private final JdkClientHttpRequestFactory requestFactory;

        private ConfiguredDeadlineRequest(HttpClient httpClient, JdkClientHttpRequestFactory requestFactory) {
            this.httpClient = httpClient;
            this.requestFactory = requestFactory;
        }

        HttpClient httpClient() {
            return httpClient;
        }

        JdkClientHttpRequestFactory requestFactory() {
            return requestFactory;
        }

        RestClient restClient(String baseUrl) {
            return RestClient.builder()
                    .baseUrl(baseUrl)
                    .requestFactory(requestFactory)
                    .build();
        }

        @Override
        public void close() {
            release(httpClient);
        }
    }

    /**
     * 发起非阻塞客户端关闭，避免请求线程在 Deadline 已耗尽后继续等待资源清理。
     * shutdownNow 只是 JDK 提供的尽力终止请求，不保证远端操作已经停止或资源已完成回收。
     */
    static void release(HttpClient httpClient) {
        httpClient.shutdown();
        if (!httpClient.isTerminated()) {
            httpClient.shutdownNow();
        }
    }
    }
}
