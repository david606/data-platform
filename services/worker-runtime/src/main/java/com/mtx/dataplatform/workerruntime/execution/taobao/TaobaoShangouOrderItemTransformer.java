package com.mtx.dataplatform.workerruntime.execution.taobao;

import com.fasterxml.jackson.databind.JsonNode;
import com.mtx.dataplatform.contracts.example.DwdTaobaoShangouOrderHeaderRow;
import com.mtx.dataplatform.contracts.example.DwdTaobaoShangouOrderItemRow;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 把已发布 getOrder JSON 展开为商品明细行。
 *
 * <p>只读取 {@code groups[].items[]} 与套餐 {@code foodGroup[][]}。
 * 不展开 {@code subFoodGroupItem}，不读取退款 ODS，不保存商品名称。</p>
 */
public final class TaobaoShangouOrderItemTransformer {

    private TaobaoShangouOrderItemTransformer() {
    }

    public static List<DwdTaobaoShangouOrderItemRow> expand(
            String orderId,
            JsonNode body,
            DwdTaobaoShangouOrderHeaderRow header,
            String headerVersionId,
            String detailVersionId,
            String detailTaskId,
            String detailAttemptId,
            long detailFencingToken,
            long detailClaimGeneration,
            String detailContentDigest,
            String taskId,
            String attemptId,
            long fencingToken,
            long claimGeneration
    ) {
        if (body == null || !body.isObject()) {
            throw new TransformException("TAOBAO_DWD_ORDER_DETAIL_JSON_INVALID");
        }
        JsonNode idNode = body.get("id");
        if (idNode != null && !idNode.isNull() && idNode.isValueNode()
                && !orderId.equals(idNode.asText().trim())) {
            throw new TransformException("TAOBAO_DWD_DETAIL_ORDER_ID_MISMATCH");
        }
        JsonNode groups = body.get("groups");
        if (groups == null || groups.isNull() || !groups.isArray()) {
            throw new TransformException("TAOBAO_DWD_ITEMS_GROUPS_INVALID");
        }
        List<DwdTaobaoShangouOrderItemRow> rows = new ArrayList<>();
        Set<String> keys = new HashSet<>();
        int itemIndex = 0;
        int seq = 0;
        for (JsonNode group : groups) {
            if (group == null || !group.isObject()) {
                throw new TransformException("TAOBAO_DWD_ITEMS_GROUP_INVALID");
            }
            JsonNode items = group.get("items");
            if (items == null || items.isNull()) {
                continue;
            }
            if (!items.isArray()) {
                throw new TransformException("TAOBAO_DWD_ITEMS_INVALID");
            }
            String groupType = textOrNull(group.get("type"));
            String groupId = stringifyOrDefault(group.get("id"), "NO_GROUP");
            for (JsonNode item : items) {
                if (item == null || !item.isObject()) {
                    throw new TransformException("TAOBAO_DWD_ITEMS_INVALID");
                }
                String itemId = stringifyOrNull(item.get("id"));
                if (itemId == null) {
                    itemIndex++;
                    continue;
                }
                String skuId = stringifyOrNull(item.get("skuId"));
                String uniqueId = textOrNull(item.get("uniqueId"));
                String parentKey = uniqueId != null
                        ? uniqueId
                        : itemId + ":" + (skuId == null ? "NO_SKU" : skuId) + ":" + itemIndex;
                JsonNode foodGroup = item.get("foodGroup");
                boolean packageParent = isNonEmptyFoodGroup(foodGroup) || isFoodTypeSeven(item.get("foodType"));
                boolean packaging = groupType != null && "extra".equalsIgnoreCase(groupType);
                String itemType;
                String evidence;
                if (packaging) {
                    itemType = DwdTaobaoShangouOrderItemRow.ITEM_TYPE_PACKAGING;
                    evidence = DwdTaobaoShangouOrderItemRow.EVIDENCE_VERIFIED_CODE;
                } else if (packageParent) {
                    itemType = DwdTaobaoShangouOrderItemRow.ITEM_TYPE_PACKAGE_PARENT;
                    evidence = isNonEmptyFoodGroup(foodGroup)
                            ? DwdTaobaoShangouOrderItemRow.EVIDENCE_RAW_STORAGE_JSON
                            : DwdTaobaoShangouOrderItemRow.EVIDENCE_VERIFIED_CODE;
                } else {
                    itemType = DwdTaobaoShangouOrderItemRow.ITEM_TYPE_PRODUCT;
                    evidence = DwdTaobaoShangouOrderItemRow.EVIDENCE_VERIFIED_CODE;
                }
                seq = addRow(rows, keys, newRow(
                        taskId, attemptId, fencingToken, claimGeneration, orderId, seq, parentKey, null,
                        itemType, evidence, itemId, skuId, uniqueId, stringifyOrNull(item.get("foodType")),
                        groupType, decimalOrNull(item.get("quantity"), "quantity"),
                        decimalOrNull(item.get("price"), "price"),
                        decimalOrNull(item.get("total"), "total"),
                        userPayAmount(item), true,
                        header, headerVersionId, detailVersionId, detailTaskId, detailAttemptId,
                        detailFencingToken, detailClaimGeneration, detailContentDigest));
                if (isNonEmptyFoodGroup(foodGroup)) {
                    seq = expandChildren(
                            rows, keys, foodGroup, parentKey, groupId, groupType, orderId, seq,
                            header, headerVersionId, detailVersionId, detailTaskId, detailAttemptId,
                            detailFencingToken, detailClaimGeneration, detailContentDigest,
                            taskId, attemptId, fencingToken, claimGeneration);
                } else if (foodGroup != null && !foodGroup.isNull() && !foodGroup.isArray()) {
                    throw new TransformException("TAOBAO_DWD_ITEMS_FOOD_GROUP_INVALID");
                }
                itemIndex++;
            }
        }
        if (rows.isEmpty()) {
            throw new TransformException("TAOBAO_DWD_ITEMS_EMPTY");
        }
        return List.copyOf(rows);
    }

