package com.mtx.dataplatform.platformmanagement.publication.manifest;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * <pre>
 * Output Manifest V1 解析器单元测试
 * 用途：验证正文结构、字段边界、执行身份、成员唯一性和物理定位策略的失败关闭行为。
 * 1. 测试使用显式策略桩，不提供生产默认定位符协议。
 * 2. 覆盖重复 JSON 字段和重复 objectKey，避免解析歧义及成员覆盖。
 * 3. 验证解析器只返回语义模型，不改变输入原始字节。
 * </pre>
 */
class OutputManifestParserTest {

    private static final OutputManifestParser.ExpectedIdentity IDENTITY =
            new OutputManifestParser.ExpectedIdentity("task-1", "attempt-1", 7);
    private static final OutputManifestParser.ExpectedIdentity CLAIM_IDENTITY =
            new OutputManifestParser.ExpectedIdentity("task-1", "attempt-1", 7, 3L);

    private static final String VALID_MANIFEST = """
            {
              "manifestId": "manifest-1",
              "manifestVersion": "1",
              "taskId": "task-1",
              "attemptId": "attempt-1",
              "fencingToken": 7,
              "members": [
                {
                  "objectKey": "orders",
                  "logicalObjectId": "orders-table",
                  "objectKind": "TABLE",
                  "physicalLocator": "teststore://task-1/attempt-1/7/orders",
                  "physicalObjectVersion": "version-1",
                  "schemaDigest": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                  "contentDigest": "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
                  "rowCount": 12,
                  "byteSize": 4096
                }
              ]
            }
            """;

    private final OutputManifestParser parser = new OutputManifestParser(
            (locator, taskId, attemptId, fencingToken, claimGeneration) -> {
                String prefix = "teststore://" + taskId + "/" + attemptId + "/" + fencingToken + "/";
                String expectedPrefix = claimGeneration == null ? prefix : prefix + claimGeneration + "/";
                return locator.startsWith(expectedPrefix);
            }
    );

    @Test
    void shouldParseManifestV1AndPreserveOptionalMemberEvidence() {
        byte[] raw = VALID_MANIFEST.getBytes(StandardCharsets.UTF_8);

        OutputManifest manifest = parser.parse(raw, IDENTITY);

        assertThat(manifest.manifestId()).isEqualTo("manifest-1");
        assertThat(manifest.manifestVersion()).isEqualTo("1");
        assertThat(manifest.taskId()).isEqualTo("task-1");
        assertThat(manifest.attemptId()).isEqualTo("attempt-1");
        assertThat(manifest.fencingToken()).isEqualTo(7);
        assertThat(manifest.claimGeneration()).isNull();
        assertThat(manifest.members()).hasSize(1);
        assertThat(manifest.members().getFirst().objectKind()).isEqualTo(OutputManifest.ObjectKind.TABLE);
        assertThat(manifest.members().getFirst().schemaDigest())
                .isEqualTo("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa");
        assertThat(manifest.members().getFirst().rowCount()).isEqualTo(12L);
        assertThat(manifest.members().getFirst().byteSize()).isEqualTo(4096L);
        assertThat(new String(raw, StandardCharsets.UTF_8)).isEqualTo(VALID_MANIFEST);
    }

    @Test
    void shouldParseManifestV2WithExplicitStorageRoute() {
        String v2 = VALID_MANIFEST
                .replace("\"manifestVersion\": \"1\"", "\"manifestVersion\": \"2\"")
                .replace("\"physicalLocator\": \"teststore://task-1/attempt-1/7/orders\",",
                        "\"physicalLocator\": \"teststore://task-1/attempt-1/7/orders\",\n"
                                + "  \"storageEngine\": \"DORIS\",\n"
                                + "  \"storageProfileId\": \"doris-poc\",");
        OutputManifest.Member member = parser.parse(v2.getBytes(StandardCharsets.UTF_8), IDENTITY)
                .members().getFirst();
        assertThat(member.storageEngine()).isEqualTo("DORIS");
        assertThat(member.storageProfileId()).isEqualTo("doris-poc");
    }

