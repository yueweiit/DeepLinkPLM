package com.yuewei.plm.module.moldapplication;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.yuewei.plm.common.exception.BusinessException;
import com.yuewei.plm.module.integration.crm.catalog.DingTalkCrmSkuDelivery;
import com.yuewei.plm.module.integration.erp.catalog.DingTalkProductCodeCatalog;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;

class MoldApplicationConnectorControllerTest {
    @Test
    void externalCrmSkuReconciliationPassesTheExplicitReceiptOption() {
        var properties=new MoldApplicationProperties();
        properties.setConnectorToken("connector-test-token");
        properties.setCentralCodeEnabled(true);
        var controller=new MoldApplicationConnectorController(properties,
                mock(MoldApplicationCodes.class),mock(MoldApplicationService.class));
        var crm=mock(DingTalkCrmSkuDelivery.class);
        ReflectionTestUtils.setField(controller,"crmSkuDelivery",crm);
        var body=new MoldApplicationConnectorController.ExternalCrmSkuResolution(
                35,"NBA4030018501","BA","0185","01","亮甲 2.0","Samsung",
                "SM A17 5G","黑色","https://crm.example",true);
        when(crm.reconcileExternal(35,body.itemCode(),body.productSpecificCode(),body.phoneModelCode(),
                body.colorCode(),body.productName(),body.brandName(),body.modelName(),body.colorName(),
                body.crmBaseUrl(),true)).thenReturn(java.util.Map.of("status","existing","skuId","crm-1"));

        controller.reconcileExternalCrmSku("Bearer connector-test-token",body,new MockHttpServletRequest());

        verify(crm).reconcileExternal(35,body.itemCode(),body.productSpecificCode(),body.phoneModelCode(),
                body.colorCode(),body.productName(),body.brandName(),body.modelName(),body.colorName(),
                body.crmBaseUrl(),true);
    }

    @Test
    void connectorAuthenticationDoesNotDependOnTheMoldApplicationFeatureFlag() {
        MoldApplicationProperties properties = new MoldApplicationProperties();
        properties.setConnectorToken("connector-test-token");
        properties.setEnabled(false);

        MoldApplicationService applicationService = mock(MoldApplicationService.class);
        doThrow(new BusinessException(40401, "开模申请暂未启用"))
            .when(applicationService).feature();
        MoldApplicationConnectorController controller = new MoldApplicationConnectorController(
            properties, mock(MoldApplicationCodes.class), applicationService);

        assertThatCode(() -> controller.authenticate("Bearer connector-test-token"))
            .doesNotThrowAnyException();
        verify(applicationService, never()).feature();
    }

    @Test
    void syncCoordinationAndReadBackRequireTheConnectorCredentialBeforeDoingWork() {
        var properties = new MoldApplicationProperties();
        properties.setConnectorToken("connector-test-token");
        var controller = new MoldApplicationConnectorController(properties,
                mock(MoldApplicationCodes.class), mock(MoldApplicationService.class));
        var crm = mock(DingTalkCrmSkuDelivery.class);
        var erp = mock(DingTalkProductCodeCatalog.class);
        ReflectionTestUtils.setField(controller, "crmSkuDelivery", crm);
        ReflectionTestUtils.setField(controller, "productCatalog", erp);
        var request = new MockHttpServletRequest();
        var prepare = new MoldApplicationConnectorController.CrmSkuPreparation(35,230,"NBA4030018501");
        var permit = new MoldApplicationConnectorController.CrmSkuPermit(UUID.randomUUID(),true);
        var item = new MoldApplicationConnectorController.ErpItemReconciliation(
                35,"finished","NBA4030018501","https://erp.example","NBA4030 原组");

        assertThatThrownBy(() -> controller.prepareCrmSku(null, prepare, request)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> controller.beginCrmSku("Bearer wrong", permit, request)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> controller.finishCrmSku(null, permit, request)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> controller.reconcileErpItem(null, item, request)).isInstanceOf(BusinessException.class);
        verifyNoInteractions(crm, erp);
    }
}
