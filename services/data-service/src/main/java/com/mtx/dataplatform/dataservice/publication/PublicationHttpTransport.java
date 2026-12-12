package com.mtx.dataplatform.dataservice.publication;

import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.function.Function;

/**
 * 单次 Publication HTTP 调用的传输端口。
 *
 * <p>生产实现必须把 {@code remaining} 原样用作该次请求的连接超时和读取超时。
 * 测试实现可以只记录这个时长并复用已绑定 MockRestServiceServer 的 RestClient，
 * 避免为了观察预算而替换测试请求工厂。</p>
 */
interface PublicationHttpTransport {

    /**
     * 使用调用方刚计算的剩余预算执行一次 HTTP 请求。
     * {@code remaining} 必须为正，且对应该次请求开始前的剩余预算，不能是固定超时或重新起算的完整预算。
     */
    <T> T execute(String baseUrl, Duration remaining, Function<RestClient, T> request);
}
