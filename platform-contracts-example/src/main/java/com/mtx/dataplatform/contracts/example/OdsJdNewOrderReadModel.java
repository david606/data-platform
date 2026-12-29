package com.mtx.dataplatform.contracts.example;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.DatasetReadContractDigestCalculator;
import com.mtx.dataplatform.contracts.DatasetReadContractIdentity;
import com.mtx.dataplatform.contracts.FieldDefinition;
import com.mtx.dataplatform.contracts.LogicalObjectDefinition;
import com.mtx.dataplatform.contracts.PhysicalMapping;
import com.mtx.dataplatform.contracts.QueryCapability;
import com.mtx.dataplatform.contracts.QueryDefinition;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 独立的京东 newOrder 观察 ODS Dataset：{@code dataset.example.jd-new-order}。
 *
 * <p>查询能力最小：只开放 {@code bill_id} 精确过滤。不映射订单状态，不合并配送或售后。</p>
 */
public final class OdsJdNewOrderReadModel {

    public static final String DATASET_ID = "dataset.example.jd-new-order";
    public static final String CONTRACT_ID = "example.jd-new-order";
    public static final String CONTRACT_VERSION = "v1";
    public static final String SCHEMA_VERSION = "ods-jd-new-order-v1";
    public static final String LOGICAL_OBJECT_ID = OdsJdNewOrderRow.LOGICAL_OBJECT_ID;
    public static final String QUERY_ID = "jd-new-orders.search";
    public static final String QUERY_VERSION = "v1";
    public static final String PHYSICAL_OBJECT_NAME = OdsJdNewOrderRow.TABLE;
    public static final String STORAGE_PROFILE_ID = OdsJdNewOrderRow.STORAGE_PROFILE_ID;

    public static final String BILL_ID_PARAMETER = "billId";
    public static final String BILL_ID_EQUALS_TEMPLATE = "bill-id-equals";

    public static final String BILL_ID_FIELD = "field.bill-id";
    public static final String SOURCE_STATUS_FIELD = "field.source-status";
    public static final String SOURCE_TIMESTAMP_FIELD = "field.source-timestamp";
    public static final String MESSAGE_TYPE_FIELD = "field.message-type";
    public static final String APP_KEY_FIELD = "field.app-key";
    public static final String ENCRYPTED_FIELD = "field.encrypted";

    private static final int QUERY_TIMEOUT_MILLIS = 10_000;
    private static final int MAX_FILTER_COUNT = 1;
    private static final int MAX_RESULT_ROWS = 100;
    private static final int DEFAULT_PAGE_SIZE = 10;
    private static final int MAX_PAGE_SIZE = 100;

    private OdsJdNewOrderReadModel() {
    }

    public static DatasetReadContract datasetReadContract() {
        FieldDefinition billId = new FieldDefinition(
                BILL_ID_FIELD, "billId", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition sourceStatus = new FieldDefinition(
                SOURCE_STATUS_FIELD, "sourceStatus", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition sourceTimestamp = new FieldDefinition(
                SOURCE_TIMESTAMP_FIELD, "sourceTimestamp", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition messageType = new FieldDefinition(
                MESSAGE_TYPE_FIELD, "messageType", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition appKey = new FieldDefinition(
                APP_KEY_FIELD, "appKey", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition encrypted = new FieldDefinition(
                ENCRYPTED_FIELD, "encrypted", FieldDefinition.LogicalType.STRING, false, null, null);

        List<FieldDefinition> fields = List.of(
                billId, sourceStatus, sourceTimestamp, messageType, appKey, encrypted);

        LogicalObjectDefinition logicalObject = new LogicalObjectDefinition(
                LOGICAL_OBJECT_ID,
                fields,
                new PhysicalMapping(
                        PHYSICAL_OBJECT_NAME,
                        OdsJdNewOrderRow.schemaDigest(),
                        Map.ofEntries(
                                Map.entry(BILL_ID_FIELD, "bill_id"),
                                Map.entry(SOURCE_STATUS_FIELD, "source_status"),
                                Map.entry(SOURCE_TIMESTAMP_FIELD, "source_timestamp"),
                                Map.entry(MESSAGE_TYPE_FIELD, "message_type"),
                                Map.entry(APP_KEY_FIELD, "app_key"),
                                Map.entry(ENCRYPTED_FIELD, "encrypted")))
        );

        QueryCapability capability = new QueryCapability(
                LOGICAL_OBJECT_ID,
                Map.ofEntries(
                        Map.entry(BILL_ID_FIELD, new QueryCapability.FieldCapability(
                                true, false, Set.of(QueryCapability.FilterOperator.EQUALS))),
                        Map.entry(SOURCE_STATUS_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(SOURCE_TIMESTAMP_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(MESSAGE_TYPE_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(APP_KEY_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(ENCRYPTED_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())))
        );

        DatasetReadContractIdentity placeholder = new DatasetReadContractIdentity(
                DATASET_ID, CONTRACT_ID, CONTRACT_VERSION, SCHEMA_VERSION, "0".repeat(64));
        DatasetReadContract draft = new DatasetReadContract(
                placeholder,
                DatasetReadContract.Status.DRAFT,
                DatasetReadContractDigestCalculator.PROFILE,
                List.of(logicalObject),
                List.of(capability),
                new DatasetReadContract.CompatibilityDeclaration(
                        "STRICT",
                        "京东 newOrder 观察 ODS 只读取 ods_jd_new_order 中的来源通知："
                                + "billId/status/timestamp 保存报文原始值，不映射订单状态，"
                                + "不生成订单事实，不做主动查询。")
        );
        String digest = new DatasetReadContractDigestCalculator().calculate(draft);
        return new DatasetReadContract(
                new DatasetReadContractIdentity(
                        DATASET_ID, CONTRACT_ID, CONTRACT_VERSION, SCHEMA_VERSION, digest),
                DatasetReadContract.Status.DRAFT,
                draft.digestProfile(),
                draft.logicalObjects(),
                draft.queryCapabilities(),
                draft.compatibility()
        );
    }

    public static QueryDefinition queryDefinition() {
        DatasetReadContractIdentity identity = datasetReadContract().identity();
        return new QueryDefinition(
                QUERY_ID,
                QUERY_VERSION,
                identity,
                LOGICAL_OBJECT_ID,
                List.of(BILL_ID_FIELD, SOURCE_STATUS_FIELD, SOURCE_TIMESTAMP_FIELD,
                        MESSAGE_TYPE_FIELD, APP_KEY_FIELD, ENCRYPTED_FIELD),
                List.of(
                        new QueryDefinition.ParameterDefinition(
                                BILL_ID_PARAMETER, FieldDefinition.LogicalType.STRING, false, 128, null)),
                List.of(
                        new QueryDefinition.FilterTemplate(
                                BILL_ID_EQUALS_TEMPLATE, BILL_ID_FIELD,
                                QueryCapability.FilterOperator.EQUALS, BILL_ID_PARAMETER)),
                List.of(),
                new QueryDefinition.PagePolicy(DEFAULT_PAGE_SIZE, MAX_PAGE_SIZE),
                new QueryDefinition.ExecutionLimits(MAX_RESULT_ROWS, QUERY_TIMEOUT_MILLIS, MAX_FILTER_COUNT, 0)
        );
    }
}
