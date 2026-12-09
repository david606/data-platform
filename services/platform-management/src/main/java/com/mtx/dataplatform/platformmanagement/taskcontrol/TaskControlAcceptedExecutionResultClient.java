package com.mtx.dataplatform.platformmanagement.taskcontrol;

import com.mtx.dataplatform.contracts.AcceptedExecutionResult;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import java.util.Optional;

/**
 * <pre>
 * Task Control 已接受执行结果客户端
 * 用途：通过 Task Control 内部只读接口核验指定执行身份是否已被正式接受。
 * 1. 查询必须同时携带 Task、Attempt、Fencing Token 和 Event ID。
 * 2. 404 表示该身份尚无可确认的 Accepted Result，返回空值；其他 HTTP/网络错误向上抛出，调用方必须失败关闭。
 * 3. 对响应身份再次进行本地核对，防止错误路由或异常响应被当作目标执行凭证。
 * 4. 本客户端不创建 Manifest、不执行 Validation，也不直接触发 Publication。
 * </pre>
 */
@Component
public class TaskControlAcceptedExecutionResultClient {

    private final RestClient restClient;

    /**
     * <pre>
     * 构造 Task Control Accepted Result 客户端
     * 用途：根据配置的 Task Control 内部地址创建生产 RestClient。
     * </pre>
     */
    @Autowired
    public TaskControlAcceptedExecutionResultClient(
            @Value("${platform.integrations.task-control.base-url:http://127.0.0.1:8087}") String baseUrl
    ) {
        this(RestClient.builder().baseUrl(baseUrl).build());
    }

    /**
     * <pre>
     * 注入已配置的 HTTP 客户端
     * 用途：注入由生产构造器创建的 RestClient；该构造器仅用于测试绑定 MockRestServiceServer。
     * 1. 生产环境通过上方构造器创建客户端。
     * 2. 包级构造器仅供同包测试注入 MockRestServiceServer 绑定的客户端。
     * </pre>
     */
    TaskControlAcceptedExecutionResultClient(RestClient restClient) {
        this.restClient = restClient;
    }

    /**
     * <pre>
     * 按完整执行身份查询 Accepted Result
     * 用途：通过 Task Control 查询指定执行四元组的 Accepted Result，并对响应身份做二次核验。
     * 1. 输入身份缺失或 Fencing Token 非法时直接拒绝。
     * 2. 仅将 HTTP 404 转换为空结果；超时、连接失败和 5xx 不得降级成“未找到”。
     * 3. 返回记录的四项身份必须与请求完全一致。
     * </pre>
     */
    public Optional<AcceptedExecutionResult> findAccepted(
            String taskId,
            String attemptId,
            long fencingToken,
            String eventId
    ) {
        requireText(taskId, "taskId");
        requireText(attemptId, "attemptId");
        requireText(eventId, "eventId");
        if (fencingToken < 1) {
            throw new IllegalArgumentException("fencingToken must be positive");
        }

        final AcceptedExecutionResult result;
        try {
            result = restClient.get()
                    .uri("/internal/tasks/{taskId}/attempts/{attemptId}/accepted-result"
                                    + "?fencingToken={fencingToken}&eventId={eventId}",
                            taskId, attemptId, fencingToken, eventId)
                    .retrieve()
                    .body(AcceptedExecutionResult.class);
        } catch (HttpClientErrorException.NotFound notFound) {
            return Optional.empty();
        }

        if (result == null) {
            throw new IllegalStateException("Task Control returned an empty Accepted Result body");
        }
        if (!taskId.equals(result.taskId())
                || !attemptId.equals(result.attemptId())
                || fencingToken != result.fencingToken()
                || !eventId.equals(result.eventId())) {
            throw new IllegalStateException("Task Control Accepted Result identity does not match the request");
        }
        return Optional.of(result);
    }

    /**
     * <pre>
     * 校验查询身份字段
     * 用途：拒绝空白 Task、Attempt 或 Event 标识，避免发起无效远程请求。
     * </pre>
     */
    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
