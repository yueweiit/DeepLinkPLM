package com.yuewei.plm.module.integration.crm.catalog;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Data
@Component
@ConfigurationProperties(prefix = "plm.integrations.crm.catalog-sync")
public class CrmCatalogProperties {
    private boolean enabled;
    private String baseUrl = "";
    @lombok.ToString.Exclude
    private String apiKey = "";
}
