package com.yuewei.plm.module.moldapplication;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Data
@Component
@ConfigurationProperties(prefix="app.mold-approval")
public class MoldApprovalDispatchProperties {
    private String connectorUrl="";
}
