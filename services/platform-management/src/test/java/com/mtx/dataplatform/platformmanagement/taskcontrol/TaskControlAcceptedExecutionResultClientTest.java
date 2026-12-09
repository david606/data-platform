package com.mtx.dataplatform.platformmanagement.taskcontrol;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withResourceNotFound;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.http.HttpMethod.GET;

/**
 * <pre>
 * Task Control Accepted Result 客户端测试
 * 用途：验证 Publication Control 对 Task Control 查询结果的身份核验和失败关闭行为。
 * 1. 仅 404 转换为空结果；5xx 等基础设施错误向上抛出。
 * 2. 响应身份与请求不一致时拒绝使用该凭证。
 * </pre>
 */
class TaskControlAcceptedExecutionResultClientTest {

    private static final String BASE_URL = "http://task-control.test:8087";
    private static final String TASK_ID = "task-1";
    private static final String ATTEMPT_ID = "attempt-1";
    private static final String EVENT_ID = "event-1";

    private MockRestServiceServer server;
    private TaskControlAcceptedExecutionResultClient client;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        client = new TaskControlAcceptedExecutionResultClient(builder.baseUrl(BASE_URL).build());
    }

    /**
     * <pre>
     * 成功读取完整 Accepted Result
* 用途：说明该测试场景的验证目标和边界。
     * 1. 请求携带完整执行身份。
     * 2. 响应保留 SUCCEEDED、Manifest 引用、摘要和接受时间。
     * </pre>
     */
    @Test
    void shouldReturnAcceptedResultForExactExecutionIdentity() {
        server.expect(requestTo(BASE_URL + "/internal/tasks/task-1/attempts/attempt-1/accepted-result"
                        + "?fencingToken=1&eventId=event-1"))
                .andExpect(method(GET))
                .andRespond(withSuccess("""
                        {
                          "taskId":"task-1",
                          "attemptId":"attempt-1",
                          "fencingToken":1,
                          "eventId":"event-1",
                          "outcome":"SUCCEEDED",
                          "outputManifestRef":"manifest://test/output",
                          "resultDigest":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                          "failureCategory":null,
                          "safeErrorCode":null,
                          "acceptedAt":"2026-12-09T09:03:17.634953"
                        }
                        """, MediaType.APPLICATION_JSON));

        var result = client.findAccepted(TASK_ID, ATTEMPT_ID, 1, EVENT_ID);

        assertThat(result).isPresent();
        assertThat(result.orElseThrow().outcome()).isEqualTo("SUCCEEDED");
        assertThat(result.orElseThrow().outputManifestRef()).isEqualTo("manifest://test/output");
        server.verify();
    }

    /**
     * <pre>
     * 404 按未确认凭证处理
* 用途：说明该测试场景的验证目标和边界。
     * 1. 只将 Task Control 明确返回的 404 转换为空结果。
     * </pre>
     */
    @Test
    void shouldReturnEmptyWhenAcceptedResultDoesNotExist() {
        server.expect(requestTo(BASE_URL + "/internal/tasks/task-1/attempts/attempt-1/accepted-result"
                        + "?fencingToken=1&eventId=event-1"))
                .andRespond(withResourceNotFound());

        assertThat(client.findAccepted(TASK_ID, ATTEMPT_ID, 1, EVENT_ID)).isEmpty();
        server.verify();
    }

    /**
     * <pre>
     * 远端服务故障不能降级为凭证不存在
* 用途：说明该测试场景的验证目标和边界。
     * 1. 5xx 必须向调用方传播，避免服务故障时误判为普通未找到。
     * </pre>
     */
    @Test
    void shouldPropagateTaskControlServerFailure() {
        server.expect(requestTo(BASE_URL + "/internal/tasks/task-1/attempts/attempt-1/accepted-result"
                        + "?fencingToken=1&eventId=event-1"))
                .andRespond(withServerError());

        assertThatThrownBy(() -> client.findAccepted(TASK_ID, ATTEMPT_ID, 1, EVENT_ID))
                .isInstanceOf(RuntimeException.class);
        server.verify();
    }

    /**
     * <pre>
     * 拒绝身份不匹配的响应
* 用途：说明该测试场景的验证目标和边界。
     * 1. 即使远端返回 200，也必须核对响应中的四项执行身份。
     * </pre>
     */
    @Test
    void shouldRejectResponseWithDifferentEventId() {
        server.expect(requestTo(BASE_URL + "/internal/tasks/task-1/attempts/attempt-1/accepted-result"
                        + "?fencingToken=1&eventId=event-1"))
                .andRespond(withSuccess("""
                        {
                          "taskId":"task-1",
                          "attemptId":"attempt-1",
                          "fencingToken":1,
                          "eventId":"another-event",
                          "outcome":"SUCCEEDED",
                          "outputManifestRef":"manifest://test/output",
                          "resultDigest":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                          "failureCategory":null,
                          "safeErrorCode":null,
                          "acceptedAt":"2026-12-09T09:03:17.634953"
                        }
                        """, MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> client.findAccepted(TASK_ID, ATTEMPT_ID, 1, EVENT_ID))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("identity");
        server.verify();
    }
}
