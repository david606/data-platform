package com.mtx.dataplatform.workerruntime.execution.fuiou;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.example.DwdFuiouCandidateOrderHeaderRow;
import com.mtx.dataplatform.contracts.example.OdsFuiouOrderPushRow;
import com.mtx.dataplatform.workerruntime.execution.executor.WorkerExecutionResult;
import com.mtx.dataplatform.workerruntime.execution.transform.DataTransformHandler;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * 富友候选订单头 DWD：已发布订单推送 ODS，仅 {@code orderType=01} 进入。
 */
@Component
public final class FuiouCandidateOrderHeaderTransform implements DataTransformHandler {

    private static final String FAILURE_CATEGORY = "TRANSFORM_VALIDATION";

    private final ObjectMapper mapper;
    private final PublishedFuiouOrderLookup fuiouLookup;

    public FuiouCandidateOrderHeaderTransform(ObjectMapper mapper, PublishedFuiouOrderLookup fuiouLookup) {
        this.mapper = Objects.requireNonNull(mapper, "mapper");
        this.fuiouLookup = Objects.requireNonNull(fuiouLookup, "fuiouLookup");
    }

    @Override
    public String transformId() {
        return DwdFuiouCandidateOrderHeaderRow.TRANSFORM_ID;
    }

    @Override
    public WorkerExecutionResult transform(String orderNo) {
        final PublishedFuiouOrderLookup.PublishedRow<OdsFuiouOrderPushRow> published;
        try {
            published = fuiouLookup.requirePublishedOrder(orderNo);
        } catch (PublishedFuiouOrderLookup.LookupException exception) {
            return invalid(safeCode(exception.getMessage()));
        }
        OdsFuiouOrderPushRow ods = published.row();
        if (!orderNo.equals(ods.orderNo())) {
            return invalid("FUIOU_DWD_ORDER_NO_MISMATCH");
        }
        String orderType = ods.orderType();
        if (DwdFuiouCandidateOrderHeaderRow.ORDER_TYPE_EXCLUDED_02.equals(orderType)
                || DwdFuiouCandidateOrderHeaderRow.ORDER_TYPE_EXCLUDED_03.equals(orderType)) {
            return invalid("FUIOU_DWD_ORDER_TYPE_EXCLUDED");
        }
        if (!DwdFuiouCandidateOrderHeaderRow.ORDER_TYPE_CANDIDATE.equals(orderType)) {
            return invalid("FUIOU_DWD_ORDER_TYPE_REJECTED");
        }
        FuiouCandidateRow row = new FuiouCandidateRow(
                ods.orderNo(),
                ods.shopId(),
                ods.mchntCd(),
                ods.orderType(),
                ods.channelType(),
                ods.pushType(),
                ods.orderState(),
                ods.orderAmt(),
                ods.payAmt(),
                DwdFuiouCandidateOrderHeaderRow.AMOUNT_UNIT,
                ods.crtTm(),
                DwdFuiouCandidateOrderHeaderRow.TIME_EPOCH,
                DwdFuiouCandidateOrderHeaderRow.DINE_IN_RULE,
                published.datasetVersionId(),
                published.contentDigest());
        try {
            return WorkerExecutionResult.succeeded(mapper.writeValueAsString(
                    new OutputEnvelope(DwdFuiouCandidateOrderHeaderRow.OUTPUT_TYPE, List.of(row))));
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("DATA_TRANSFORM_OUTPUT_SERIALIZATION_FAILED", exception);
        }
    }

    private static String safeCode(String rawCode) {
        if (rawCode == null || rawCode.isBlank()) {
            return "DATA_TRANSFORM_FAILED";
        }
        return rawCode.replace(':', '_').replaceAll("[^A-Za-z0-9_.-]", "_").toUpperCase(Locale.ROOT);
    }

    private static WorkerExecutionResult invalid(String errorCode) {
        return WorkerExecutionResult.failed(FAILURE_CATEGORY, errorCode);
    }

    private record OutputEnvelope(String output_type, List<?> rows) {
    }

    private record FuiouCandidateRow(
            String order_no,
            String shop_id,
            String mchnt_cd,
            String source_order_type,
            String channel_type,
            String push_type,
            String raw_order_state,
            String order_amt,
            String pay_amt,
            String amount_unit,
            String crt_tm,
            String time_epoch,
            String dine_in_rule,
            String ods_dataset_version_id,
            String ods_content_digest
    ) {
    }
}
