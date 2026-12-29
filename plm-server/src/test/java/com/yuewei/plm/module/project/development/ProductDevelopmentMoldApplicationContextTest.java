package com.yuewei.plm.module.project.development;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuewei.plm.module.moldreference.PhoneModelReferenceService;
import com.yuewei.plm.module.pilot.PilotAccessService;
import com.yuewei.plm.repository.ProductRepository;
import com.yuewei.plm.repository.entity.Product;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ProductDevelopmentMoldApplicationContextTest {
    @Test
    void moldApplicationUsesConfirmedPlanPhonesAndRejectsDraftOnlyPhones() {
        var jdbc = mock(JdbcTemplate.class);
        var access = mock(PilotAccessService.class);
        var store = mock(DevelopmentWorkflowStore.class);
        var products = mock(ProductRepository.class);
        var phones = mock(PhoneModelReferenceService.class);
        var launch = new LaunchDevelopmentWorkflow(
                jdbc,
                new ObjectMapper(),
                access,
                store,
                mock(com.yuewei.plm.module.collaboration.MoldScheduleService.class),
                mock(com.yuewei.plm.module.development.DevelopmentFinanceService.class),
                mock(LaunchReviewWorkflow.class),
                phones);
        var service = new ProductDevelopmentService(
                jdbc,
                new ObjectMapper(),
                access,
                products,
                mock(com.yuewei.plm.module.attachment.repository.AttachmentRepository.class),
                mock(com.yuewei.plm.module.operationlog.service.OperationLogService.class),
                store,
                mock(com.yuewei.plm.module.inventory.service.InventorySupplierService.class),
                launch,
                mock(LaunchReviewWorkflow.class),
                mock(DevelopmentUnitCostWorkflow.class));

        long projectId = 42;
        long confirmedPhone = 1144;
        long draftOnlyPhone = 1145;
        var product = new Product();
        product.setProductId(projectId);
        product.setProductType("product_line");
        product.setDevelopmentMode("launch_v1");
        product.setStatus("developing");
        product.setCurrentStepNo(5);
        product.setDeletedFlag(0);
        product.setOwnerUserId(7L);
        when(products.selectById(projectId)).thenReturn(product);

        var state = Map.<String, Object>of(
                "version", 3L,
                "plan", Map.of("phoneModelIds", List.of(confirmedPhone)),
                "planDraft", Map.of("phoneModelIds", List.of(draftOnlyPhone)),
                "profileDraft", Map.of("model", "IP 17 PRO", "ownerUserId", 7L));
        when(store.load(projectId)).thenReturn(state);
        when(access.hasPermission("project:write")).thenReturn(true);
        when(access.hasPermission("collaboration:view")).thenReturn(true);
        when(access.hasPermission("mold-application:create")).thenReturn(true);
        when(phones.requireEnabledModels(anyList())).thenReturn(Map.of(confirmedPhone, Map.of(
                "phoneModelId", confirmedPhone,
                "modelName", "Apple iPhone 17 Pro")));
        when(phones.members(List.of(confirmedPhone), true)).thenReturn(Map.of(confirmedPhone, Map.of(
                "phoneModelId", confirmedPhone,
                "modelName", "Apple iPhone 17 Pro")));

        var context = service.moldApplicationPreviewContext(projectId, confirmedPhone, 3L);

        assertThat(context.get("phoneModelId")).isEqualTo(confirmedPhone);
        assertThat(context.get("phoneModelIds")).isEqualTo(List.of(confirmedPhone));
        assertThatThrownBy(() -> service.moldApplicationPreviewContext(projectId, draftOnlyPhone, 3L))
                .hasMessageContaining("不在新品研发当前计划范围内");
    }
}
