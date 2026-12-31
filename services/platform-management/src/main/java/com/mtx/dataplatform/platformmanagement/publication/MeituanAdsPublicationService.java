package com.mtx.dataplatform.platformmanagement.publication;

import com.mtx.dataplatform.contracts.AcceptedExecutionResult;
import com.mtx.dataplatform.contracts.example.AdsMeituanOrderDailyMetricReadModel;
import com.mtx.dataplatform.platformmanagement.publication.manifest.ManifestRegistrationService;
import com.mtx.dataplatform.platformmanagement.publication.manifest.OutputManifestResolver;
import com.mtx.dataplatform.platformmanagement.publication.validation.PocValidationRuleSetConfiguration;
import com.mtx.dataplatform.platformmanagement.publication.validation.ValidationRunExecutionCoordinator;
import com.mtx.dataplatform.platformmanagement.taskcontrol.TaskControlAcceptedExecutionResultClient;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

/**
 * 美团订单日订单量指标（ADS）Task 成功后补齐既有 WriteIntent → Manifest → Validation → Prepare → Publish 链路。
 *
 * <p><b>为什么需要它</b>：ADS Task 成功只代表 Worker 已把指标行写入 Doris 并产出 Manifest，
 * 平台并不因此自动拥有「已发布版本」。发布必须显式建立 WriteIntent、登记 Manifest、
 * 执行 Validation、准备 Publication 并提交 Pointer。本类把这些既有能力串起来，
 * 使 ADS Task 成功可以自动走到 COMMITTED —— 与 ODS / DWD / DIM / DWS 已验证的形态完全同构。</p>
 *
 * <p><b>不重复实现发布</b>：本类不写 Doris、不写 Pointer、不新增状态机，
 * 只按当前 Intent 状态推进既有的五个服务；Pointer 推进仍由
 * {@link DatasetPublicationService#publish(String)} 在单个事务内以 CAS 完成。</p>
 *
 * <p><b>幂等</b>：幂等键由 Task/Attempt 确定性派生（前缀 {@code meituan-ads-publication-}），
 * 且优先按执行身份回查既有 Intent；因此 Task Control 重试、进程重启或并发请求都收敛到
 * 同一条 Intent 与同一条 Publication。数据集身份固定为
 * {@code dataset.example.ads-meituan-order-daily-metric}，与 ODS / DWD / DIM / DWS 的
 * callerScope、幂等键前缀和契约身份完全隔离。</p>
 *
 * <p><b>Validation 是发布前置</b>：只有 Validation Run 结果为 PASSED 才继续推进；
 * 非 PASSED 一律抛异常，Pointer 不会前进。ADS 的 Manifest 成员是 Doris 物理行
 * （{@code doris://.../ads_meituan_order_daily_metric/...}），由
 * {@code AdsMeituanOrderDailyMetricVerificationPlugin} 按表核验 schema 与 content digest，
 * 因此这里沿用与 ODS / DWD / DIM / DWS 相同的 {@code DATA_PLATFORM_POC/1} 规则集，
 * 不引入新的规则集版本。</p>
 *
 * <p><b>本类不读取 DWS</b>：ADS 只能消费已发布 DWS 数据这一约束由 Worker 侧
 * {@code AdsPublishedDwsOrderDailySource} 保证；本类只发布 Worker 已经产出的 ADS 行，
 * 不重算指标、不重新读取上游、不修改任何发布边界。</p>
 */
@Service
@ConditionalOnProperty(
        prefix = "platform.publication.manifest-registration",
        name = "enabled",
        havingValue = "true")
@ConditionalOnBean({ManifestRegistrationService.class, ValidationRunExecutionCoordinator.class})
public class MeituanAdsPublicationService {

    static final String ACTOR = "meituan-ads-auto";
    static final String CALLER_SCOPE = "meituan-ads-auto";
    static final String TASK_TYPE = "MEITUAN_ORDER_ADS_DAILY_METRIC";
    static final String IDEMPOTENCY_KEY_PREFIX = "meituan-ads-publication-";

    /** 只允许发布本数据集：调用方不能通过请求体替换目标数据集。 */
    static final String DATASET_ID = AdsMeituanOrderDailyMetricReadModel.DATASET_ID;

