package com.mtx.dataplatform.workerruntime.execution.executor;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.poc.OdsPaymentPocRow;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

/**
 * 支付观察 POC 的 Executor：把一条已解析的原始支付报文转成不可变支付观察行。
 *
 * <p>与 {@link OrderWorkerExecutor} 的分工：本类只做「输入校验 + 输出契约生成」，
 * 不接触存储、Claim 凭证或任务状态；持久化与 Manifest 由 Runner 与输出 Writer 负责。</p>
 *
 * <p>taskType 刻意使用 {@code PAYMENT_OBSERVATION}，而不是平台内置的
 * {@code PIPELINE_EXECUTION}。原因见 {@link WorkerExecutorRegistry}：内置
 * {@code MockWorkerExecutor} 与 {@link OrderWorkerExecutor} 已共用 {@code PIPELINE_EXECUTION}
 * 并靠布尔开关互斥；新类型使用独立 taskType 可以完全避开该开关，互不影响。</p>
 *
 * <p>输入契约（最小 POC，只接受 JSON）：</p>
 * <pre>
 * {
 *   "order_id": "ORDER-1",         // 必填，最长 128
 *   "pay_type": "ONLINE",          // 必填，大写字母/数字/下划线，最长 32
 *   "amount": "12.50",             // 必填，最多 2 位小数的非负金额
 *   "currency": "CNY"              // 必填，ISO-4217 三位大写
 * }
 * </pre>
 *
 * <p><b>业务边界（不得越界）：</b>美团外卖报文没有支付交易号，{@code payType} 只表示
 * 货到付款/在线支付。本类因此只产出「支付观察」，不得推断支付成功、不得生成支付流水、
 * 不得把订单总价当作已核实实收。</p>
 */
@Component
@ConditionalOnProperty(
        prefix = "worker-runtime.executor.payment-observation",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true)
public class PaymentObservationExecutor implements WorkerExecutor {

    /** 任务类型：与路由配置中的 {@code task-type} 必须逐字相等。 */
    public static final String TASK_TYPE = "PAYMENT_OBSERVATION";

    private static final String FAILURE_CATEGORY = "INPUT_VALIDATION";
    private static final int MAX_ORDER_ID_LENGTH = 128;
    private static final int MAX_PAY_TYPE_LENGTH = 32;

    private final ObjectMapper mapper;

    public PaymentObservationExecutor(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public String taskType() {
        return TASK_TYPE;
    }

    @Override
    public WorkerExecutionResult execute(WorkerExecutionContext context) {
        if (context == null || context.snapshot() == null) {
            throw new IllegalArgumentException("EXECUTION_SNAPSHOT_REQUIRED");
        }
        if (!TASK_TYPE.equals(context.snapshot().taskType())) {
            throw new IllegalArgumentException("PAYMENT_EXECUTOR_TASK_TYPE_MISMATCH");
        }
        if (context.inputs().size() != 1) {
            return invalid("PAYMENT_INPUT_REFERENCE_COUNT_INVALID");
        }

        ResolvedExecutionInput input = context.inputs().get(0);
        if (!isJsonContentType(input.contentType()) || input.contentType().length() > 128) {
            return invalid("PAYMENT_INPUT_UNSUPPORTED_CONTENT_TYPE");
        }
        if (isBlank(input.ref()) || input.ref().length() > 512
                || isBlank(input.version()) || input.version().length() > 256) {
            return invalid("PAYMENT_INPUT_REFERENCE_INVALID");
        }

        final JsonNode document;
        try {
            document = mapper.reader()
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readTree(input.content());
        } catch (IOException exception) {
            return invalid("PAYMENT_INPUT_INVALID_JSON");
        }
        if (document == null || !document.isObject()) {
            return invalid("PAYMENT_INPUT_INVALID");
        }

        JsonNode orderIdNode = document.get("order_id");
        if (orderIdNode == null || !orderIdNode.isTextual()
                || orderIdNode.asText().isBlank()
                || orderIdNode.asText().length() > MAX_ORDER_ID_LENGTH) {
            return invalid("PAYMENT_ORDER_ID_INVALID");
        }

        JsonNode payTypeNode = document.get("pay_type");
        if (payTypeNode == null || !payTypeNode.isTextual()
                || !payTypeNode.asText().matches("[A-Z][A-Z0-9_]{0,31}")
                || payTypeNode.asText().length() > MAX_PAY_TYPE_LENGTH) {
            return invalid("PAYMENT_PAY_TYPE_INVALID");
        }

        JsonNode amountNode = document.get("amount");
        final String normalizedAmount;
        if (amountNode == null || !amountNode.isTextual()) {
            return invalid("PAYMENT_AMOUNT_INVALID");
        }
        try {
            // 复用契约的规范化规则，保证 Executor 与写入端对「同一金额」判断一致。
            normalizedAmount = OdsPaymentPocRow.normalizeAmount(amountNode.asText());
        } catch (IllegalArgumentException exception) {
            return invalid(exception.getMessage());
        }

        JsonNode currencyNode = document.get("currency");
        if (currencyNode == null || !currencyNode.isTextual()
                || !currencyNode.asText().matches("[A-Z]{3}")) {
            return invalid("PAYMENT_CURRENCY_INVALID");
        }

        byte[] rawPayload = input.content();
        try {
            // 摘要基于 Resolver 已校验的原始字节，不对 JSON 重新序列化。
            PaymentRow row = new PaymentRow(
                    orderIdNode.asText(),
                    payTypeNode.asText(),
                    normalizedAmount,
                    currencyNode.asText(),
                    input.ref(),
                    input.version(),
                    input.contentType(),
                    sha256(rawPayload)
            );
            return WorkerExecutionResult.succeeded(mapper.writeValueAsString(
                    new PaymentOutput(OdsPaymentPocRow.OUTPUT_TYPE, List.of(row))));
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("PAYMENT_OUTPUT_SERIALIZATION_FAILED", exception);
        }
    }

    private static boolean isJsonContentType(String contentType) {
        if (contentType == null) {
            return false;
        }
        String mediaType = contentType.split(";", 2)[0].trim();
        return "application/json".equals(mediaType.toLowerCase(Locale.ROOT));
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private static WorkerExecutionResult invalid(String safeErrorCode) {
        return WorkerExecutionResult.failed(FAILURE_CATEGORY, safeErrorCode);
    }

    private record PaymentOutput(String output_type, List<PaymentRow> rows) {
    }

    private record PaymentRow(
            String order_id,
            String pay_type,
            String amount,
            String currency,
            String input_ref,
            String input_version,
            String input_content_type,
            String raw_payload_sha256
    ) {
    }
}
