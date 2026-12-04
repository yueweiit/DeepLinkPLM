package com.yuewei.plm.module.integration.mes;

import java.util.List;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "plm.integrations.mes.openapi")
public class MesOpenApiProperties {
    private boolean enabled;
    private long serviceUserId;
    private List<String> tokenDigests = List.of();

    boolean configured() {
        return enabled && serviceUserId > 0 && tokenDigests != null && !tokenDigests.isEmpty()
            && tokenDigests.stream().allMatch(digest -> digest != null && digest.matches("[0-9a-fA-F]{64}"));
    }
}
