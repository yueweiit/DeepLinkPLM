package com.yuewei.plm.module.moldreference;

import com.yuewei.plm.common.constant.ErrorCodeConstants;
import com.yuewei.plm.common.exception.BusinessException;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;

/** Resolve the selected member and its registered aliases in one read-only registry snapshot. */
@Service
public class ProjectPhoneCodeLookup {
    static final String LOOKUP =
            """
            select r.outcome,r.code_value from unnest(?::text[]) n(name)
            cross join lateral public.plm_resolve_phone_code(n.name,null::text,0,false) r
            """;
    private final String url;
    private final Properties connectionOptions = new Properties();

    public ProjectPhoneCodeLookup(
            @Value("${app.phone-code-authority.jdbc-url:}") String url,
            @Value("${app.phone-code-authority.username:}") String user,
            @Value("${app.phone-code-authority.password:}") String password) {
        this.url = url;
        connectionOptions.setProperty("user", user);
        connectionOptions.setProperty("password", password);
        connectionOptions.setProperty("connectTimeout", "3");
        connectionOptions.setProperty("socketTimeout", "5");
    }

    static Set<String> registeredNames(Map<String, Object> member, Map<String, Object> brand) {
        String model = Objects.toString(member.get("modelName"), "");
        var names = new LinkedHashSet<String>();
        if (model.isBlank()) return names;
        names.add(model);
        boolean single = single(model);
        if (member.get("aliases") instanceof Collection<?> aliases) {
            for (var alias : aliases) {
                if (alias instanceof String name && !name.isBlank() && single(name) == single)
                    names.add(name);
            }
        }
        String source = Objects.toString(member.get("originalCodeName"), "");
        if (!source.isBlank()
                && single(source) == single
                && names.stream()
                        .anyMatch(
                                name ->
                                        PhoneIdentityMatcher.modelKey(name, brand)
                                                .equals(
                                                        PhoneIdentityMatcher.modelKey(
                                                                source, brand)))) {
            names.add(source);
        }
        return names;
    }

    private static boolean single(String name) {
        return PhoneIdentityMatcher.isSingleModel(name.replace('／', '/'));
    }

    public String verify(Set<String> names, String expected) {
        if (names.isEmpty() || expected == null || !expected.matches("[0-9]{4}")) throw missing();
        if (url.isBlank()) throw unavailable();
        try (var connection = DriverManager.getConnection(url, connectionOptions)) {
            if (!"product_and_model_management".equals(connection.getCatalog()))
                throw unavailable();
            connection.setReadOnly(true);
            try (var query = connection.prepareStatement(LOOKUP)) {
                query.setQueryTimeout(5);
                query.setArray(1, connection.createArrayOf("text", names.toArray(String[]::new)));
                try (var result = query.executeQuery()) {
                    boolean matched = false;
                    while (result.next()) {
                        String outcome = result.getString("outcome");
                        if ("missing".equals(outcome)) continue;
                        if (!"ready".equals(outcome)
                                || !expected.equals(result.getString("code_value"))) {
                            throw new BusinessException(
                                    ErrorCodeConstants.CODE_CONFLICT, "权威机型编码冲突或已停用，请核对标准手机");
                        }
                        matched = true;
                    }
                    if (!matched) throw missing();
                    return expected;
                }
            }
        } catch (SQLException ex) {
            throw unavailable();
        }
    }

    private static BusinessException missing() {
        return new BusinessException(ErrorCodeConstants.VALIDATION_ERROR, "权威库没有匹配的机型编码，请核对标准手机");
    }

    private static BusinessException unavailable() {
        return new BusinessException(ErrorCodeConstants.UPSTREAM_UNAVAILABLE, "机型编码暂时无法读取，请重试");
    }
}
