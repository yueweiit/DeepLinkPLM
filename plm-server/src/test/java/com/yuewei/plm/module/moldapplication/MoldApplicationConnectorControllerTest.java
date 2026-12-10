package com.yuewei.plm.module.moldapplication;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.yuewei.plm.common.exception.BusinessException;
import org.junit.jupiter.api.Test;

class MoldApplicationConnectorControllerTest {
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
}
