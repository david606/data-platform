package com.mtx.dataplatform.workerruntime.execution.executor;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.example.OdsFuiouPaymentPushRow;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

/**
 * 富友支付推送 ODS 的 Executor。独立 taskType，不生成支付事实。
 */
@Component
@ConditionalOnProperty(
        prefix = "worker-runtime.executor.fuiou-payment-push",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true)
public class FuiouPaymentPushExecutor implements WorkerExecutor {

    public static final String TASK_TYPE = "FUIOU_PAYMENT_PUSH_OBSERVATION";

    private static final String FAILURE_CATEGORY = "INPUT_VALIDATION";

    private final ObjectMapper mapper;

    public FuiouPaymentPushExecutor(ObjectMapper mapper) {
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
            throw new IllegalArgumentException("FUIOU_PAYMENT_PUSH_EXECUTOR_TASK_TYPE_MISMATCH");
        }
        if (context.inputs().size() != 1) {
            return invalid("FUIOU_PAYMENT_PUSH_INPUT_REFERENCE_COUNT_INVALID");
        }

        ResolvedExecutionInput input = context.inputs().get(0);
        if (!isJsonContentType(input.contentType()) || input.contentType().length() > 128) {
            return invalid("FUIOU_PAYMENT_PUSH_INPUT_UNSUPPORTED_CONTENT_TYPE");
        }
        if (isBlank(input.ref()) || input.ref().length() > 512
                || isBlank(input.version()) || input.version().length() > 256) {
            return invalid("FUIOU_PAYMENT_PUSH_INPUT_REFERENCE_INVALID");
        }

        final JsonNode document;
        try {
            document = mapper.reader()
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readTree(input.content());
        } catch (IOException exception) {
            return invalid("FUIOU_PAYMENT_PUSH_INPUT_INVALID_JSON");
        }
        if (document == null || !document.isObject()) {
            return invalid("FUIOU_PAYMENT_PUSH_INPUT_INVALID");
        }

        String paySsn = requiredText(document, "pay_ssn", 128);
        String payTm = requiredText(document, "pay_tm", 32);
        String mchntCd = requiredText(document, "mchnt_cd", 64);
        String payState = requiredText(document, "pay_state", 16);
        String fySettle = requiredText(document, "fy_settle", 8);
        String acntNoInfoList = requiredText(document, "acnt_no_info_list", 4096);
        String payAmt = requiredText(document, "pay_amt", 32);
        String orderNo = requiredText(document, "order_no", 128);
        String rawJson = requiredText(document, "raw_json", 8192);
        if (paySsn == null) {
            return invalid("FUIOU_PAYMENT_PUSH_PAY_SSN_INVALID");
        }
        if (payTm == null) {
            return invalid("FUIOU_PAYMENT_PUSH_PAY_TM_INVALID");
        }
        if (mchntCd == null) {
            return invalid("FUIOU_PAYMENT_PUSH_MCHNT_CD_INVALID");
        }
        if (payState == null) {
            return invalid("FUIOU_PAYMENT_PUSH_PAY_STATE_INVALID");
        }
        if (!"true".equals(fySettle) && !"false".equals(fySettle)) {
            return invalid("FUIOU_PAYMENT_PUSH_FY_SETTLE_INVALID");
        }
        if (acntNoInfoList == null) {
            return invalid("FUIOU_PAYMENT_PUSH_ACNT_NO_INFO_LIST_INVALID");
        }
        if (payAmt == null) {
            return invalid("FUIOU_PAYMENT_PUSH_PAY_AMT_INVALID");
        }
        if (orderNo == null) {
            return invalid("FUIOU_PAYMENT_PUSH_ORDER_NO_INVALID");
        }
        if (rawJson == null) {
            return invalid("FUIOU_PAYMENT_PUSH_RAW_JSON_INVALID");
        }

        String sourcePaySsn = optionalText(document, "source_pay_ssn", 128);
        String refundTm = optionalText(document, "refund_tm", 32);
        String refundAmt = optionalText(document, "refund_amt", 32);

        try {
            FuiouPaymentPushRow row = new FuiouPaymentPushRow(
                    paySsn, payTm, mchntCd, payState, sourcePaySsn, refundTm, refundAmt,
                    fySettle, acntNoInfoList, payAmt, orderNo, rawJson,
                    input.ref(), input.version(), input.contentType(), sha256(input.content()));
            return WorkerExecutionResult.succeeded(mapper.writeValueAsString(
                    new FuiouPaymentPushOutput(OdsFuiouPaymentPushRow.OUTPUT_TYPE, List.of(row))));
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("FUIOU_PAYMENT_PUSH_OUTPUT_SERIALIZATION_FAILED", exception);
        }
    }

    private static String requiredText(JsonNode fields, String name, int maxLength) {
        JsonNode node = fields.get(name);
        if (node == null || node.isNull() || !node.isValueNode()) {
            return null;
        }
        String value = node.asText().trim();
        if (value.isBlank() || value.length() > maxLength) {
            return null;
        }
        return value;
    }

    private static String optionalText(JsonNode fields, String name, int maxLength) {
        JsonNode node = fields.get(name);
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isValueNode()) {
            return null;
        }
        String value = node.asText();
        if (value == null || value.isBlank() || value.length() > maxLength) {
            return null;
        }
        return value;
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

    private record FuiouPaymentPushOutput(String output_type, List<FuiouPaymentPushRow> rows) {
    }

    private record FuiouPaymentPushRow(
            String pay_ssn,
            String pay_tm,
            String mchnt_cd,
            String pay_state,
            String source_pay_ssn,
            String refund_tm,
            String refund_amt,
            String fy_settle,
            String acnt_no_info_list,
            String pay_amt,
            String order_no,
            String raw_json,
            String input_ref,
            String input_version,
            String input_content_type,
            String raw_payload_sha256
    ) {
    }
}
