package com.yuewei.plm.module.integration.erp.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuewei.plm.common.exception.BusinessException;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ErpCatalogClientTest {
    @Test
    void usesDocumentedMethodsTokenAndExactQueries() throws Exception {
        try (var site = new ErpCatalogTestSite()) {
            var client = new ErpCatalogClient(site.properties(), new ObjectMapper());
            site.group("Root", "", true);
            assertThat(client.groups("", "", true, 1).rows()).extracting(ErpCatalogClient.Group::name).containsExactly("Root");
            assertThat(client.createGroup("MBA10 TPU", "Root", false).key()).isEqualTo("MBA10 TPU");
            var draft = new ErpCatalogClient.ItemData("MBA10J0185", "精孔模具", "MBA10 TPU", "个：pieza", "");
            assertThat(client.item(draft.code())).isEmpty();
            assertThat(client.createItem(draft).exists()).isFalse();
            assertThat(client.createItem(draft).exists()).isTrue();
            assertThat(client.item(draft.code())).hasValueSatisfying(row -> {
                assertThat(row.code()).isEqualTo(draft.code());
                assertThat(row.unit()).isEqualTo(draft.unit());
            });
            assertThat(client.updateGroup("MBA10 TPU", Map.of("item_group_name", "MBA10 TPU 新")).key()).isEqualTo("MBA10 TPU 新");
            assertThat(site.calls("create_item_from_crm")).hasSize(2).allSatisfy(call -> {
                assertThat(call.httpMethod()).isEqualTo("POST");
                assertThat(call.auth()).isEqualTo("token fixture-key:fixture-secret");
                assertThat(call.body().size()).isEqualTo(4);
                assertThat(call.body().path("item_code").asText()).isEqualTo("MBA10J0185");
            });
            assertThat(site.calls("query_items")).allSatisfy(call -> assertThat(call.query()).containsEntry("item_code", draft.code()));
            assertThat(site.calls("update_item_group_from_crm").get(0).body().path("group_data").size()).isEqualTo(1);
        }
    }

    @Test
    void supportsC10PaginationAndDoesNotExposeUpstreamErrorBody() throws Exception {
        try (var site = new ErpCatalogTestSite()) {
            var properties = site.properties();
            var client = new ErpCatalogClient(properties, new ObjectMapper());
            for (int index = 0; index < 31; index++) site.group("组" + index, "Root", false);
            assertThat(client.groups("组", null, false, 1).nextPage()).isEqualTo(2);
            assertThat(client.groups("组", null, false, 2).rows()).hasSize(1);
            properties.setApiKey("incorrect-key");
            assertThatThrownBy(() -> client.item("000058")).hasMessageContaining("HTTP 403")
                    .hasMessageNotContaining("private fixture message");
            properties.setEnabled(false);
            assertThatThrownBy(() -> client.createGroup("组", "Root", false)).isInstanceOf(BusinessException.class)
                    .hasMessageContaining("尚未启用");
            assertThat(site.calls("create_item_group_from_crm")).isEmpty();
        }
    }
}
