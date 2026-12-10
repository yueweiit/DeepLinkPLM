package com.yuewei.plm.module.integration.erp.catalog;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "plm.integrations.erp.catalog-sync")
@Getter
@Setter
class ErpCatalogProperties {
    private boolean enabled;
    private String baseUrl = "";
    private String apiKey = "";
    private String apiSecret = "";
}