    private static int expandChildren(
            List<DwdTaobaoShangouOrderItemRow> rows,
            Set<String> keys,
            JsonNode foodGroup,
            String parentKey,
            String groupId,
            String groupType,
            String orderId,
            int seq,
            DwdTaobaoShangouOrderHeaderRow header,
            String headerVersionId,
            String detailVersionId,
            String detailTaskId,
            String detailAttemptId,
            long detailFencingToken,
            long detailClaimGeneration,
            String detailContentDigest,
            String taskId,
            String attemptId,
            long fencingToken,
            long claimGeneration
    ) {
        for (JsonNode childGroup : foodGroup) {
            if (childGroup == null || !childGroup.isArray()) {
                throw new TransformException("TAOBAO_DWD_ITEMS_FOOD_GROUP_INVALID");
            }
            for (JsonNode child : childGroup) {
                if (child == null || !child.isObject()) {
                    throw new TransformException("TAOBAO_DWD_ITEMS_FOOD_GROUP_INVALID");
                }
                String childId = stringifyOrNull(child.get("id"));
                if (childId == null) {
                    throw new TransformException("TAOBAO_DWD_ITEMS_CHILD_ID_MISSING");
                }
                String childSku = stringifyOrNull(child.get("skuId"));
                String childKey = parentKey + ":PACKAGE_CHILD:" + groupId + ":" + childId + ":"
                        + (childSku == null ? "NO_SKU" : childSku);
                seq = addRow(rows, keys, newRow(
                        taskId, attemptId, fencingToken, claimGeneration, orderId, seq, childKey, parentKey,
                        DwdTaobaoShangouOrderItemRow.ITEM_TYPE_PACKAGE_CHILD,
                        DwdTaobaoShangouOrderItemRow.EVIDENCE_RAW_STORAGE_JSON,
                        childId, childSku, textOrNull(child.get("uniqueId")),
                        stringifyOrNull(child.get("foodType")), groupType,
                        decimalOrNull(child.get("quantity"), "quantity"),
                        decimalOrNull(child.get("price"), "price"),
                        null, null, false,
                        header, headerVersionId, detailVersionId, detailTaskId, detailAttemptId,
                        detailFencingToken, detailClaimGeneration, detailContentDigest));
            }
        }
        return seq;
    }

    private static int addRow(
            List<DwdTaobaoShangouOrderItemRow> rows,
            Set<String> keys,
            DwdTaobaoShangouOrderItemRow row
    ) {
        if (!keys.add(row.itemLineKey())) {
            throw new TransformException("TAOBAO_DWD_ITEMS_LINE_KEY_CONFLICT");
        }
        rows.add(row);
        return row.itemSeq() + 1;
    }