    @Test
    void shouldParseClaimGenerationAndRequireMatchingPhysicalNamespace() {
        String claimManifest = VALID_MANIFEST
                .replace("\"fencingToken\": 7,", "\"fencingToken\": 7,\n  \"claimGeneration\": 3,")
                .replace("teststore://task-1/attempt-1/7/orders",
                        "teststore://task-1/attempt-1/7/3/orders");

        OutputManifest manifest = parser.parse(
                claimManifest.getBytes(StandardCharsets.UTF_8), CLAIM_IDENTITY
        );

        assertThat(manifest.claimGeneration()).isEqualTo(3L);
    }

    @Test
    void shouldRejectClaimGenerationThatDoesNotMatchPhysicalNamespace() {
        String wrongGeneration = VALID_MANIFEST
                .replace("\"fencingToken\": 7,", "\"fencingToken\": 7,\n  \"claimGeneration\": 3,")
                .replace("teststore://task-1/attempt-1/7/orders",
                        "teststore://task-1/attempt-1/7/4/orders");

        assertThatThrownBy(() -> parser.parse(
                wrongGeneration.getBytes(StandardCharsets.UTF_8), CLAIM_IDENTITY
        )).isInstanceOf(OutputManifestParser.OutputManifestParseException.class)
                .hasMessageContaining("physicalLocator is not allowed");
    }

    @Test
    void shouldRequireManifestClaimGenerationToMatchTheResolvedReferenceIdentity() {
        assertThatThrownBy(() -> parser.parse(
                VALID_MANIFEST.getBytes(StandardCharsets.UTF_8), CLAIM_IDENTITY
        )).isInstanceOf(OutputManifestParser.OutputManifestIdentityMismatchException.class);

        String differentGeneration = VALID_MANIFEST
                .replace("\"fencingToken\": 7,", "\"fencingToken\": 7,\n  \"claimGeneration\": 4,")
                .replace("teststore://task-1/attempt-1/7/orders",
                        "teststore://task-1/attempt-1/7/4/orders");
        assertThatThrownBy(() -> parser.parse(
                differentGeneration.getBytes(StandardCharsets.UTF_8), CLAIM_IDENTITY
        )).isInstanceOf(OutputManifestParser.OutputManifestIdentityMismatchException.class);
    }

    @Test
    void shouldRejectInvalidClaimGenerationValues() {
        for (String value : new String[]{"0", "-1", "\"3\"", "1.5", "9223372036854775808"}) {
            String invalid = VALID_MANIFEST.replace(
                    "\"fencingToken\": 7,", "\"fencingToken\": 7,\n  \"claimGeneration\": " + value + ","
            );
            assertThatThrownBy(() -> parser.parse(
                    invalid.getBytes(StandardCharsets.UTF_8), IDENTITY
            )).isInstanceOf(OutputManifestParser.OutputManifestParseException.class)
                    .hasMessageContaining("claimGeneration");
        }
    }

    @Test
    void acceptsTaskAndAttemptIdentitiesThrough128Characters() {
        assertThat(parseIdentity("t".repeat(64), "attempt-1").taskId()).hasSize(64);
        assertThat(parseIdentity("t".repeat(128), "attempt-1").taskId()).hasSize(128);
        assertThat(parseIdentity("task-1", "a".repeat(64)).attemptId()).hasSize(64);
        assertThat(parseIdentity("task-1", "a".repeat(128)).attemptId()).hasSize(128);
    }