    private final WriteIntentService writeIntentService;
    private final ManifestRegistrationService manifestRegistrationService;
    private final OutputManifestResolver manifestResolver;
    private final ValidationRunExecutionCoordinator validationCoordinator;
    private final DatasetPublicationPreparationService preparationService;
    private final DatasetPublicationService publicationService;
    private final TaskControlAcceptedExecutionResultClient taskControlClient;
    private final JdbcTemplate jdbcTemplate;

    public MeituanAdsPublicationService(
            WriteIntentService writeIntentService,
            ManifestRegistrationService manifestRegistrationService,
            OutputManifestResolver manifestResolver,
            ValidationRunExecutionCoordinator validationCoordinator,
            DatasetPublicationPreparationService preparationService,
            DatasetPublicationService publicationService,
            TaskControlAcceptedExecutionResultClient taskControlClient,
            JdbcTemplate jdbcTemplate) {
        this.writeIntentService = writeIntentService;
        this.manifestRegistrationService = manifestRegistrationService;
        this.manifestResolver = manifestResolver;
        this.validationCoordinator = validationCoordinator;
        this.preparationService = preparationService;
        this.publicationService = publicationService;
        this.taskControlClient = taskControlClient;
        this.jdbcTemplate = jdbcTemplate;
    }

    public Result publishSucceededTransform(Command command) {
        validate(command);
        // 发布资格只认 Task Control 的权威 Accepted Result；FAILED 或未接受一律拒绝。
        AcceptedExecutionResult accepted = taskControlClient.findAccepted(
                command.taskId(), command.attemptId(), command.fencingToken(), command.eventId())
                .orElseThrow(() -> new WriteIntentService.AcceptedExecutionResultNotFoundException(command.eventId()));
        if (!"SUCCEEDED".equals(accepted.outcome())) {
            throw new IllegalStateException("MEITUAN_ADS_ACCEPTED_RESULT_NOT_SUCCEEDED");
        }
        if (accepted.outputManifestRef() == null || accepted.outputManifestRef().isBlank()) {
            throw new IllegalStateException("MEITUAN_ADS_OUTPUT_MANIFEST_MISSING");
        }

        WriteIntentService.WriteIntentResult intent = writeIntentService.findByExecution(
                DATASET_ID, command.taskId(), command.attemptId())
                .orElseGet(() -> createIntent(command));
        return advance(intent, accepted.outputManifestRef(), command.taskId());
    }

    private WriteIntentService.WriteIntentResult createIntent(Command command) {
        String digest = AdsMeituanOrderDailyMetricReadModel.datasetReadContract()
                .identity().contractDigest();
        return writeIntentService.create(new WriteIntentService.CreateWriteIntentCommand(
                DATASET_ID,
                command.taskId(),
                command.attemptId(),
                command.fencingToken(),
                command.eventId(),
                CALLER_SCOPE,
                idempotencyKey(command.taskId(), command.attemptId()),
                command.pipelineId(),
                command.pipelineVersion(),
                command.inputManifestRef(),
                command.inputManifestDigest().toLowerCase(Locale.ROOT),
                AdsMeituanOrderDailyMetricReadModel.CONTRACT_ID,
                AdsMeituanOrderDailyMetricReadModel.CONTRACT_VERSION,
                AdsMeituanOrderDailyMetricReadModel.SCHEMA_VERSION,
                digest,
                ACTOR));
    }

