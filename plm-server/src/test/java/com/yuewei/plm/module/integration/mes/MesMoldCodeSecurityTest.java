package com.yuewei.plm.module.integration.mes;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuewei.plm.common.config.AppProperties;
import com.yuewei.plm.common.config.SecurityConfig;
import com.yuewei.plm.common.exception.GlobalExceptionHandler;
import com.yuewei.plm.common.filter.RequestContextFilter;
import com.yuewei.plm.common.security.SimpleTokenAuthenticationFilter;
import com.yuewei.plm.module.auth.service.TokenSessionService;
import com.yuewei.plm.module.integration.crm.openapi.CrmApiErrors;
import com.yuewei.plm.module.integration.crm.openapi.CrmOpenApiController;
import com.yuewei.plm.module.integration.crm.openapi.CrmOpenApiProperties;
import com.yuewei.plm.module.integration.crm.openapi.CrmOpenApiSecurityConfig;
import com.yuewei.plm.module.integration.crm.openapi.CrmQueryService;
import com.yuewei.plm.module.integration.crm.openapi.CrmScheduleDateService;
import com.yuewei.plm.module.integration.crm.openapi.CrmSyncStore;
import com.yuewei.plm.module.integration.crm.openapi.CrmTokenCodec;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockServletContext;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class MesMoldCodeSecurityTest {
    private static final String MES_PATH = "/api/integrations/v1/mes/mold-codes";
    private static final String CRM_PATH = "/api/integrations/v3/crm/phone-models";
    private static final String MES_KEY = "mes-test-token";
    private static final String CRM_KEY = "crm-test-token";
    private AnnotationConfigWebApplicationContext context;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        context = new AnnotationConfigWebApplicationContext();
        context.setServletContext(new MockServletContext());
        context.register(Config.class);
        context.refresh();
        mvc = MockMvcBuilders.webAppContextSetup(context)
            .addFilters(new RequestContextFilter(), context.getBean(FilterChainProxy.class)).build();
    }

    @AfterEach
    void close() {
        context.close();
    }

    @Test
    void usesDedicatedCredentialsAndAllowsOnlyTheMoldCodeRead() throws Exception {
        mvc.perform(get(MES_PATH)).andExpect(status().isUnauthorized());
        mvc.perform(get(MES_PATH).header("Authorization", "Bearer " + CRM_KEY)).andExpect(status().isUnauthorized());
        mvc.perform(get(CRM_PATH).header("Authorization", "Bearer " + MES_KEY)).andExpect(status().isUnauthorized());
        mvc.perform(get(CRM_PATH).header("Authorization", "Bearer " + CRM_KEY)).andExpect(status().isOk());
        mvc.perform(post(MES_PATH).header("Authorization", "Bearer " + MES_KEY)).andExpect(status().isForbidden());
        mvc.perform(get(MES_PATH + "/other").header("Authorization", "Bearer " + MES_KEY)).andExpect(status().isForbidden());
        mvc.perform(get(MES_PATH).header("Authorization", "Bearer " + MES_KEY))
            .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(0))
            .andExpect(jsonPath("$.data.items").isArray()).andExpect(header().string("Cache-Control", "no-store"));
        verifyNoInteractions(context.getBean(TokenSessionService.class));
        context.getBean(AppProperties.class).getSecurity().setEnabled(true);
        mvc.perform(get("/api/v1/molds").header("Authorization", "Bearer " + MES_KEY)).andExpect(status().isUnauthorized());
    }

    @Test
    void forwardsExactPhoneCodesAndRejectsMalformedOrRepeatedFilters() throws Exception {
        mvc.perform(get(MES_PATH).header("Authorization", "Bearer " + MES_KEY)
                .param("productSpecificCode", "ba").param("phoneModelCode", "0185")
                .param("after", "MBA101199").param("limit", "10"))
            .andExpect(status().isOk());
        var catalog = context.getBean(MesMoldCodeCatalog.class);
        verify(catalog).page("BA", "0185", "MBA101199", 10);
        for (var params : List.of(
                new String[]{"phoneModelCode", "185"}, new String[]{"productSpecificCode", "MBA"},
                new String[]{"after", "MBA10"}, new String[]{"limit", "201"},
                new String[]{"phoneModelCode", " "}, new String[]{"unknown", "0185"})) {
            mvc.perform(get(MES_PATH).header("Authorization", "Bearer " + MES_KEY).param(params[0], params[1]))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(40001));
        }
        mvc.perform(get(MES_PATH).header("Authorization", "Bearer " + MES_KEY).param("limit", "1", "2"))
            .andExpect(status().isBadRequest());
        verifyNoMoreInteractions(catalog);
    }

    @Test
    void disabledAndImproperlyConfiguredAccountsFailClosed() throws Exception {
        var properties = context.getBean(MesOpenApiProperties.class);
        properties.setEnabled(false);
        mvc.perform(get(MES_PATH)).andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value(50301));
        properties.setEnabled(true);
        properties.setTokenDigests(List.of("malformed"));
        mvc.perform(get(MES_PATH).header("Authorization", "Bearer " + MES_KEY)).andExpect(status().isServiceUnavailable());
        properties.setTokenDigests(List.of(CrmTokenCodec.hash(MES_KEY)));
        when(context.getBean(JdbcTemplate.class).queryForObject(anyString(), eq(Boolean.class), eq(8L))).thenReturn(false);
        mvc.perform(get(MES_PATH).header("Authorization", "Bearer " + MES_KEY))
            .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(40103));
        verifyNoInteractions(context.getBean(MesMoldCodeCatalog.class));
    }

    @Test
    void bindsDeploymentEnvironmentAndAllowsCredentialRotation() throws Exception {
        var digests = List.of(CrmTokenCodec.hash(MES_KEY), CrmTokenCodec.hash("other-mes-test-token"));
        var source = new SystemEnvironmentPropertySource("systemEnvironment", Map.of(
            "PLM_INTEGRATIONS_MES_OPENAPI_ENABLED", "true",
            "PLM_INTEGRATIONS_MES_OPENAPI_SERVICEUSERID", "8",
            "PLM_INTEGRATIONS_MES_OPENAPI_TOKENDIGESTS", String.join(",", digests)));
        var bound = new Binder(ConfigurationPropertySources.from(source))
            .bind("plm.integrations.mes.openapi", Bindable.of(MesOpenApiProperties.class)).get();
        assertThat(bound.configured()).isTrue();
        assertThat(bound.getServiceUserId()).isEqualTo(8);
        assertThat(bound.getTokenDigests()).isEqualTo(digests);

        mvc.perform(get(MES_PATH).header("Authorization", "Bearer other-mes-test-token")).andExpect(status().isOk());
        context.getBean(MesOpenApiProperties.class).setTokenDigests(List.of(digests.get(0)));
        mvc.perform(get(MES_PATH).header("Authorization", "Bearer other-mes-test-token")).andExpect(status().isUnauthorized());
    }

    @Configuration
    @EnableWebSecurity
    @EnableWebMvc
    @Import({SecurityConfig.class, CrmOpenApiSecurityConfig.class, CrmOpenApiController.class, CrmApiErrors.class,
        MesOpenApiSecurityConfig.class, MesMoldCodeController.class, GlobalExceptionHandler.class})
    static class Config {
        @Bean AppProperties app() {
            var properties = new AppProperties();
            properties.getSecurity().setEnabled(false);
            return properties;
        }

        @Bean ObjectMapper json() { return new ObjectMapper().findAndRegisterModules(); }
        @Bean TokenSessionService tokens() { return mock(TokenSessionService.class); }
        @Bean SimpleTokenAuthenticationFilter login(AppProperties app, TokenSessionService tokens, ObjectMapper json) {
            return new SimpleTokenAuthenticationFilter(app, tokens, json);
        }

        @Bean MesOpenApiProperties mes() {
            var properties = new MesOpenApiProperties();
            properties.setEnabled(true);
            properties.setServiceUserId(8);
            properties.setTokenDigests(List.of(CrmTokenCodec.hash(MES_KEY), CrmTokenCodec.hash("other-mes-test-token")));
            return properties;
        }

        @Bean CrmOpenApiProperties crm() {
            var properties = new CrmOpenApiProperties();
            properties.setEnabled(true);
            properties.setServiceUserId(7);
            properties.setSigningSecret("crm-test-secret-with-at-least-32-characters");
            properties.setTokenDigests(List.of(CrmTokenCodec.hash(CRM_KEY)));
            return properties;
        }

        @Bean JdbcTemplate jdbc() {
            var jdbc = mock(JdbcTemplate.class);
            when(jdbc.queryForObject(anyString(), eq(Boolean.class), eq(8L))).thenReturn(true);
            when(jdbc.queryForList(anyString(), eq(7L))).thenReturn(List.of(Map.of(
                "user_id", 7L, "username", "crm", "display_name", "CRM", "all_permissions", false, "account_ready", true)));
            return jdbc;
        }

        @Bean MesMoldCodeCatalog catalog() {
            var catalog = mock(MesMoldCodeCatalog.class);
            when(catalog.page(anyString(), anyString(), anyString(), anyInt()))
                .thenReturn(new MesMoldCodeCatalog.Page(List.of(), false, null));
            return catalog;
        }

        @Bean CrmQueryService queries() {
            var query = mock(CrmQueryService.class);
            when(query.page(eq("PHONE_MODEL"), anyMap())).thenReturn(Map.of("items", List.of(), "hasMore", false));
            return query;
        }

        @Bean CrmScheduleDateService dates() { return mock(CrmScheduleDateService.class); }
        @Bean CrmSyncStore sync() { return mock(CrmSyncStore.class); }
    }
}
