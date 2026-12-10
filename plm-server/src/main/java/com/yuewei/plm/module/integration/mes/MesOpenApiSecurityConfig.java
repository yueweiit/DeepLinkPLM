package com.yuewei.plm.module.integration.mes;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuewei.plm.common.constant.ErrorCodeConstants;
import com.yuewei.plm.common.util.RequestIdUtil;
import com.yuewei.plm.common.vo.ResponseVO;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.filter.OncePerRequestFilter;

@Configuration
public class MesOpenApiSecurityConfig {
    static final String PREFIX = "/api/integrations/v1/mes";
    static final String MOLD_CODES_PATH = PREFIX + "/mold-codes";
    static final String READ_SCOPE = "mes:mold-code:read";

    @Bean
    @Order(2)
    SecurityFilterChain mesOpenApiSecurityChain(HttpSecurity http, MesOpenApiProperties properties,
                                               JdbcTemplate jdbc, ObjectMapper mapper) throws Exception {
        return http.securityMatcher(PREFIX, PREFIX + "/**")
            .csrf(csrf -> csrf.disable())
            .requestCache(cache -> cache.disable())
            .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(auth -> auth.requestMatchers(HttpMethod.GET, MOLD_CODES_PATH)
                .hasAuthority(READ_SCOPE).anyRequest().denyAll())
            .exceptionHandling(errors -> errors
                .authenticationEntryPoint((request, response, error) -> writeError(mapper, request, response,
                    401, ErrorCodeConstants.UNAUTHORIZED, "MES 服务凭证无效"))
                .accessDeniedHandler((request, response, error) -> writeError(mapper, request, response,
                    403, ErrorCodeConstants.FORBIDDEN, "此操作超出 MES 只读权限")))
            .addFilterBefore(new MesBearerFilter(properties, jdbc, mapper), UsernamePasswordAuthenticationFilter.class)
            .build();
    }

    private static void writeError(ObjectMapper mapper, HttpServletRequest request, HttpServletResponse response,
                                   int status, int code, String message) throws IOException {
        String requestId = RequestIdUtil.getRequestId(request);
        response.setStatus(status);
        response.setContentType("application/json;charset=UTF-8");
        response.setHeader("Cache-Control", "no-store");
        response.setHeader(RequestIdUtil.REQUEST_ID_HEADER, requestId);
        mapper.writeValue(response.getWriter(), ResponseVO.error(code, message, requestId, OffsetDateTime.now()));
    }

    // Construct within this chain so MES credentials cannot populate a PLM login or a CRM principal.
    static final class MesBearerFilter extends OncePerRequestFilter {
        private static final Logger LOG = LoggerFactory.getLogger(MesBearerFilter.class);
        private static final String ACCOUNT_READY = """
            select exists (
                select 1 from sys_user u join plm_pilot_account a on a.user_id=u.user_id
                 where u.user_id=? and u.status='active' and u.deleted_flag=0 and not u.all_permissions
                   and a.role_code='domestic' and a.dingtalk_user_id is null
                   and exists (
                       select 1 from plm_permission_role_member m join plm_permission_role r using(role_id)
                       where m.user_id=u.user_id and r.account_type='internal'
                         and r.permissions @> '["product:view","collaboration:view"]'::jsonb
                         and r.data_scope->>'mode'='all' and r.module_scopes='{}'::jsonb and m.data_scope is null
                   )
                   and not exists (
                       select 1 from plm_permission_role_member m join plm_permission_role r using(role_id)
                       where m.user_id=u.user_id and r.account_type='internal'
                         and (not (r.permissions <@ '["product:view","collaboration:view"]'::jsonb)
                              or r.responsibilities <> '[]'::jsonb)
                   )
            )
            """;
        private final MesOpenApiProperties properties;
        private final JdbcTemplate jdbc;
        private final ObjectMapper mapper;

        MesBearerFilter(MesOpenApiProperties properties, JdbcTemplate jdbc, ObjectMapper mapper) {
            this.properties = properties;
            this.jdbc = jdbc;
            this.mapper = mapper;
        }

        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws ServletException, IOException {
            response.setHeader("Cache-Control", "no-store");
            if (!properties.configured()) {
                unavailable(request, response);
                return;
            }
            String authorization = request.getHeader("Authorization");
            if (authorization == null || !authorization.startsWith("Bearer ")
                    || authorization.length() <= 7 || authorization.length() > 4096
                    || !matchesDigest(authorization.substring(7))) {
                writeError(mapper, request, response, 401, ErrorCodeConstants.UNAUTHORIZED, "MES 服务凭证无效");
                return;
            }
            boolean accountReady;
            try {
                accountReady = Boolean.TRUE.equals(jdbc.queryForObject(ACCOUNT_READY, Boolean.class, properties.getServiceUserId()));
            } catch (DataAccessException failure) {
                LOG.error("MES service account verification failed, requestId={}", RequestIdUtil.getRequestId(request), failure);
                unavailable(request, response);
                return;
            }
            if (!accountReady) {
                writeError(mapper, request, response, 403, ErrorCodeConstants.FORBIDDEN, "MES 服务账号不可用或权限配置不符");
                return;
            }
            var context = SecurityContextHolder.createEmptyContext();
            context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                properties.getServiceUserId(), null, List.of(new SimpleGrantedAuthority(READ_SCOPE))));
            SecurityContextHolder.setContext(context);
            try {
                chain.doFilter(request, response);
            } finally {
                SecurityContextHolder.clearContext();
            }
        }

        private boolean matchesDigest(String token) {
            try {
                byte[] actual = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
                boolean matched = false;
                for (String expected : properties.getTokenDigests()) {
                    matched |= MessageDigest.isEqual(actual, HexFormat.of().parseHex(expected));
                }
                return matched;
            } catch (NoSuchAlgorithmException error) {
                throw new IllegalStateException(error);
            }
        }

        private void unavailable(HttpServletRequest request, HttpServletResponse response) throws IOException {
            writeError(mapper, request, response, 503, ErrorCodeConstants.UPSTREAM_UNAVAILABLE, "MES 接口未启用或暂不可用");
        }
    }
}
