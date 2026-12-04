package com.mtx.dataplatform.contracts;

/** Public, transport-neutral API error representation. */
public record ApiError(String code, String message, String correlationId) {
}
