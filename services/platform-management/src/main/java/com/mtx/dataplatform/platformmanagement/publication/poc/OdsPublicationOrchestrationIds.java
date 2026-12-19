package com.mtx.dataplatform.platformmanagement.publication.poc;

import com.mtx.dataplatform.contracts.poc.OdsOrderPocReadModel;
import com.mtx.dataplatform.contracts.poc.PocReadModel;

/**
 * ODS Order POC 发布编排使用的固定身份，与 contracts 模块保持一致。
 */
public final class OdsPublicationOrchestrationIds {

    public static final String ODS_DATASET_ID = OdsOrderPocReadModel.DATASET_ID;
    public static final String ODS_CONTRACT_ID = OdsOrderPocReadModel.CONTRACT_ID;
    public static final String ODS_CONTRACT_VERSION = OdsOrderPocReadModel.CONTRACT_VERSION;
    public static final String ODS_SCHEMA_VERSION = OdsOrderPocReadModel.SCHEMA_VERSION;
    public static final String ODS_CONTRACT_DIGEST =
            OdsOrderPocReadModel.datasetReadContract().identity().contractDigest();

    public static final String WORKER_OUTPUT_DATASET_ID = PocReadModel.DATASET_ID;

    private OdsPublicationOrchestrationIds() {
    }
}