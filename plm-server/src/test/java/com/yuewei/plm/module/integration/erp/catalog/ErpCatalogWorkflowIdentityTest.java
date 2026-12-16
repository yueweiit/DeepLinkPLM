package com.yuewei.plm.module.integration.erp.catalog;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuewei.plm.common.util.ProductBusinessCodeGenerator;
import com.yuewei.plm.module.moldapplication.DingTalkExternalSyncCoordinator;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class ErpCatalogWorkflowIdentityTest {
    private final ObjectMapper json = new ObjectMapper();
    private final ErpCatalogWorkflow workflow = new ErpCatalogWorkflow(
            mock(ErpCatalogSources.class), mock(ErpCatalogStore.class), mock(ErpCatalogClient.class),
            mock(DingTalkExternalSyncCoordinator.class), json, new ProductBusinessCodeGenerator());

    @Test
    void finishedAndSemiFinishedClaimsUseTheConnectorIdentityShape() throws Exception {
        var connectorIdentity = json.readTree("""
                {"itemCode":"NBA4030018501","kind":"finished","productSpecificCode":"BA",
                 "operationCode":"4030","phoneModelCode":"0185","colorCode":"01"}
                """);

        assertThat(workflow.externalItemIdentity("finished", "NBA4030018501")).isEqualTo(connectorIdentity);
        assertThat(workflow.externalItemIdentity("semi_finished", "NBA1020018501"))
                .isEqualTo(json.readTree("""
                        {"itemCode":"NBA1020018501","kind":"semi_finished","productSpecificCode":"BA",
                         "operationCode":"1020","phoneModelCode":"0185","colorCode":"01"}
                        """));
    }

    @Test
    void moldClaimsUseTheConnectorIdentityShapeForLegacyAndV2Codes() throws Exception {
        for (String code : new String[]{"MBA100185", "MBA10J0185"}) {
            var connectorIdentity = json.createObjectNode().put("itemCode", code).put("kind", "mold")
                    .put("productSpecificCode", "BA").put("operationCode", "")
                    .put("phoneModelCode", "0185").put("colorCode", "");
            assertThat(workflow.externalItemIdentity("mold", code)).isEqualTo(connectorIdentity);
        }
    }
}