    @Test
    void rejectsTaskAndAttemptIdentitiesBeyond128CharactersOrOtherwiseIllegal() {
        assertThatThrownBy(() -> parseIdentity("t".repeat(129), "attempt-1"))
                .isInstanceOf(OutputManifestParser.OutputManifestParseException.class)
                .hasMessageContaining("taskId exceeds maximum length");
        assertThatThrownBy(() -> parseIdentity("task-1", "a".repeat(129)))
                .isInstanceOf(OutputManifestParser.OutputManifestParseException.class)
                .hasMessageContaining("attemptId exceeds maximum length");
        assertThatThrownBy(() -> parseReplacing("\"taskId\": \"task-1\"", "\"taskId\": \"\""))
                .isInstanceOf(OutputManifestParser.OutputManifestParseException.class)
                .hasMessageContaining("taskId must not be blank");
        assertThatThrownBy(() -> parseReplacing("\"attemptId\": \"attempt-1\"", "\"attemptId\": \" \""))
                .isInstanceOf(OutputManifestParser.OutputManifestParseException.class)
                .hasMessageContaining("attemptId must not be blank");
        assertThatThrownBy(() -> parseReplacing("\"taskId\": \"task-1\"", "\"taskId\": \"任务\""))
                .isInstanceOf(OutputManifestParser.OutputManifestParseException.class)
                .hasMessageContaining("taskId must contain ASCII");
    }

    private OutputManifest parseReplacing(String target, String replacement) {
        return parser.parse(
                VALID_MANIFEST.replace(target, replacement).getBytes(StandardCharsets.UTF_8),
                new OutputManifestParser.ExpectedIdentity("task-1", "attempt-1", 7)
        );
    }

    private OutputManifest parseIdentity(String taskId, String attemptId) {
        String manifest = VALID_MANIFEST
                .replace("\"taskId\": \"task-1\"", "\"taskId\": \"" + taskId + "\"")
                .replace("\"attemptId\": \"attempt-1\"", "\"attemptId\": \"" + attemptId + "\"")
                .replace("teststore://task-1/attempt-1/7/orders",
                        "teststore://" + taskId + "/" + attemptId + "/7/orders");
        return parser.parse(
                manifest.getBytes(StandardCharsets.UTF_8),
                new OutputManifestParser.ExpectedIdentity(taskId, attemptId, 7)
        );
    }

    @Test
    void shouldRejectUnsupportedManifestVersion() {
        String unsupportedVersion = VALID_MANIFEST.replace(
                "\"manifestVersion\": \"1\"", "\"manifestVersion\": \"3\""
        );
        assertThatThrownBy(() -> parser.parse(
                unsupportedVersion.getBytes(StandardCharsets.UTF_8), IDENTITY
        )).isInstanceOf(OutputManifestParser.OutputManifestParseException.class)
                .hasMessageContaining("Unsupported manifestVersion");
    }

    @Test
    void shouldAcceptAllV1ObjectKinds() {
        for (String objectKind : new String[]{"TABLE", "PARTITION", "OBJECT"}) {
            OutputManifest manifest = parser.parse(
                    VALID_MANIFEST.replace("\"TABLE\"", "\"" + objectKind + "\"")
                            .getBytes(StandardCharsets.UTF_8),
                    IDENTITY
            );
            assertThat(manifest.members().getFirst().objectKind().name()).isEqualTo(objectKind);
        }
    }

    @Test
    void shouldRejectUnsupportedObjectKind() {
        assertThatThrownBy(() -> parser.parse(
                VALID_MANIFEST.replace("\"TABLE\"", "\"DORIS_TABLE\"")
                        .getBytes(StandardCharsets.UTF_8),
                IDENTITY
        )).isInstanceOf(OutputManifestParser.OutputManifestParseException.class)
                .hasMessageContaining("Unsupported objectKind");
    }

    @Test
    void shouldRejectManifestExecutionIdentityMismatch() {
        OutputManifestParser.ExpectedIdentity otherAttempt =
                new OutputManifestParser.ExpectedIdentity("task-1", "attempt-2", 7);

        assertThatThrownBy(() -> parser.parse(
                VALID_MANIFEST.getBytes(StandardCharsets.UTF_8), otherAttempt
        )).isInstanceOf(OutputManifestParser.OutputManifestIdentityMismatchException.class);
    }

