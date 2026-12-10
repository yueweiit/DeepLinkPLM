package com.yuewei.plm.module.marketwatch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuewei.plm.common.constant.ErrorCodeConstants;
import com.yuewei.plm.common.exception.BusinessException;
import com.yuewei.plm.common.security.CurrentUser;
import com.yuewei.plm.module.marketwatch.MarketWatchTypes.UpdateItem;
import com.yuewei.plm.module.pilot.PilotAccessService;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class MarketWatchServiceTest {
    private MarketWatchClient client;
    private PilotAccessService access;
    private MarketWatchService service;

    @BeforeEach
    void setUp() {
        client = mock(MarketWatchClient.class);
        access = mock(PilotAccessService.class);
        when(client.enabled()).thenReturn(true);
        when(access.fieldGroups()).thenReturn(Set.of());
        service = new MarketWatchService(client,access);
    }

    @Test
    void rejectsAnonymousAndDisabledAccessBeforeCallingPython() {
        when(access.actor()).thenThrow(new BusinessException(ErrorCodeConstants.UNAUTHORIZED, "请先登录"));
        assertThatThrownBy(service::health)
            .isInstanceOfSatisfying(BusinessException.class,
                error -> assertThat(error.getCode()).isEqualTo(ErrorCodeConstants.UNAUTHORIZED));

        when(client.enabled()).thenReturn(false);
        assertThatThrownBy(service::health)
            .isInstanceOfSatisfying(BusinessException.class,
                error -> assertThat(error.getCode()).isEqualTo(ErrorCodeConstants.RESOURCE_NOT_FOUND));
        verify(client, never()).health();
    }

    @Test
    void onlyMarketAssignmentOrAdministratorCanMaintainItems() {
        UpdateItem update = new UpdateItem("sampled", "重点", null);
        when(access.actor()).thenReturn(new CurrentUser(7L, "reader", "只读用户", false));

        assertThatThrownBy(() -> service.update("phone", 9L, update))
            .isInstanceOfSatisfying(BusinessException.class,
                error -> assertThat(error.getCode()).isEqualTo(ErrorCodeConstants.FORBIDDEN));
        verify(client, never()).update(anyString(), anyLong(), any());

        when(access.actor()).thenReturn(new CurrentUser(1L, "admin", "管理员", true));
        when(client.update("phone", 9L, Map.of("status", "sampled", "badge", "重点")))
            .thenReturn(Map.of("id", 9));
        assertThat(service.update("phone", 9L, update)).containsEntry("id", 9);
        verify(client).update("phone", 9L, Map.of("status", "sampled", "badge", "重点"));
    }

    @Test
    void marketAssignmentReceivesWritableConfiguration() {
        when(access.actor()).thenReturn(new CurrentUser(8L, "market", "市场负责人", false));
        when(access.fieldGroups()).thenReturn(Set.of("market"));
        when(access.hasPermission("market-watch:write")).thenReturn(true);

        assertThat(service.config()).containsEntry("enabled", true).containsEntry("writable", true);
    }

}
