package com.yuewei.plm.module.moldsales;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuewei.plm.module.operationlog.service.OperationLogService;
import com.yuewei.plm.module.pilot.PilotAccessService;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MoldSalesSyncStatusTest {
    @Test
    void staleJobStatusCanBeReadWithoutUpdatingInsideAReadOnlyRequest() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(Object[].class))).thenReturn(java.util.List.of(
            java.util.Map.of("status", "failed", "kind", "crm", "message", "上次 CRM 更新任务中断，原数据保留")
        ));
        var service = new MoldSalesService(jdbc, new ObjectMapper(), mock(PilotAccessService.class),
            mock(OperationLogService.class), mock(PlatformTransactionManager.class));

        try {
            var result = service.job();

            assertThat(result).containsEntry("status", "failed")
                .containsEntry("message", "上次 CRM 更新任务中断，原数据保留");
            var sql = org.mockito.ArgumentCaptor.forClass(String.class);
            verify(jdbc).queryForList(sql.capture(), any(Object[].class));
            assertThat(sql.getValue()).contains("case when job_status='running'", "then 'failed'")
                .doesNotContain("update plm_mold_sales_sync_control");
            verify(jdbc, never()).update(anyString(), any(Object[].class));
        } finally {
            service.close();
        }
    }
}
