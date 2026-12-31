package com.mtx.dataplatform.taskcontrol.publication;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MeituanDwdPublicationClientTimeoutTest {

    @Test
    void connectTimeoutDoesNotWaitIndefinitely() {
        MeituanDwdPublicationClient client = new MeituanDwdPublicationClient(
                "http://192.0.2.1:8083", Duration.ofMillis(200), Duration.ofMillis(200));
        MeituanDwdPublicationTrigger.Candidate candidate = new MeituanDwdPublicationTrigger.Candidate(
                "t", "a", 1L, "e", "p", "v1",
                "ods-row://ods_meituan_order/t/a/1/1", "c".repeat(64));
        long started = System.nanoTime();
        assertThatThrownBy(() -> client.publish(candidate)).isInstanceOf(RuntimeException.class);
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(3));
    }
}
