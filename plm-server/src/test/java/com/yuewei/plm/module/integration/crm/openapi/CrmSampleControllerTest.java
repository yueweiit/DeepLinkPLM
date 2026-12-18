package com.yuewei.plm.module.integration.crm.openapi;

import com.yuewei.plm.module.partner.CrmSampleService;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class CrmSampleControllerTest {
    private final CrmOpenApiProperties config=new CrmOpenApiProperties();
    private final CrmSampleService service=mock(CrmSampleService.class);
    private final MockMvc mvc=MockMvcBuilders.standaloneSetup(new CrmSampleController(config,service))
            .setControllerAdvice(new CrmApiErrors()).build();
    private final String base=CrmOpenApiSecurityConfig.PREFIX+"/samples";
    private final CrmServicePrincipal writer=new CrmServicePrincipal("crm",42,Set.of("crm:samples:read","crm:samples:write"));
    @Test void bindingAndScopesFailClosed()throws Exception{
        var health=get(base+"/health").requestAttr(CrmServicePrincipal.ATTRIBUTE,writer).header("X-CRM-Organization","org");
        mvc.perform(health).andExpect(status().isForbidden());
        config.setSampleOrganization("different");config.setSamplesEnabled(true);
        mvc.perform(health).andExpect(status().isForbidden());
        config.setSampleOrganization("org");
        mvc.perform(health).andExpect(status().isOk()).andExpect(jsonPath("$.data.write").value(true));
        mvc.perform(get(base).requestAttr(CrmServicePrincipal.ATTRIBUTE,new CrmServicePrincipal("crm",42,Set.of("crm:mold-schedule:read")))
            .header("X-CRM-Organization","org")).andExpect(status().isForbidden());
        mvc.perform(post(base+"/receipts").contentType("application/json").content("{}").header("X-CRM-Organization","org")
            .requestAttr(CrmServicePrincipal.ATTRIBUTE,new CrmServicePrincipal("crm",42,Set.of("crm:samples:read"))))
            .andExpect(status().isForbidden());
        verifyNoInteractions(service);
    }
    @Test void oneCredentialRoutesOperationsWithOriginalKey()throws Exception{
        config.setSampleOrganization("org");config.setSamplesEnabled(true);
        when(service.read("org","lots",12L,Map.of())).thenReturn(Map.of("items",List.of()));
        mvc.perform(get(base+"/12").header("X-CRM-Organization","org").requestAttr(CrmServicePrincipal.ATTRIBUTE,writer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items").isArray());
        mvc.perform(post(base+"/transfers/33/receive").contentType("application/json").content("{}")
                .header("X-CRM-Organization","org").header("Idempotency-Key","sales-key").requestAttr(CrmServicePrincipal.ATTRIBUTE,writer))
                .andExpect(status().isOk());
        verify(service).write("org","sales-key","receive",Map.of("transferId",33L));
    }
}
