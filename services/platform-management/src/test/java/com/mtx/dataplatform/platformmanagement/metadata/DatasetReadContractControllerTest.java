package com.mtx.dataplatform.platformmanagement.metadata;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.DatasetReadContractIdentity;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 确保内部读取边界只委派给精确身份解析，绝不走新绑定解析。 */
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
