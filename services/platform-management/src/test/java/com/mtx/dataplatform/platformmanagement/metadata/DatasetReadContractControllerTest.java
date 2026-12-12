package com.mtx.dataplatform.platformmanagement.metadata;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.DatasetReadContractIdentity;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Ensures the internal read boundary delegates only to exact identity resolution, never new-binding resolution. */
class DatasetReadContractControllerTest {

    @Test
    void shouldResolveTheCompleteIdentityIncludingDigest() {
        DatasetReadContractRegistryService registry = mock(DatasetReadContractRegistryService.class);
        DatasetReadContractController controller = new DatasetReadContractController(registry);
        DatasetReadContractIdentity identity = new DatasetReadContractIdentity(
                "orders", "orders-read", "v1", "schema-v1",
                "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        );
        DatasetReadContract expected = mock(DatasetReadContract.class);
        when(registry.resolveExact(identity)).thenReturn(expected);

        DatasetReadContract actual = controller.resolveExact(
                identity.datasetId(), identity.contractId(), identity.contractVersion(),
                identity.schemaVersion(), identity.contractDigest()
        );

        assertThat(actual).isSameAs(expected);
        verify(registry).resolveExact(identity);
    }
}
