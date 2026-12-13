# 查询分页排序稳定性审查记录

- 审查日期：2026-12-13
- 审查分支：`architecture/data-write-publication-v1`
- 审查基线：`e3735073e5b347ea962f659f7dcd53624c0d9a11`
- 审查性质：只读代码与契约审查
- 状态：GAP 已确认；尚未形成 Accepted 架构决策

## 1. 审查结论

当前查询链路能够限制排序字段只能来自已发布 Query Definition 的 SortTemplate，并通过 Dataset Read Contract 的 QueryCapability 检查字段是否允许排序。但当前契约没有声明逻辑对象的唯一键/候选键，也没有声明 Query Definition 的默认排序或分页稳定性策略。

因此，当前实现**不能保证跨请求、跨页的确定性排序**。分页完整性校验只能保证单次 Reader 返回的行数符合准确 totalRows，不能防止排序不稳定导致的跨页重复或遗漏。

本记录不授权修改查询排序语义，不新增隐式排序字段，不将本记录视为 ADR Accepted。

## 2. 代码证据

### 2.1 Dataset Read Contract 与逻辑字段

审查文件：

- `platform-contracts/src/main/java/com/mtx/dataplatform/contracts/DatasetReadContract.java`
- `platform-contracts/src/main/java/com/mtx/dataplatform/contracts/LogicalObjectDefinition.java`
- `platform-contracts/src/main/java/com/mtx/dataplatform/contracts/FieldDefinition.java`
- `platform-contracts/src/main/java/com/mtx/dataplatform/contracts/PhysicalMapping.java`
- `platform-contracts/src/main/java/com/mtx/dataplatform/contracts/QueryCapability.java`

现有 `FieldDefinition` 只声明 fieldId、name、logicalType、nullable、precision、scale，没有主键、唯一键、候选键、唯一性作用域或稳定行身份语义。

现有 `LogicalObjectDefinition` 校验字段 ID/名称唯一，以及物理映射覆盖所有逻辑字段；这里的“字段定义唯一”是字段元数据标识唯一，不代表业务数据行的字段值唯一。

现有 `QueryCapability.FieldCapability` 只声明 projectable、sortable 和 filterOperators。sortable 仅表示允许排序，不表示该字段唯一，也不表示可单独形成全序。

### 2.2 Query Definition

审查文件：

- `platform-contracts/src/main/java/com/mtx/dataplatform/contracts/QueryDefinition.java`
- `platform-contracts/src/main/java/com/mtx/dataplatform/contracts/QueryDefinitionDigestCalculator.java`

现有 Query Definition 包含显式 SortTemplate（fieldId + direction），但没有默认排序策略、唯一键 tie-breaker、NULL 顺序或稳定分页承诺。

Query Definition Digest Calculator 会将查询模板、分页策略和执行限制纳入语义摘要。若后续扩展排序语义，必须同步更新 canonical content 与 digest profile/兼容策略，不能只增加 Java 字段而遗漏摘要身份。

### 2.3 Reader 实现

审查文件：

- `services/data-service/src/main/java/com/mtx/dataplatform/dataservice/queryexecution/reader/MockPhysicalReader.java`

当前行为：

- sorts 为空时 comparator 返回 null，结果保留成员扫描输入顺序。
- 显式排序字段全部相等时 comparator 返回 0。
- 多成员数据先按计划成员顺序收集，再按用户排序字段排序。
- Java 稳定排序仅保留本次输入顺序，不构成跨请求的稳定顺序保证。

因此不能将当前 Mock Reader 的执行结果当作未来 Doris Reader 的物理顺序保证。

## 3. 已确认的风险边界

1. 相同排序值的记录可能在不同执行中采用不同相对顺序。
2. 未指定排序时，成员扫描顺序可能受 Reader、存储引擎或物理数据布局影响。
3. 多成员合并需要跨成员可比较、可确定的全局顺序；单成员内唯一不一定足够。
4. 如果 tie-breaker 字段没有投影给用户，Reader 仍需能从精确读取契约和执行计划安全读取它；这需要明确契约表达，不能从物理表名或数据库主键约定推断。
5. NULL 排序位置、字符串比较规则、时区/时间精度和数值比较语义都可能影响不同 Reader 的排序一致性。

## 4. 需要在设计决策前回答的问题

### 4.1 唯一性元数据放在哪里

需要决定是否在 Dataset Read Contract 中为 LogicalObjectDefinition 声明一个或多个候选键/唯一键。至少需要明确：

- key ID 与字段 ID 列表；
- 唯一性作用域：单物理成员、逻辑对象全局，还是 dataset version 全局；
- 是否允许复合键；
- NULL 是否允许出现在键字段中；
- 键的唯一性是上游数据契约保证，还是仅供查询优化器参考；
- 快照版本内唯一性是否由发布/质量门禁验证。

不得把 FieldDefinition 的 fieldId 唯一误认为数据值唯一。

### 4.2 Query Definition 的分页语义

需要明确每个查询定义属于以下哪类：

- 要求稳定分页：必须有默认排序，并且排序最终必须覆盖全局唯一键；
- 仅允许显式排序：未指定排序时拒绝分页查询；
- 允许无序查询：明确不承诺跨页稳定性，且是否允许 pageNumber > 1 需要单独定义。

不建议默认为所有查询静默追加字段。

### 4.3 显式排序的 tie-breaker

需要确定 tie-breaker 是：

- 由 Query Definition 显式声明；
- 从 Dataset Read Contract 中声明的候选键按固定规则选取；
- 或由平台为某类对象定义强制稳定行标识。

无论选择哪种方式，必须保证在整个逻辑对象的合并范围内唯一，而不只是每个 member 内唯一。

### 4.4 排序语义

需要明确 NULLS FIRST/LAST、ASC/DESC 组合、复合键字段顺序，以及不同 Reader 对类型比较的统一要求。若不同存储引擎不能实现同一排序语义，应由适配器能力校验拒绝，而不是静默降级。

## 5. 建议的验收场景

1. 同一排序字段存在大量重复值，连续读取所有页面后，结果无重复、无遗漏。
2. 相同排序值横跨多个 PhysicalMember，跨成员合并后仍形成确定全序。
3. 不指定排序时，严格按 Query Definition 的默认策略执行；无默认策略时按契约拒绝或明确标注不稳定。
4. 复合唯一键的字段顺序和方向固定，且不同执行结果一致。
5. NULL 排序规则在 Reader 间一致。
6. Reader 不支持契约要求的排序能力时明确失败，不返回伪稳定分页结果。
7. 分页排序策略进入 Query Definition Digest，语义变化导致摘要变化。
8. 发布快照内候选键重复时，按明确的数据质量/发布门禁策略处理，不得由 Reader 临时猜测。

## 6. 本轮明确不做

- 不给现有 FieldDefinition 直接增加未经讨论的 isPrimaryKey/isUnique 字段。
- 不把 member objectKey、物理行顺序、Map 顺序、hashCode 或到达顺序当作唯一 tie-breaker。
- 不修改 QueryDefinition、Dataset Read Contract、Digest Profile 或 Reader 行为。
- 不声称当前分页已具备生产级稳定性。
- 不连接 Doris，不执行数据库读写或 DDL。

## 7. 下一步

先确定逻辑对象唯一性契约的归属和作用域，再决定 Query Definition 如何引用稳定排序键。该决策需要作为独立 ADR 或现有查询契约 ADR 的明确修订，经评审后才能进入代码实现。