    /**
     * 按当前 Intent 状态幂等推进到 PUBLISHED。
     *
     * <p>每一步都重新读取状态，因此「上次执行到一半失败」的重试只会从断点继续，
     * 不会重复登记 Manifest 或重复提交 Publication。</p>
     */
    private Result advance(
            WriteIntentService.WriteIntentResult intent,
            String manifestRef,
            String taskId) {
        String status = currentStatus(intent.writeIntentId());
        if ("PUBLISHED".equals(status)) {
            return publishedResult(intent.writeIntentId());
        }
        if ("OPEN".equals(status)) {
            // Manifest 摘要必须对 Manifest 原始字节计算，不能用 Worker 的 resultDigest 代替。
            byte[] content = manifestResolver.resolve(manifestRef).content();
            manifestRegistrationService.register(new ManifestRegistrationService.RegisterManifestCommand(
                    intent.writeIntentId(),
                    manifestRef,
                    HexFormat.of().formatHex(sha256(content)),
                    ACTOR));
            status = currentStatus(intent.writeIntentId());
        }
        if ("OUTPUT_REGISTERED".equals(status)) {
            var validation = validationCoordinator.execute(
                    new ValidationRunExecutionCoordinator.ExecuteValidationRunCommand(
                            intent.writeIntentId(),
                            PocValidationRuleSetConfiguration.RULE_SET_ID,
                            PocValidationRuleSetConfiguration.RULE_SET_VERSION,
                            Duration.ofSeconds(30),
                            ACTOR,
                            taskId));
            if (!"PASSED".equals(validation.completed().result())) {
                // 非 PASSED 必须失败关闭：Intent 停在终结态，Pointer 不前进。
                throw new IllegalStateException("MEITUAN_ADS_VALIDATION_NOT_PASSED:"
                        + validation.completed().result());
            }
            status = currentStatus(intent.writeIntentId());
        }
        if ("READY_TO_PUBLISH".equals(status)) {
            preparationService.prepare(intent.writeIntentId(), ACTOR);
            status = currentStatus(intent.writeIntentId());
        }
        if ("PUBLISHING".equals(status)) {
            String publicationId = requirePublicationId(intent.writeIntentId());
            publicationService.publish(publicationId);
        }
        Result result = publishedResult(intent.writeIntentId());
        if (!"PUBLISHED".equals(result.intentStatus())) {
            throw new IllegalStateException("MEITUAN_ADS_NOT_PUBLISHED:" + result.intentStatus());
        }
        return result;
    }

    private String currentStatus(String writeIntentId) {
        String status = jdbcTemplate.queryForObject(
                "SELECT status FROM dataset_write_intent WHERE write_intent_id = ?",
                String.class, writeIntentId);
        if (status == null || status.isBlank()) {
            throw new IllegalStateException("MEITUAN_ADS_WRITE_INTENT_STATUS_MISSING");
        }
        return status;
    }

    private String requirePublicationId(String writeIntentId) {
        List<String> ids = jdbcTemplate.queryForList(
                """
                SELECT publication_id FROM dataset_publication
                WHERE write_intent_id = ?
                ORDER BY created_at DESC
                """,
                String.class, writeIntentId);
        if (ids.isEmpty()) {
            throw new IllegalStateException("MEITUAN_ADS_PUBLICATION_MISSING");
        }
        return ids.getFirst();
    }

    private Result publishedResult(String writeIntentId) {
        return jdbcTemplate.query("""
                SELECT i.write_intent_id AS intent_id, i.status AS intent_status,
                       p.publication_id AS publication_id, p.status AS publication_status
                FROM dataset_write_intent i
                LEFT JOIN dataset_publication p ON p.write_intent_id = i.write_intent_id
                WHERE i.write_intent_id = ?
                ORDER BY p.created_at DESC
                """, rs -> {
            if (!rs.next()) {
                throw new IllegalStateException("MEITUAN_ADS_WRITE_INTENT_MISSING");
            }
            return new Result(
                    rs.getString("intent_id"),
                    rs.getString("intent_status"),
                    rs.getString("publication_id"),
                    rs.getString("publication_status"));
        }, writeIntentId);
    }

    static String idempotencyKey(String taskId, String attemptId) {
        return IDEMPOTENCY_KEY_PREFIX + taskId + "-" + attemptId;
    }

    private static void validate(Command command) {
        requireText(command.taskId(), "taskId");
        requireText(command.attemptId(), "attemptId");
        requireText(command.eventId(), "eventId");
        requireText(command.pipelineId(), "pipelineId");
        requireText(command.pipelineVersion(), "pipelineVersion");
        requireText(command.inputManifestRef(), "inputManifestRef");
        requireText(command.inputManifestDigest(), "inputManifestDigest");
        if (command.fencingToken() < 1) {
            throw new IllegalArgumentException("fencingToken must be positive");
        }
        if (!command.inputManifestDigest().matches("(?i)[0-9a-f]{64}")) {
            throw new IllegalArgumentException("inputManifestDigest must be SHA-256 hex");
        }
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }

    private static byte[] sha256(byte[] content) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(content);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    public record Command(
            String taskId,
            String attemptId,
            long fencingToken,
            String eventId,
            String pipelineId,
            String pipelineVersion,
            String inputManifestRef,
            String inputManifestDigest) {
    }

    public record Result(
            String writeIntentId,
            String intentStatus,
            String publicationId,
            String publicationStatus) {
    }
}