    private static DwdTaobaoShangouOrderItemRow newRow(
            String taskId,
            String attemptId,
            long fencingToken,
            long claimGeneration,
            String orderId,
            int seq,
            String lineKey,
            String parentKey,
            String itemType,
            String evidence,
            String itemId,
            String skuId,
            String uniqueId,
            String foodType,
            String groupType,
            String quantity,
            String unitPrice,
            String lineAmount,
            String userPayAmount,
            boolean ownsOrderAmount,
            DwdTaobaoShangouOrderHeaderRow header,
            String headerVersionId,
            String detailVersionId,
            String detailTaskId,
            String detailAttemptId,
            long detailFencingToken,
            long detailClaimGeneration,
            String detailContentDigest
    ) {
        try {
            return new DwdTaobaoShangouOrderItemRow(
                    taskId, attemptId, fencingToken, claimGeneration, lineKey, orderId, seq, parentKey,
                    itemType, DwdTaobaoShangouOrderItemRow.ITEM_TYPE_RULE, evidence,
                    itemId, skuId, uniqueId, foodType, groupType,
                    quantity, unitPrice, lineAmount, userPayAmount, ownsOrderAmount,
                    DwdTaobaoShangouOrderItemRow.AMOUNT_UNIT,
                    DwdTaobaoShangouOrderItemRow.AMOUNT_SEMANTICS,
                    DwdTaobaoShangouOrderItemRow.AMOUNT_EVIDENCE,
                    DwdTaobaoShangouOrderItemRow.JOIN_RULE,
                    headerVersionId, header.taskId(), header.attemptId(),
                    Long.toString(header.fencingToken()), Long.toString(header.claimGeneration()),
                    header.contentDigest(),
                    detailVersionId, detailTaskId, detailAttemptId,
                    Long.toString(detailFencingToken), Long.toString(detailClaimGeneration),
                    detailContentDigest);
        } catch (IllegalArgumentException exception) {
            throw new TransformException(safeCode(exception.getMessage()), exception);
        }
    }

    private static String userPayAmount(JsonNode item) {
        JsonNode userPrice = item.get("userPrice");
        JsonNode quantity = item.get("quantity");
        if (userPrice != null && !userPrice.isNull() && quantity != null && !quantity.isNull()) {
            BigDecimal price = decimalValue(userPrice, "userPrice");
            BigDecimal qty = decimalValue(quantity, "quantity");
            try {
                return DwdTaobaoShangouOrderItemRow.normalizeDecimal(
                        price.multiply(qty).toPlainString(), "user_pay_amount");
            } catch (IllegalArgumentException exception) {
                throw new TransformException(safeCode(exception.getMessage()), exception);
            }
        }
        return decimalOrNull(item.get("total"), "total");
    }

    private static String decimalOrNull(JsonNode node, String field) {
        if (node == null || node.isNull()) {
            return null;
        }
        try {
            return DwdTaobaoShangouOrderItemRow.normalizeDecimal(decimalValue(node, field).toPlainString(), field);
        } catch (IllegalArgumentException exception) {
            throw new TransformException(safeCode(exception.getMessage()), exception);
        }
    }

    private static BigDecimal decimalValue(JsonNode node, String field) {
        if (node == null || node.isNull() || !node.isNumber()) {
            throw new TransformException("TAOBAO_DWD_ITEMS_AMOUNT_TYPE_INVALID");
        }
        try {
            BigDecimal value = new BigDecimal(node.asText());
            if (value.signum() < 0) {
                throw new TransformException("TAOBAO_DWD_ITEMS_AMOUNT_NEGATIVE");
            }
            return value;
        } catch (NumberFormatException exception) {
            throw new TransformException("TAOBAO_DWD_ITEMS_AMOUNT_TYPE_INVALID", exception);
        }
    }

    private static boolean isNonEmptyFoodGroup(JsonNode foodGroup) {
        return foodGroup != null && foodGroup.isArray() && !foodGroup.isEmpty();
    }

    private static boolean isFoodTypeSeven(JsonNode foodType) {
        return foodType != null && foodType.isIntegralNumber() && foodType.intValue() == 7;
    }

    private static String stringifyOrNull(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isNumber()) {
            return node.isIntegralNumber() ? Long.toString(node.longValue()) : node.decimalValue().toPlainString();
        }
        if (node.isTextual()) {
            String text = node.textValue().trim();
            return text.isEmpty() ? null : text;
        }
        throw new TransformException("TAOBAO_DWD_ITEMS_ID_TYPE_INVALID");
    }

    private static String stringifyOrDefault(JsonNode node, String fallback) {
        String value = stringifyOrNull(node);
        return value == null ? fallback : value;
    }

    private static String textOrNull(JsonNode node) {
        if (node == null || node.isNull() || !node.isValueNode()) {
            return null;
        }
        String text = node.asText().trim();
        return text.isEmpty() ? null : text;
    }

    private static String safeCode(String rawCode) {
        if (rawCode == null || rawCode.isBlank()) {
            return "TAOBAO_DWD_ITEMS_INVALID";
        }
        return rawCode.replace(':', '_').replaceAll("[^A-Za-z0-9_.-]", "_").toUpperCase(Locale.ROOT);
    }

    public static final class TransformException extends RuntimeException {
        public TransformException(String message) {
            super(message);
        }

        public TransformException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
