package com.mtx.dataplatform.workerruntime.execution.executor;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.example.DwdFuiouPaymentSourceRow;
import com.mtx.dataplatform.contracts.example.DwdFuiouRefundSourceRow;
import com.mtx.dataplatform.contracts.example.OdsFuiouPaymentPushRow;
import com.mtx.dataplatform.workerruntime.execution.fuiou.PublishedFuiouPaymentLookup;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

/**
 * 富友支付/退款来源事实。payState=1 写支付事实；payState=2 必须先验证已发布原支付。
 */
@Component
@ConditionalOnBean(PublishedFuiouPaymentLookup.class)
@ConditionalOnProperty(
        prefix = "worker-runtime.executor.fuiou-payment-source-fact",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true)
public class FuiouPaymentSourceFactExecutor implements WorkerExecutor {

    public static final String TASK_TYPE = "FUIOU_PAYMENT_SOURCE_FACT_TRANSFORM";

    private static final String FAILURE_CATEGORY = "TRANSFORM_VALIDATION";

    private final ObjectMapper mapper;
    private final PublishedFuiouPaymentLookup originalPaymentLookup;

    public FuiouPaymentSourceFactExecutor(
            ObjectMapper mapper, PublishedFuiouPaymentLookup originalPaymentLookup) {
        this.mapper = mapper;
        this.originalPaymentLookup = originalPaymentLookup;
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
            throw new IllegalArgumentException("FUIOU_PAYMENT_SOURCE_FACT_TASK_TYPE_MISMATCH");
        }
        if (context.inputs().size() != 1) {
            return invalid("FUIOU_PAYMENT_SOURCE_FACT_INPUT_REFERENCE_COUNT_INVALID");
        }
        ResolvedExecutionInput input = context.inputs().get(0);
        if (!isJsonContentType(input.contentType())) {
            return invalid("FUIOU_PAYMENT_SOURCE_FACT_INPUT_UNSUPPORTED_CONTENT_TYPE");
        }
        final JsonNode document;
        try {
            document = mapper.reader()
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readTree(input.content());
        } catch (IOException exception) {
            return invalid("FUIOU_PAYMENT_SOURCE_FACT_INPUT_INVALID_JSON");
        }
        if (document == null || !document.isObject()) {
            return invalid("FUIOU_PAYMENT_SOURCE_FACT_INPUT_INVALID");
        }

        String paySsn = requiredText(document, "pay_ssn", 128);
        String payTm = requiredText(document, "pay_tm", 32);
        String mchntCd = requiredText(document, "mchnt_cd", 64);
        String payState = requiredText(document, "pay_state", 16);
        String fySettle = requiredText(document, "fy_settle", 8);
        String payAmt = requiredText(document, "pay_amt", 32);
        String orderNo = requiredText(document, "order_no", 128);
        if (paySsn == null) {
            return invalid("FUIOU_PAYMENT_SOURCE_FACT_PAY_SSN_INVALID");
        }
        if (payTm == null) {
            return invalid("FUIOU_PAYMENT_SOURCE_FACT_PAY_TM_INVALID");
        }
        if (mchntCd == null) {
            return invalid("FUIOU_PAYMENT_SOURCE_FACT_MCHNT_CD_INVALID");
        }
        if (payState == null) {
            return invalid("FUIOU_PAYMENT_SOURCE_FACT_PAY_STATE_INVALID");
        }
        if (!"true".equals(fySettle) && !"false".equals(fySettle)) {
            return invalid("FUIOU_PAYMENT_SOURCE_FACT_FY_SETTLE_INVALID");
        }
        if (payAmt == null) {
            return invalid("FUIOU_PAYMENT_SOURCE_FACT_PAY_AMT_INVALID");
        }
        if (orderNo == null) {
            return invalid("FUIOU_PAYMENT_SOURCE_FACT_ORDER_NO_INVALID");
        }
        if (isBlank(input.ref()) || isBlank(input.version())) {
            return invalid("FUIOU_PAYMENT_SOURCE_FACT_INPUT_REFERENCE_INVALID");
        }

