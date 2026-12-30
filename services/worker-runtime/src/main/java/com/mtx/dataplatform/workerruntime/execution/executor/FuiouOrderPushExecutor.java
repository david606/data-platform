package com.mtx.dataplatform.workerruntime.execution.executor;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.example.OdsFuiouOrderPushRow;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

/**
 * 富友订单推送 ODS 的 Executor。
 *
 * <p>独立 taskType {@code FUIOU_ORDER_PUSH_OBSERVATION}。保存候选订单头所需观察字段原文
 * 与 Claim、溯源信息。不映射堂食外卖收银，不换算金额或时间，不合并支付推送。</p>
 */
@Component
@ConditionalOnProperty(
        prefix = "worker-runtime.executor.fuiou-order-push",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true)
public class FuiouOrderPushExecutor implements WorkerExecutor {

    public static final String TASK_TYPE = "FUIOU_ORDER_PUSH_OBSERVATION";

    private static final String FAILURE_CATEGORY = "INPUT_VALIDATION";
    private static final int MAX_ORDER_NO_LENGTH = 128;
    private static final int MAX_TYPE_LENGTH = 16;
    private static final int MAX_REC_UPD_TM_LENGTH = 32;
    private static final int MAX_MCHNT_CD_LENGTH = 64;
    private static final int MAX_SHOP_ID_LENGTH = 128;
    private static final int MAX_AMOUNT_LENGTH = 64;
    private static final int MAX_PAY_SSN_LENGTH = 128;

    private final ObjectMapper mapper;

    public FuiouOrderPushExecutor(ObjectMapper mapper) {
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
            throw new IllegalArgumentException("FUIOU_ORDER_PUSH_EXECUTOR_TASK_TYPE_MISMATCH");
        }
        if (context.inputs().size() != 1) {
            return invalid("FUIOU_ORDER_PUSH_INPUT_REFERENCE_COUNT_INVALID");
        }

        ResolvedExecutionInput input = context.inputs().get(0);
        if (!isJsonContentType(input.contentType()) || input.contentType().length() > 128) {
            return invalid("FUIOU_ORDER_PUSH_INPUT_UNSUPPORTED_CONTENT_TYPE");
        }
        if (isBlank(input.ref()) || input.ref().length() > 512
                || isBlank(input.version()) || input.version().length() > 256) {
            return invalid("FUIOU_ORDER_PUSH_INPUT_REFERENCE_INVALID");
        }

        final JsonNode document;
        try {
            document = mapper.reader()
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readTree(input.content());
        } catch (IOException exception) {
            return invalid("FUIOU_ORDER_PUSH_INPUT_INVALID_JSON");
        }
        if (document == null || !document.isObject()) {
            return invalid("FUIOU_ORDER_PUSH_INPUT_INVALID");
        }

        String orderNo = requiredText(document, "order_no", MAX_ORDER_NO_LENGTH);
        String orderType = requiredText(document, "order_type", MAX_TYPE_LENGTH);
        String pushType = requiredText(document, "push_type", MAX_TYPE_LENGTH);
        String recUpdTm = requiredText(document, "rec_upd_tm", MAX_REC_UPD_TM_LENGTH);
        String mchntCd = requiredText(document, "mchnt_cd", MAX_MCHNT_CD_LENGTH);
        String shopId = requiredText(document, "shop_id", MAX_SHOP_ID_LENGTH);
        String orderState = requiredText(document, "order_state", MAX_TYPE_LENGTH);
        String orderAmt = requiredText(document, "order_amt", MAX_AMOUNT_LENGTH);
        String payAmt = requiredText(document, "pay_amt", MAX_AMOUNT_LENGTH);
        String crtTm = requiredText(document, "crt_tm", MAX_REC_UPD_TM_LENGTH);
        String channelType = requiredText(document, "channel_type", MAX_TYPE_LENGTH);
        String paySsn = requiredText(document, "pay_ssn", MAX_PAY_SSN_LENGTH);
        if (orderNo == null) {
            return invalid("FUIOU_ORDER_PUSH_ORDER_NO_INVALID");
        }
        if (orderType == null) {
            return invalid("FUIOU_ORDER_PUSH_ORDER_TYPE_INVALID");
        }
        if (pushType == null) {
            return invalid("FUIOU_ORDER_PUSH_PUSH_TYPE_INVALID");
        }
        if (recUpdTm == null) {
            return invalid("FUIOU_ORDER_PUSH_REC_UPD_TM_INVALID");
        }
        if (mchntCd == null) {
            return invalid("FUIOU_ORDER_PUSH_MCHNT_CD_INVALID");
        }
        if (shopId == null) {
            return invalid("FUIOU_ORDER_PUSH_SHOP_ID_INVALID");
        }
        if (orderState == null) {
            return invalid("FUIOU_ORDER_PUSH_ORDER_STATE_INVALID");
        }
        if (orderAmt == null) {
            return invalid("FUIOU_ORDER_PUSH_ORDER_AMT_INVALID");
        }
        if (payAmt == null) {
            return invalid("FUIOU_ORDER_PUSH_PAY_AMT_INVALID");
        }
        if (crtTm == null) {
            return invalid("FUIOU_ORDER_PUSH_CRT_TM_INVALID");
        }
        if (channelType == null) {
            return invalid("FUIOU_ORDER_PUSH_CHANNEL_TYPE_INVALID");
        }
        if (paySsn == null) {
            return invalid("FUIOU_ORDER_PUSH_PAY_SSN_INVALID");
        }
        if (!"1".equals(pushType) && !"3".equals(pushType)) {
            return invalid("FUIOU_ORDER_PUSH_PUSH_TYPE_UNSUPPORTED_" + safeCode(pushType));
        }

        byte[] rawPayload = input.content();
        try {
            FuiouOrderPushRow row = new FuiouOrderPushRow(
                    orderNo, orderType, pushType, recUpdTm, mchntCd,
                    shopId, orderState, orderAmt, payAmt, crtTm, channelType, paySsn,
                    input.ref(), input.version(), input.contentType(), sha256(rawPayload));
            return WorkerExecutionResult.succeeded(mapper.writeValueAsString(
                    new FuiouOrderPushOutput(OdsFuiouOrderPushRow.OUTPUT_TYPE, List.of(row))));
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("FUIOU_ORDER_PUSH_OUTPUT_SERIALIZATION_FAILED", exception);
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

    static String safeCode(String rawCode) {
        if (rawCode == null || rawCode.isBlank()) {
            return "FUIOU_ORDER_PUSH_INPUT_INVALID";
        }
        return rawCode.replace(':', '_')
                .replaceAll("[^A-Za-z0-9_.-]", "_")
                .toUpperCase(Locale.ROOT);
    }

    private record FuiouOrderPushOutput(String output_type, List<FuiouOrderPushRow> rows) {
    }

    private record FuiouOrderPushRow(
            String order_no,
            String order_type,
            String push_type,
            String rec_upd_tm,
            String mchnt_cd,
            String shop_id,
            String order_state,
            String order_amt,
            String pay_amt,
            String crt_tm,
            String channel_type,
            String pay_ssn,
            String input_ref,
            String input_version,
            String input_content_type,
            String raw_payload_sha256
    ) {
    }
}
