package com.yuewei.plm.module.moldapplication;

import java.util.ArrayList;
import java.util.List;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Data @Component @ConfigurationProperties(prefix="app.mold-application")
public class MoldApplicationProperties {
    public static final String DEFAULT_RESEARCH_PROCESS_CODE="PROC-82114D4B-5F22-4FE9-913A-9A73852DA323";
    private boolean enabled;
    private boolean readSyncEnabled;
    private boolean writeEnabled;
    private boolean centralCodeEnabled;
    /** Phone numbers are issued only when both this flag and the request's isNewModel are true. */
    private boolean phoneCodeAutoIssue;
    private String processCode="PROC-89949932-19DE-48EB-A20B-2595CB0F804D";
    private String researchProcessCode=DEFAULT_RESEARCH_PROCESS_CODE;
    private String connectorProcessCode="PROC-3C7897B6-E01C-4C22-9DE8-7042EBAF47FD";
    public List<String> processCodes(){return java.util.stream.Stream.of(processCode,researchProcessCode,connectorProcessCode).filter(java.util.Objects::nonNull).filter(value->!value.isBlank()).distinct().toList();}
    public boolean supports(String code){return processCodes().contains(code);}
    private String connectorToken="";
    private String callbackSignatureToken="";
    private String callbackAesKey="";
    private String callbackOwnerKey="";
    private List<Long> allowedSubmitters=new ArrayList<>();
    private String importDirectory="";
    private String backupRoot="";
    private int syncIntervalMs=900000;
}
