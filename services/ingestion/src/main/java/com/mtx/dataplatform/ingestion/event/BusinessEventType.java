package com.mtx.dataplatform.ingestion.event;

/** 首个接入切片刻意只支持最初的三类业务事件族。 */
public enum BusinessEventType {
    ORDER("ingestion.order.received"),
    PAYMENT("ingestion.payment.received"),
    REFUND("ingestion.refund.received");

    private final String eventType;

    BusinessEventType(String eventType) {
        this.eventType = eventType;
    }

    public String eventType() {
        return eventType;
    }

    public static BusinessEventType fromPath(String value) {
        if (value == null) throw new IllegalArgumentException("BUSINESS_EVENT_TYPE_INVALID");
        try {
            return valueOf(value.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("BUSINESS_EVENT_TYPE_UNSUPPORTED");
        }
    }
}
