package com.mtx.dataplatform.contracts.poc;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Worker Output v2（{@code worker-output-v2}）的唯一内容契约与解码器。
 *
 * <p>Writer、Manifest、Validation 和 Reader 都必须通过本类校验内容，不得各自实现规则：</p>
 * <ul>
 *   <li>内容大小为 1..10 MiB（按原始字节）。</li>
 *   <li>先对原始字节计算 byteSize 与 contentDigest，再用 {@link CodingErrorAction#REPORT}
 *       严格解码 UTF-8；不替换非法字节，也不使用 {@code new String(bytes, UTF_8)}。</li>
 *   <li>不允许 BOM、JSON 之后的尾随内容。</li>
 *   <li>root 必须是 object；{@code rows} 必须存在且为 array，允许为空。</li>
 *   <li>每行必须是 object；{@code order_id} 必须存在、非 null、为 string 且 trim 后非空，原值不被修改。</li>
 *   <li>允许 root 和行上的未知字段；不检查重复 order_id。</li>
 * </ul>
 *
 * <p>物理列名来自 {@link PocReadModel}，本类不维护第二份字段定义。
 * 本类是单一 POC 契约的解码器，不是通用 Schema 框架。</p>
 */
public final class WorkerOutputContentContract {

    public static final int MIN_BYTES = 1;
    public static final int MAX_BYTES = 10_485_760;

    public static final String UTF8_INVALID = "WORKER_OUTPUT_UTF8_INVALID";
    public static final String JSON_INVALID = "WORKER_OUTPUT_JSON_INVALID";
    public static final String ROOT_INVALID = "WORKER_OUTPUT_ROOT_INVALID";
    public static final String ROWS_REQUIRED = "WORKER_OUTPUT_ROWS_REQUIRED";
    public static final String ROW_INVALID = "WORKER_OUTPUT_ROW_INVALID";
    public static final String ORDER_ID_MISSING = "WORKER_OUTPUT_ORDER_ID_MISSING";
    public static final String ORDER_ID_NULL = "WORKER_OUTPUT_ORDER_ID_NULL";
    public static final String ORDER_ID_TYPE_INVALID = "WORKER_OUTPUT_ORDER_ID_TYPE_INVALID";
    public static final String ORDER_ID_BLANK = "WORKER_OUTPUT_ORDER_ID_BLANK";
    public static final String SIZE_INVALID = "WORKER_OUTPUT_SIZE_INVALID";

    /** 历史 worker-output-v1 的不透明内容不能按 v2 JSON rows 解释时使用的稳定错误码。 */
    public static final String V1_CONTENT_NOT_QUERYABLE = "WORKER_OUTPUT_V1_CONTENT_NOT_QUERYABLE";

    private static final String ROWS_FIELD = "rows";
    private static final char BOM = '\uFEFF';

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private WorkerOutputContentContract() {
    }

    /** 业务行中被契约校验的物理列名，来自 {@link PocReadModel}，不在此处重复声明。 */
    public static String orderIdColumn() {
        return PocReadModel.workerOutputOrderIdColumn();
    }

    /**
     * 把调用方持有的字符串严格转成 UTF-8 字节。孤立代理项等不可编码内容返回
     * {@link #UTF8_INVALID}，不会像 {@code String.getBytes} 那样被替换为 {@code ?}。
     */
    public static byte[] utf8Bytes(String content) {
        Objects.requireNonNull(content, "content");
        try {
            ByteBuffer encoded = StandardCharsets.UTF_8.newEncoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .encode(CharBuffer.wrap(content));
            byte[] bytes = new byte[encoded.remaining()];
            encoded.get(bytes);
            return bytes;
        } catch (CharacterCodingException exception) {
            throw new WorkerOutputContentException(UTF8_INVALID, exception);
        }
    }

    /** 严格编码字符串后按本契约解码。 */
    public static Decoded decode(String content) {
        return decode(utf8Bytes(content));
    }

    /**
     * 按 Worker Output v2 契约校验并解码原始内容字节。
     *
     * @throws WorkerOutputContentException 内容违反契约；{@link WorkerOutputContentException#code()} 稳定且确定
     */
    public static Decoded decode(byte[] bytes) {
        Objects.requireNonNull(bytes, "bytes");
        if (bytes.length < MIN_BYTES || bytes.length > MAX_BYTES) {
            throw new WorkerOutputContentException(SIZE_INVALID);
        }

        // 摘要和大小针对原始字节，绝不针对解码、替换或重新序列化之后的文本。
        long byteSize = bytes.length;
        String contentDigest = sha256Hex(bytes);

        String text = strictUtf8(bytes);
        if (!text.isEmpty() && text.charAt(0) == BOM) {
            throw new WorkerOutputContentException(JSON_INVALID);
        }

        final JsonNode root;
        try {
            // 解析已严格解码的文本而不是字节，避免 Jackson 在字节输入上静默跳过 UTF-8 BOM。
            root = MAPPER.readTree(text);
        } catch (IOException exception) {
            throw new WorkerOutputContentException(JSON_INVALID, exception);
        }
        if (root == null || root.isMissingNode()) {
            throw new WorkerOutputContentException(JSON_INVALID);
        }
        if (!root.isObject()) {
            throw new WorkerOutputContentException(ROOT_INVALID);
        }
        JsonNode rowsNode = root.get(ROWS_FIELD);
        if (rowsNode == null || !rowsNode.isArray()) {
            throw new WorkerOutputContentException(ROWS_REQUIRED);
        }

        String orderIdColumn = orderIdColumn();
        for (JsonNode row : rowsNode) {
            if (!row.isObject()) {
                throw new WorkerOutputContentException(ROW_INVALID);
            }
            JsonNode orderId = row.get(orderIdColumn);
            if (orderId == null) {
                throw new WorkerOutputContentException(ORDER_ID_MISSING);
            }
            if (orderId.isNull()) {
                throw new WorkerOutputContentException(ORDER_ID_NULL);
            }
            if (!orderId.isTextual()) {
                throw new WorkerOutputContentException(ORDER_ID_TYPE_INVALID);
            }
            if (orderId.textValue().trim().isEmpty()) {
                throw new WorkerOutputContentException(ORDER_ID_BLANK);
            }
        }

        List<Map<String, Object>> rows = List.copyOf(MAPPER.convertValue(
                rowsNode, new TypeReference<List<Map<String, Object>>>() { }));
        return new Decoded(byteSize, contentDigest, rows);
    }

    /** 严格 UTF-8 解码；任何 malformed/unmappable 输入都报告而不是替换。 */
    private static String strictUtf8(byte[] bytes) {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException exception) {
            throw new WorkerOutputContentException(UTF8_INVALID, exception);
        }
    }

    static String sha256Hex(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is not available in this Java runtime", exception);
        }
    }

    /**
     * 通过契约校验后的内容事实。{@code rowCount} 恒等于 rows 数组长度。
     */
    public record Decoded(long byteSize, String contentDigest, List<Map<String, Object>> rows) {
        public Decoded {
            Objects.requireNonNull(contentDigest, "contentDigest");
            rows = List.copyOf(Objects.requireNonNull(rows, "rows"));
        }

        public long rowCount() {
            return rows.size();
        }
    }

    /** 内容违反 Worker Output v2 契约。属于确定性失败，重试同一内容结果不变。 */
    public static final class WorkerOutputContentException extends IllegalArgumentException {
        private final String code;

        WorkerOutputContentException(String code) {
            super(code);
            this.code = code;
        }

        WorkerOutputContentException(String code, Throwable cause) {
            super(code, cause);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }
}
