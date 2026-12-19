package com.mtx.dataplatform.contracts.poc;

import com.mtx.dataplatform.contracts.poc.WorkerOutputContentContract.WorkerOutputContentException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WorkerOutputContentContractTest {

    private static byte[] utf8(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static String codeOf(byte[] content) {
        return org.assertj.core.api.Assertions.catchThrowableOfType(
                WorkerOutputContentException.class,
                () -> WorkerOutputContentContract.decode(content)).code();
    }

    @Test
    void acceptsValidRowsAndReportsRawByteFactsAndRowCount() {
        byte[] content = utf8("{\"rows\":[{\"order_id\":\"ORDER-POC-001\"},{\"order_id\":\"ORDER-POC-002\"}]}");

        var decoded = WorkerOutputContentContract.decode(content);

        assertThat(decoded.rowCount()).isEqualTo(2);
        assertThat(decoded.byteSize()).isEqualTo(content.length);
        assertThat(decoded.contentDigest()).isEqualTo(
                java.util.HexFormat.of().formatHex(sha256(content)));
        assertThat(decoded.rows()).extracting(row -> row.get("order_id"))
                .containsExactly("ORDER-POC-001", "ORDER-POC-002");
    }

    @Test
    void acceptsEmptyRows() {
        var decoded = WorkerOutputContentContract.decode(utf8("{\"rows\":[]}"));
        assertThat(decoded.rowCount()).isZero();
        assertThat(decoded.rows()).isEmpty();
    }

    @Test
    void acceptsUnknownRootAndRowFieldsAndKeepsOrderIdUntouched() {
        var decoded = WorkerOutputContentContract.decode(utf8(
                "{\"output_type\":\"X\",\"meta\":{\"a\":1},\"rows\":[{\"order_id\":\" padded \",\"extra\":[1,2]}]}"));
        assertThat(decoded.rows().getFirst()).containsEntry("order_id", " padded ").containsKey("extra");
    }

    @Test
    void doesNotCheckDuplicateOrderIdsAcrossRows() {
        assertThat(WorkerOutputContentContract.decode(utf8(
                "{\"rows\":[{\"order_id\":\"A\"},{\"order_id\":\"A\"}]}")).rowCount()).isEqualTo(2);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '#', value = {
            "'not json'#WORKER_OUTPUT_JSON_INVALID",
            "'   '#WORKER_OUTPUT_JSON_INVALID",
            "'{\"rows\":[]} trailing'#WORKER_OUTPUT_JSON_INVALID",
            "'{\"rows\":[]}{\"rows\":[]}'#WORKER_OUTPUT_JSON_INVALID",
            "'[]'#WORKER_OUTPUT_ROOT_INVALID",
            "'\"mock-executor-output\"'#WORKER_OUTPUT_ROOT_INVALID",
            "'null'#WORKER_OUTPUT_ROOT_INVALID",
            "'{}'#WORKER_OUTPUT_ROWS_REQUIRED",
            "'{\"rows\":null}'#WORKER_OUTPUT_ROWS_REQUIRED",
            "'{\"rows\":{}}'#WORKER_OUTPUT_ROWS_REQUIRED",
            "'{\"rows\":\"x\"}'#WORKER_OUTPUT_ROWS_REQUIRED",
            "'{\"rows\":[null]}'#WORKER_OUTPUT_ROW_INVALID",
            "'{\"rows\":[1]}'#WORKER_OUTPUT_ROW_INVALID",
            "'{\"rows\":[[]]}'#WORKER_OUTPUT_ROW_INVALID",
            "'{\"rows\":[{}]}'#WORKER_OUTPUT_ORDER_ID_MISSING",
            "'{\"rows\":[{\"other\":\"x\"}]}'#WORKER_OUTPUT_ORDER_ID_MISSING",
            "'{\"rows\":[{\"order_id\":null}]}'#WORKER_OUTPUT_ORDER_ID_NULL",
            "'{\"rows\":[{\"order_id\":1}]}'#WORKER_OUTPUT_ORDER_ID_TYPE_INVALID",
            "'{\"rows\":[{\"order_id\":true}]}'#WORKER_OUTPUT_ORDER_ID_TYPE_INVALID",
            "'{\"rows\":[{\"order_id\":[\"A\"]}]}'#WORKER_OUTPUT_ORDER_ID_TYPE_INVALID",
            "'{\"rows\":[{\"order_id\":{}}]}'#WORKER_OUTPUT_ORDER_ID_TYPE_INVALID",
            "'{\"rows\":[{\"order_id\":\"\"}]}'#WORKER_OUTPUT_ORDER_ID_BLANK",
            "'{\"rows\":[{\"order_id\":\"  \\t\\n \"}]}'#WORKER_OUTPUT_ORDER_ID_BLANK",
    })
    void rejectsContentThatViolatesTheContractWithStableCodes(String json, String expectedCode) {
        assertThat(codeOf(utf8(json))).isEqualTo(expectedCode);
    }

    @Test
    void reportsTheFirstInvalidRowEvenWhenEarlierRowsAreValid() {
        assertThat(codeOf(utf8("{\"rows\":[{\"order_id\":\"A\"},{\"order_id\":\"\"}]}")))
                .isEqualTo(WorkerOutputContentContract.ORDER_ID_BLANK);
    }

    @Test
    void rejectsOpaqueLegacyContent() {
        assertThat(codeOf(utf8("mock-executor-output"))).isEqualTo(WorkerOutputContentContract.JSON_INVALID);
    }

    @Test
    void rejectsEmptyAndOversizedContentBySize() {
        assertThat(codeOf(new byte[0])).isEqualTo(WorkerOutputContentContract.SIZE_INVALID);

        byte[] atLimit = padded(WorkerOutputContentContract.MAX_BYTES);
        assertThat(WorkerOutputContentContract.decode(atLimit).byteSize())
                .isEqualTo(WorkerOutputContentContract.MAX_BYTES);

        byte[] overLimit = padded(WorkerOutputContentContract.MAX_BYTES + 1);
        assertThat(codeOf(overLimit)).isEqualTo(WorkerOutputContentContract.SIZE_INVALID);
    }

    @Test
    void rejectsInvalidUtf8WithoutReplacingBytes() {
        byte[] prefix = utf8("{\"rows\":[{\"order_id\":\"");
        byte[] suffix = utf8("\"}]}");
        for (byte[] invalid : new byte[][]{
                {(byte) 0xC3, (byte) 0x28},           // bad continuation
                {(byte) 0xFF},                         // never valid
                {(byte) 0xE2, (byte) 0x82},            // truncated 3-byte sequence
                {(byte) 0xC0, (byte) 0xAF},            // overlong
                {(byte) 0xED, (byte) 0xA0, (byte) 0x80} // encoded surrogate
        }) {
            byte[] content = concat(prefix, invalid, suffix);
            assertThat(codeOf(content)).isEqualTo(WorkerOutputContentContract.UTF8_INVALID);
        }
    }

    @Test
    void rejectsBomBeforeJson() {
        byte[] bom = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};
        byte[] content = concat(bom, utf8("{\"rows\":[]}"));
        assertThat(codeOf(content)).isEqualTo(WorkerOutputContentContract.JSON_INVALID);
        assertThat(codeOf(utf8("\uFEFF{\"rows\":[]}"))).isEqualTo(WorkerOutputContentContract.JSON_INVALID);
    }

    @Test
    void acceptsValidMultiByteUtf8() {
        var decoded = WorkerOutputContentContract.decode(utf8("{\"rows\":[{\"order_id\":\"订单-😀\"}]}"));
        assertThat(decoded.rows().getFirst()).containsEntry("order_id", "订单-😀");
    }

    @Test
    void stringEncodingIsStrictAndRejectsLoneSurrogates() {
        assertThat(WorkerOutputContentContract.utf8Bytes("{\"rows\":[]}")).isEqualTo(utf8("{\"rows\":[]}"));
        assertThatThrownBy(() -> WorkerOutputContentContract.utf8Bytes("{\"rows\":[\"\uD800\"]}"))
                .isInstanceOfSatisfying(WorkerOutputContentException.class,
                        exception -> assertThat(exception.code()).isEqualTo("WORKER_OUTPUT_UTF8_INVALID"));
        assertThatThrownBy(() -> WorkerOutputContentContract.decode("{\"rows\":[{\"order_id\":\"\uDC00\"}]}"))
                .isInstanceOfSatisfying(WorkerOutputContentException.class,
                        exception -> assertThat(exception.code()).isEqualTo("WORKER_OUTPUT_UTF8_INVALID"));
    }

    @Test
    void orderIdColumnComesFromTheV2ContractMapping() {
        assertThat(WorkerOutputContentContract.orderIdColumn()).isEqualTo(
                PocReadModel.datasetReadContractV2().logicalObjects().getFirst()
                        .physicalMapping().fieldColumns().get("field.order-id"));
    }

    private static byte[] padded(int totalBytes) {
        byte[] head = utf8("{\"rows\":[],\"pad\":\"");
        byte[] tail = utf8("\"}");
        byte[] content = new byte[totalBytes];
        Arrays.fill(content, (byte) 'x');
        System.arraycopy(head, 0, content, 0, head.length);
        System.arraycopy(tail, 0, content, totalBytes - tail.length, tail.length);
        return content;
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            out.writeBytes(part);
        }
        return out.toByteArray();
    }

    private static byte[] sha256(byte[] bytes) {
        try {
            return java.security.MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
