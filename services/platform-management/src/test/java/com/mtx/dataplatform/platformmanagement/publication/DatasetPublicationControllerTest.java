package com.mtx.dataplatform.platformmanagement.publication;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.LocalDateTime;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * <pre>
 * Dataset Publication HTTP 接口测试
 * 用途：验证内部发布命令的路由、响应结构和异常到 HTTP 状态码的映射。
 * 1. 使用 MockMvc 验证 Controller 边界，不代表真实 MySQL 发布事务已通过。
 * 2. 事务原子性由 DatasetPublicationService 集成测试覆盖。
 * </pre>
 */
class DatasetPublicationControllerTest {

    private DatasetPublicationService publicationService;
    private MockMvc mockMvc;

    /**


     * <pre>


     * 准备独立的 Controller MockMvc 环境


     * 用途：每个测试使用隔离的 Publication Service Mock，验证 HTTP 适配行为。


     * </pre>


     */


    @BeforeEach
    void setUp() {
        publicationService = mock(DatasetPublicationService.class);
        mockMvc = MockMvcBuilders.standaloneSetup(
                new DatasetPublicationController(publicationService)
        ).build();
    }

    /**


     * <pre>


     * 验证发布成功响应


     * 用途：确认成功提交返回 Publication、Dataset Version 和 Pointer Revision，并委托服务层执行提交。


     * </pre>


     */


    @Test
    void shouldReturnPersistedPublicationStatusWithoutTriggeringPublish() throws Exception {
        when(publicationService.getStatus("publication-1")).thenReturn(
                new DatasetPublicationService.PublicationStatus(
                        "publication-1", "dataset-1", "PUBLISH", "version-2",
                        6, "PREPARED", 0, "PUBLISHING", 6L,
                        "version-1", "publication-previous", null,
                        LocalDateTime.parse("2026-12-11T10:00:00")
                )
        );

        mockMvc.perform(get("/internal/publications/publication-1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.publicationId").value("publication-1"))
                .andExpect(jsonPath("$.publicationStatus").value("PREPARED"))
                .andExpect(jsonPath("$.intentStatus").value("PUBLISHING"))
                .andExpect(jsonPath("$.expectedPointerRevision").value(6))
                .andExpect(jsonPath("$.currentPointerRevision").value(6))
                .andExpect(jsonPath("$.currentPublicationId").value("publication-previous"));

        verify(publicationService).getStatus("publication-1");
    }

    @Test
    void shouldExposeReadOnlyPublicationReconciliation() throws Exception {
        when(publicationService.reconcile("publication-1")).thenReturn(
                new DatasetPublicationService.PublicationReconciliation(
                        "publication-1", "dataset-1", "PUBLISH", "PREPARED", "version-2",
                        6, "PUBLISHING", "PREPARED", "COMPLETED", "PASSED",
                        2, 2L, 6L, "version-1", "publication-previous",
                        "RECOVERY_BLOCKED", "physical output verification is unavailable"
                )
        );
        mockMvc.perform(get("/internal/publications/publication-1/reconciliation"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.classification").value("RECOVERY_BLOCKED"))
                .andExpect(jsonPath("$.publicationStatus").value("PREPARED"))
                .andExpect(jsonPath("$.actualManifestMemberCount").value(2))
                .andExpect(jsonPath("$.currentPointerRevision").value(6));
        verify(publicationService).reconcile("publication-1");
    }

    @Test
    void shouldPublishAndReturnCommittedVersionAndPointerRevision() throws Exception {
        when(publicationService.publish("publication-1")).thenReturn(
                new DatasetPublicationService.PublishResult(
                        "publication-1", "dataset-1", "version-2", 7,
                        LocalDateTime.parse("2026-12-09T10:00:00")
                )
        );

        mockMvc.perform(post("/internal/publications/publication-1/publish"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.publicationId").value("publication-1"))
                .andExpect(jsonPath("$.datasetId").value("dataset-1"))
                .andExpect(jsonPath("$.datasetVersionId").value("version-2"))
                .andExpect(jsonPath("$.pointerRevision").value(7));

        verify(publicationService).publish("publication-1");
    }

    /**


     * <pre>


     * 验证 Publication 不存在时返回 404


     * 用途：确认服务层的资源不存在异常映射为稳定错误码和 HTTP 404。


     * </pre>


     */


    @Test
    void shouldReturnNotFoundForUnknownPublication() throws Exception {
        when(publicationService.publish("missing"))
                .thenThrow(new IllegalArgumentException("Publication not found"));

        mockMvc.perform(post("/internal/publications/missing/publish"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("INVALID_PUBLICATION"));
    }

    /**


     * <pre>


     * 验证 Pointer Revision 冲突返回 409


     * 用途：确认并发发布条件失效映射为 HTTP 409，而不是被当作普通请求错误。


     * </pre>


     */


    @Test
    void shouldReturnConflictWhenPointerRevisionChanged() throws Exception {
        when(publicationService.publish("publication-2"))
                .thenThrow(new DatasetPublicationService.PointerRevisionConflictException("publication-2"));

        mockMvc.perform(post("/internal/publications/publication-2/publish"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("POINTER_REVISION_CONFLICT"));
    }
}
