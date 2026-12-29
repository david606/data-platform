package com.mtx.dataplatform.ingestion.source.taobao;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 验证 217 映射结果能被下游 Executor 读取，且不写入签名值。
 */
class TaobaoEventMapperTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private final TaobaoCallbackParser parser = new TaobaoCallbackParser(JSON);
    private final TaobaoEventMapper mapper = new TaobaoEventMapper(JSON);

    @Test
    @DisplayName("SYNTHETIC_TEST: 映射输出根层 order_id，并保留 message 原文与二次解析对象")
    void mapsVerifiedFieldsWithoutSignature() throws Exception {
        var parsed = parser.parse(TaobaoCallbackParserTest.unsigned217()
                .getBytes(StandardCharsets.UTF_8));
        var mapped = mapper.map(
                parsed, parsed.sourceEventId(), parsed.occurredAt(),
                TaobaoSignatureVerifier.Outcome.VERIFIED);

        assertThat(mapped.path("notifyType").asText()).isEqualTo("217");
        assertThat(mapped.path("order_id").asText()).isEqualTo("8097180360010136914");
        assertThat(mapped.path("signatureStatus").asText()).isEqualTo("VERIFIED");
        assertThat(mapped.path("fields").path("appId").asText()).isEqualTo("10001");
        assertThat(mapped.path("fields").path("requestId").asText()).isEqualTo("third-217");
        assertThat(mapped.path("fields").path("message").asText()).contains("\"id\"");
        assertThat(mapped.path("structured").path("message").path("id").asText())
                .isEqualTo("8097180360010136914");
        assertThat(mapped.has("signature")).isFalse();
        assertThat(JSON.writeValueAsString(mapped)).doesNotContain("synthetic-secret");
    }

    @Test
    @DisplayName("217 派生查询任务载荷只包含 getOrder 所需字段")
    void mapsIndependentQueryTask() throws Exception {
        var parsed = parser.parse(TaobaoCallbackParserTest.unsigned217()
                .getBytes(StandardCharsets.UTF_8));
        var mapped = mapper.mapQueryTask(parsed, parsed.sourceEventId());
        assertThat(mapped.path("queryAction").asText()).isEqualTo("getOrder");
        assertThat(mapped.path("notifyType").asText()).isEqualTo("217");
        assertThat(mapped.path("order_id").asText()).isEqualTo("8097180360010136914");
        assertThat(mapped.path("sourceEventId").asText()).isEqualTo(parsed.sourceEventId());
        assertThat(mapped.has("structured")).isFalse();
    }

    @Test
    @DisplayName("退款查询任务载荷使用 queryRefundFoodInfos 与 217 锚点")
    void mapsIndependentRefundFoodQueryTask() throws Exception {
        var parsed = parser.parse(TaobaoCallbackParserTest.unsignedRefund(35)
                .getBytes(StandardCharsets.UTF_8));
        var mapped = mapper.mapRefundFoodQueryTask(
                parsed, parsed.sourceEventId(), "8097180360010136914:217:1000");
        assertThat(mapped.path("queryAction").asText()).isEqualTo("queryRefundFoodInfos");
        assertThat(mapped.path("notifyType").asText()).isEqualTo("35");
        assertThat(mapped.path("order_id").asText()).isEqualTo("8097180360010136914");
        assertThat(mapped.path("orderAnchorSourceEventId").asText())
                .isEqualTo("8097180360010136914:217:1000");
        assertThat(mapped.has("structured")).isFalse();
    }
}