        try {
            if ("1".equals(payState)) {
                PaymentFactRow row = new PaymentFactRow(
                        paySsn, payTm, mchntCd, payState, fySettle, payAmt, orderNo,
                        DwdFuiouPaymentSourceRow.ORDER_ASSOCIATION_KIND,
                        input.ref(), input.version(), sha256(input.content()));
                return WorkerExecutionResult.succeeded(mapper.writeValueAsString(
                        new OutputEnvelope(DwdFuiouPaymentSourceRow.OUTPUT_TYPE, List.of(row))));
            }
            if ("2".equals(payState)) {
                String sourcePaySsn = requiredText(document, "source_pay_ssn", 128);
                String refundTm = requiredText(document, "refund_tm", 32);
                String refundAmt = requiredText(document, "refund_amt", 32);
                if (sourcePaySsn == null) {
                    return invalid("FUIOU_ORIGINAL_PAYMENT_SSN_MISSING");
                }
                if (refundTm == null) {
                    return invalid("FUIOU_PAYMENT_SOURCE_FACT_REFUND_TM_INVALID");
                }
                if (refundAmt == null) {
                    return invalid("FUIOU_PAYMENT_SOURCE_FACT_REFUND_AMT_INVALID");
                }
                PublishedFuiouPaymentLookup.OriginalPayment original;
                try {
                    original = originalPaymentLookup.requirePublishedPayment(sourcePaySsn);
                } catch (PublishedFuiouPaymentLookup.OriginalPaymentLookupException exception) {
                    return invalid(safeCode(exception.getMessage()));
                }
                OdsFuiouPaymentPushRow originalRow = original.row();
                RefundFactRow row = new RefundFactRow(
                        paySsn, payTm, mchntCd, payState, sourcePaySsn, refundTm, refundAmt,
                        fySettle, payAmt, orderNo, DwdFuiouRefundSourceRow.ORDER_ASSOCIATION_KIND,
                        original.datasetVersionId(),
                        originalRow.taskId(), originalRow.attemptId(),
                        Long.toString(originalRow.fencingToken()),
                        Long.toString(originalRow.claimGeneration()),
                        originalRow.contentDigest(),
                        input.ref(), input.version(), sha256(input.content()));
                return WorkerExecutionResult.succeeded(mapper.writeValueAsString(
                        new OutputEnvelope(DwdFuiouRefundSourceRow.OUTPUT_TYPE, List.of(row))));
            }
            return invalid("FUIOU_PAYMENT_SOURCE_FACT_PAY_STATE_UNSUPPORTED");
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("FUIOU_PAYMENT_SOURCE_FACT_OUTPUT_SERIALIZATION_FAILED", exception);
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

    private static String safeCode(String rawCode) {
        if (rawCode == null || rawCode.isBlank()) {
            return "FUIOU_ORIGINAL_PAYMENT_LOOKUP_FAILED";
        }
        return rawCode.replace(':', '_').replaceAll("[^A-Za-z0-9_.-]", "_").toUpperCase(Locale.ROOT);
    }

    private static WorkerExecutionResult invalid(String safeErrorCode) {
        return WorkerExecutionResult.failed(FAILURE_CATEGORY, safeErrorCode);
    }

    private record OutputEnvelope(String output_type, List<?> rows) {
    }

    private record PaymentFactRow(
            String pay_ssn, String pay_tm, String mchnt_cd, String pay_state, String fy_settle,
            String pay_amt, String order_no, String order_association_kind,
            String source_input_ref, String source_input_version, String source_raw_payload_sha256) {
    }

    private record RefundFactRow(
            String pay_ssn, String pay_tm, String mchnt_cd, String pay_state, String source_pay_ssn,
            String refund_tm, String refund_amt, String fy_settle, String pay_amt, String order_no,
            String order_association_kind, String original_dataset_version_id,
            String original_task_id, String original_attempt_id,
            String original_fencing_token, String original_claim_generation,
            String original_content_digest,
            String source_input_ref, String source_input_version, String source_raw_payload_sha256) {
    }
}
