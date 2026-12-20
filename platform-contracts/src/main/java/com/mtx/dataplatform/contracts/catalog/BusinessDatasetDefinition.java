package com.mtx.dataplatform.contracts.catalog;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.QueryDefinition;

import java.util.List;

/**
 * 一个业务数据集的完整声明：它对外暴露哪些不可变 Read Contract 版本，以及绑定这些版本的查询定义。
 *
 * <p>用途：这是「新增一个业务数据集」的唯一代码入口。平台侧的启动登记器（Platform Management 的
 * Contract 登记、Data Service 的 Query Definition 登记）只消费本接口，不包含任何具体数据集的分支逻辑，
 * 因此新增业务类型不需要复制或修改平台内部 Bootstrap 配置类，也不需要改中心分派代码。</p>
 *
 * <p>实现要求：</p>
 * <ol>
 *   <li>{@link #readContracts()} 返回的契约必须是 {@link DatasetReadContract.Status#DRAFT}，
 *       生命周期推进由平台登记器负责；实现类不得自行发布。</li>
 *   <li>同一实现内的 datasetId、contract 版本身份、query 版本身份必须唯一；跨实现的唯一性由
 *       {@link DatasetCatalog} 在启动时校验，冲突直接导致启动失败，不会静默覆盖已发布版本。</li>
 *   <li>本接口只描述「声明」，不包含任何注册、发布、写库或网络调用，便于纯单元测试。</li>
 * </ol>
 */
public interface BusinessDatasetDefinition {

    /**
     * 数据集稳定标识，例如 {@code dataset.poc.ods-payments}。
     *
     * <p>必须与其全部 Read Contract 的 {@code identity().datasetId()} 完全一致；
     * 不一致会在 {@link DatasetCatalog} 构造时失败，避免「声明归属」与「契约归属」两份事实漂移。</p>
     */
    String datasetId();

    /** 该数据集的全部不可变 Read Contract 版本（DRAFT）。 */
    List<DatasetReadContract> readContracts();

    /** 绑定上述契约的查询定义；允许为空（仅登记契约、暂不开放查询）。 */
    List<QueryDefinition> queryDefinitions();
}