    @Test
    void shouldRejectDuplicateObjectKeys() {
        String duplicateMembers = VALID_MANIFEST.replace(
                "\"members\": [",
                "\"members\": ["
                        + """
                          {
                            "objectKey": "orders",
                            "logicalObjectId": "orders-table-2",
                            "objectKind": "OBJECT",
                            "physicalLocator": "teststore://task-1/attempt-1/7/orders-copy",
                            "physicalObjectVersion": "version-2",
                            "schemaDigest": "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc"
                          },
                        """
        );

        assertThatThrownBy(() -> parser.parse(
                duplicateMembers.getBytes(StandardCharsets.UTF_8), IDENTITY
        )).isInstanceOf(OutputManifestParser.OutputManifestParseException.class)
                .hasMessageContaining("Duplicate objectKey");
    }

    @Test
    void shouldRejectDuplicateJsonProperties() {
        String duplicateIdentity = VALID_MANIFEST.replace(
                "\"manifestId\": \"manifest-1\",",
                "\"manifestId\": \"manifest-1\", \"manifestId\": \"manifest-2\","
        );

        assertThatThrownBy(() -> parser.parse(
                duplicateIdentity.getBytes(StandardCharsets.UTF_8), IDENTITY
        )).isInstanceOf(OutputManifestParser.OutputManifestParseException.class)
                .hasMessageContaining("valid UTF-8 JSON");
    }

    @Test
    void shouldRejectInvalidDigestAndNegativeCounts() {
        String invalidDigest = VALID_MANIFEST.replace(
                "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                "not-a-digest"
        );
        assertThatThrownBy(() -> parser.parse(
                invalidDigest.getBytes(StandardCharsets.UTF_8), IDENTITY
        )).isInstanceOf(OutputManifestParser.OutputManifestParseException.class)
                .hasMessageContaining("SHA-256");

        String negativeCount = VALID_MANIFEST.replace("\"rowCount\": 12", "\"rowCount\": -1");
        assertThatThrownBy(() -> parser.parse(
                negativeCount.getBytes(StandardCharsets.UTF_8), IDENTITY
        )).isInstanceOf(OutputManifestParser.OutputManifestParseException.class)
                .hasMessageContaining("rowCount");
    }

    @Test
    void shouldRejectLocatorOutsideAttemptNamespace() {
        String outsideNamespace = VALID_MANIFEST.replace(
                "teststore://task-1/attempt-1/7/orders",
                "https://untrusted.example/orders"
        );

        assertThatThrownBy(() -> parser.parse(
                outsideNamespace.getBytes(StandardCharsets.UTF_8), IDENTITY
        )).isInstanceOf(OutputManifestParser.OutputManifestParseException.class)
                .hasMessageContaining("physicalLocator is not allowed");
    }

    @Test
    void shouldRejectEmptyMembersAndMalformedUtf8() {
        String emptyMembers = VALID_MANIFEST.replace(
                VALID_MANIFEST.substring(VALID_MANIFEST.indexOf("\"members\"")),
                "\"members\": []\n}"
        );
        assertThatThrownBy(() -> parser.parse(
                emptyMembers.getBytes(StandardCharsets.UTF_8), IDENTITY
        )).isInstanceOf(OutputManifestParser.OutputManifestParseException.class)
                .hasMessageContaining("non-empty array");

        assertThatThrownBy(() -> parser.parse(new byte[]{(byte) 0xC3, (byte) 0x28}, IDENTITY))
                .isInstanceOf(OutputManifestParser.OutputManifestParseException.class)
                .hasMessageContaining("UTF-8 JSON");
    }

    @Test
    void shouldRequireExplicitPhysicalLocatorPolicy() {
        assertThatThrownBy(() -> new OutputManifestParser(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("must be configured");
    }
}
