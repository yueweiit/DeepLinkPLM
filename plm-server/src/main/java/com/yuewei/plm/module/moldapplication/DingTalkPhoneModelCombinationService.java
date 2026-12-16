package com.yuewei.plm.module.moldapplication;

import com.fasterxml.jackson.databind.JsonNode;
import com.yuewei.plm.common.exception.BusinessException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Resolves only explicitly registered DingTalk markings to their PLM phone identities. */
@Service
public class DingTalkPhoneModelCombinationService {
    private final JdbcTemplate jdbc;

    public DingTalkPhoneModelCombinationService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record Member(long phoneModelId, long codeItemId, String modelName, String phoneModelCode,
                         String brandName, String networkType, boolean moldCodeBase) {
        public Map<String, Object> snapshot() {
            var value = new LinkedHashMap<String, Object>();
            value.put("phoneModelId", phoneModelId);
            value.put("codeItemId", codeItemId);
            value.put("modelName", modelName);
            value.put("phoneModelCode", phoneModelCode);
            value.put("brandName", brandName);
            value.put("networkType", networkType);
            value.put("moldCodeBase", moldCodeBase);
            return value;
        }
    }

    public record Combination(long combinationId, long productLineId, String combinationName,
                              String normalizedName, int versionNo, long moldCodeBasePhoneModelId,
                              String registrationBasis, List<Member> members) {
        public Member moldCodeBase() {
            return members.stream().filter(Member::moldCodeBase).findFirst()
                .orElseThrow(() -> conflict("组合型号未登记模具编码基准手机"));
        }

        public Map<String, Object> snapshot() {
            var value = new LinkedHashMap<String, Object>();
            value.put("combinationId", combinationId);
            value.put("productLineId", productLineId);
            value.put("combinationName", combinationName);
            value.put("normalizedName", normalizedName);
            value.put("versionNo", versionNo);
            value.put("moldCodeBasePhoneModelId", moldCodeBasePhoneModelId);
            value.put("registrationBasis", registrationBasis);
            value.put("members", members.stream().map(Member::snapshot).toList());
            return value;
        }
    }

    public record Registration(long productLineId, String combinationName, List<Long> phoneModelIds,
                               long moldCodeBasePhoneModelId, String registrationBasis, String actor) {}

    private record ValidatedRegistration(String name, String key, String basis, LinkedHashSet<Long> members) {}

    /** Runs the same identity and uniqueness checks used by registration without writing anything. */
    public void validateRegistration(Registration input) {
        ValidatedRegistration registration = validateInput(input);
        requireProductLine(registration, input.productLineId());
        requireEnabledMembers(registration.members());
        requireCompatibleExisting(registration, input);
    }

    @Transactional
    public Combination register(Registration input) {
        ValidatedRegistration registration = validateInput(input);

        jdbc.queryForObject("select pg_advisory_xact_lock(610131106)", (rs, row) -> true);
        requireProductLine(registration, input.productLineId());
        requireEnabledMembers(registration.members());

        var existing = existingRegistration(input.productLineId(), registration.key(), true);
        if (!existing.isEmpty()) return requireCompatibleExisting(registration, input, existing);

        long id = jdbc.queryForObject("""
            insert into plm_phone_model_combination(product_line_id,combination_name,normalized_name,
                mold_code_base_phone_model_id,registration_basis,created_by,updated_by)
            values(?,?,?,?,?,?,?) returning combination_id
            """, Long.class, input.productLineId(), registration.name(), registration.key(),
            input.moldCodeBasePhoneModelId(), registration.basis(), input.actor(), input.actor());
        int order = 0;
        for (Long memberId : registration.members()) {
            jdbc.update("insert into plm_phone_model_combination_member(combination_id,phone_model_id,member_order) values(?,?,?)",
                id, memberId, ++order);
        }
        var saved = jdbc.queryForMap("""
            select combination_id as "combinationId",product_line_id as "productLineId",
                   combination_name as "combinationName",normalized_name as "normalizedName",
                   version_no as "versionNo",mold_code_base_phone_model_id as "moldCodeBasePhoneModelId",
                   registration_basis as "registrationBasis"
              from plm_phone_model_combination where combination_id=?
            """, id);
        return load(saved);
    }

    private ValidatedRegistration validateInput(Registration input) {
        if (input == null || input.productLineId() < 1) throw conflict("请选择有效产品线");
        String name = input.combinationName() == null ? "" : input.combinationName().strip();
        String key = normalize(name);
        String basis = input.registrationBasis() == null ? "" : input.registrationBasis().strip();
        if (name.isBlank() || name.length() > 256 || key.isBlank()) throw conflict("请填写有效的组合型号印字");
        if (basis.isBlank() || basis.length() > 2000) throw conflict("请填写组合成员关系核对依据");
        if (input.phoneModelIds() == null || input.phoneModelIds().size() < 2) {
            throw conflict("组合型号至少选择两个手机身份");
        }
        var members = new LinkedHashSet<Long>();
        for (Long id : input.phoneModelIds()) {
            if (id == null || id < 1 || !members.add(id)) throw conflict("组合型号成员缺失或重复");
        }
        if (!members.contains(input.moldCodeBasePhoneModelId())) throw conflict("模具编码基准必须是已选择的组合成员");
        if (input.actor() == null || input.actor().isBlank()) throw conflict("组合关系登记人缺失");
        return new ValidatedRegistration(name, key, basis, members);
    }

    private void requireProductLine(ValidatedRegistration registration, long productLineId) {
        if (jdbc.queryForList("select product_id from plm_product where product_id=? and product_type='product_line' and deleted_flag=0 for share",
            productLineId).size() != 1) throw conflict("PLM 产品线不存在或已删除");
    }

    private List<Map<String, Object>> existingRegistration(long productLineId, String normalizedName, boolean lock) {
        String sql = """
            select combination_id as "combinationId",product_line_id as "productLineId",
                   combination_name as "combinationName",normalized_name as "normalizedName",
                   version_no as "versionNo",mold_code_base_phone_model_id as "moldCodeBasePhoneModelId",
                   registration_basis as "registrationBasis"
              from plm_phone_model_combination
             where product_line_id=? and normalized_name=?
            """ + (lock ? " for update" : "");
        return jdbc.queryForList(sql, productLineId, normalizedName);
    }

    private Combination requireCompatibleExisting(ValidatedRegistration registration, Registration input) {
        return requireCompatibleExisting(registration, input,
            existingRegistration(input.productLineId(), registration.key(), false));
    }

    private Combination requireCompatibleExisting(ValidatedRegistration registration, Registration input,
                                                   List<Map<String, Object>> existing) {
        if (!existing.isEmpty()) {
            if (existing.size() != 1 || !"enabled".equals(jdbc.queryForObject(
                "select status from plm_phone_model_combination where combination_id=?", String.class,
                existing.get(0).get("combinationId")))) throw conflict("同名组合关系已停用或存在重复，请先核对台账");
            Combination saved = load(existing.get(0));
            if (saved.moldCodeBasePhoneModelId() != input.moldCodeBasePhoneModelId()
                || !sameMemberIds(saved.members(), registration.members())) {
                throw conflict("同一产品线和组合印字已登记了不同成员或编码基准，不能覆盖原关系");
            }
            return saved;
        }
        return null;
    }

    public Combination resolve(long productLineId, String marking) {
        String key = normalize(marking);
        if (key.isBlank()) return null;
        var groups = jdbc.queryForList("""
            select combination_id as "combinationId",product_line_id as "productLineId",
                   combination_name as "combinationName",normalized_name as "normalizedName",
                   version_no as "versionNo",mold_code_base_phone_model_id as "moldCodeBasePhoneModelId",
                   registration_basis as "registrationBasis"
              from plm_phone_model_combination
             where product_line_id=? and normalized_name=? and status='enabled'
             for share
            """, productLineId, key);
        if (groups.isEmpty()) return null;
        if (groups.size() != 1) throw conflict("PLM 中存在重复的审批组合型号映射，请先核对组合台账");
        return load(groups.get(0));
    }

    public Combination requireCurrentSnapshot(long productLineId, JsonNode snapshot, String marking) {
        if (snapshot == null || !snapshot.isObject()) throw conflict("审批组合型号映射快照缺失，请重新登记编码");
        if (!normalize(marking).equals(normalize(text(snapshot.path("combinationName"))))) {
            throw conflict("审批表单组合印字与编码登记时的 PLM 组合映射不同");
        }
        long id = snapshot.path("combinationId").asLong(0);
        if (id < 1) throw conflict("审批组合型号映射编号缺失，请重新登记编码");
        var groups = jdbc.queryForList("""
            select combination_id as "combinationId",product_line_id as "productLineId",
                   combination_name as "combinationName",normalized_name as "normalizedName",
                   version_no as "versionNo",mold_code_base_phone_model_id as "moldCodeBasePhoneModelId",
                   registration_basis as "registrationBasis"
              from plm_phone_model_combination
             where combination_id=? and product_line_id=? and status='enabled'
             for share
            """, id, productLineId);
        if (groups.size() != 1) throw conflict("PLM 组合型号映射已停用或产品线已变更，请重新登记编码");
        Combination current = load(groups.get(0));
        if (snapshot.path("versionNo").asInt(-1) != current.versionNo()
            || !normalize(marking).equals(current.normalizedName())
            || !sameMembers(snapshot.path("members"), current.members())
            || snapshot.path("moldCodeBasePhoneModelId").asLong(0) != current.moldCodeBasePhoneModelId()) {
            throw conflict("PLM 组合型号成员或基准手机已变化，请核对并重新登记编码");
        }
        return current;
    }

    public static String normalize(String marking) {
        if (marking == null) return "";
        return marking.strip().replace('\uFF0F', '/')
            .replaceAll("\\s*/\\s*", "/")
            .replaceAll("\\s+", " ")
            .toLowerCase(Locale.ROOT);
    }

    private Combination load(Map<String, Object> group) {
        long id = number(group.get("combinationId"));
        long line = number(group.get("productLineId"));
        long basePhoneId = number(group.get("moldCodeBasePhoneModelId"));
        var rows = jdbc.queryForList("""
            select member.phone_model_id as "phoneModelId",member.member_order as "memberOrder",
                   phone.code_item_id as "codeItemId",phone.model_name as "modelName",
                   phone.status as "phoneStatus",phone.deleted_flag as "phoneDeletedFlag",
                   phone.network_type as "networkType",brand.name as "brandName",brand.status as "brandStatus",
                   brand.deleted_flag as "brandDeletedFlag",code.code_value as "phoneModelCode",
                   code.status as "codeStatus",code.deleted_flag as "codeDeletedFlag"
              from plm_phone_model_combination_member member
              left join plm_phone_model_member phone on phone.id=member.phone_model_id
              left join plm_phone_brand brand on brand.id=phone.brand_id
              left join plm_code_item code on code.code_item_id=phone.code_item_id and code.code_type='phone_model'
             where member.combination_id=?
             order by member.member_order,member.phone_model_id
            """, id);
        if (rows.size() < 2) throw conflict("PLM 组合型号至少需要两个已登记的手机身份");
        var members = new ArrayList<Member>();
        for (var row : rows) {
            if (!"enabled".equals(row.get("phoneStatus")) || !isZero(row.get("phoneDeletedFlag"))
                || !"enabled".equals(row.get("brandStatus")) || !isZero(row.get("brandDeletedFlag"))
                || !"enabled".equals(row.get("codeStatus")) || !isZero(row.get("codeDeletedFlag"))) {
                throw conflict("PLM 组合型号包含已停用或已删除的品牌、手机或编码");
            }
            String modelName = text(row.get("modelName"));
            String brandName = text(row.get("brandName"));
            String phoneCode = text(row.get("phoneModelCode"));
            if (modelName == null || brandName == null || phoneCode == null || !phoneCode.matches("[0-9]{4}")) {
                throw conflict("PLM 组合型号成员缺少标准名称、品牌或四位手机码");
            }
            long phoneId = number(row.get("phoneModelId"));
            members.add(new Member(phoneId, number(row.get("codeItemId")), modelName, phoneCode, brandName,
                text(row.get("networkType")), phoneId == basePhoneId));
        }
        long baseCount = members.stream().filter(Member::moldCodeBase).count();
        if (baseCount != 1 || members.stream().map(Member::phoneModelCode).distinct().count() != members.size()) {
            throw conflict("PLM 组合型号的基准手机或手机码存在冲突");
        }
        String name = text(group.get("combinationName"));
        String normalized = text(group.get("normalizedName"));
        if (name == null || !normalize(name).equals(normalized)) {
            throw conflict("PLM 组合型号名称与标准匹配值不一致");
        }
        return new Combination(id, line, name, normalized, Math.toIntExact(number(group.get("versionNo"))),
            basePhoneId, text(group.get("registrationBasis")), List.copyOf(members));
    }

    private void requireEnabledMembers(Set<Long> members) {
        Long[] ids = members.toArray(Long[]::new);
        List<Map<String, Object>> rows = jdbc.queryForList("""
            select phone.id as "phoneModelId",phone.status as "phoneStatus",phone.deleted_flag as "phoneDeletedFlag",
                   brand.status as "brandStatus",brand.deleted_flag as "brandDeletedFlag",
                   code.status as "codeStatus",code.deleted_flag as "codeDeletedFlag",code.code_value as "phoneModelCode"
              from plm_phone_model_member phone
              left join plm_phone_brand brand on brand.id=phone.brand_id
              left join plm_code_item code on code.code_item_id=phone.code_item_id and code.code_type='phone_model'
             where phone.id=any(?::bigint[])
             order by phone.id
            """, (Object) ids);
        if (rows.size() != members.size()) throw conflict("部分组合成员不存在");
        var codes = new LinkedHashSet<String>();
        for (var row : rows) {
            String code = text(row.get("phoneModelCode"));
            if (!"enabled".equals(row.get("phoneStatus")) || !isZero(row.get("phoneDeletedFlag"))
                || !"enabled".equals(row.get("brandStatus")) || !isZero(row.get("brandDeletedFlag"))
                || !"enabled".equals(row.get("codeStatus")) || !isZero(row.get("codeDeletedFlag"))
                || code == null || !code.matches("[0-9]{4}") || !codes.add(code)) {
                throw conflict("组合成员必须是启用状态且各自拥有唯一四位手机码");
            }
        }
    }

    private static boolean sameMemberIds(List<Member> saved, Set<Long> requested) {
        return saved.stream().map(Member::phoneModelId).collect(java.util.stream.Collectors.toSet()).equals(requested);
    }

    private boolean sameMembers(JsonNode snapshot, List<Member> current) {
        if (!snapshot.isArray() || snapshot.size() != current.size()) return false;
        for (int index = 0; index < current.size(); index++) {
            JsonNode prior = snapshot.get(index);
            Member now = current.get(index);
            if (prior.path("phoneModelId").asLong(0) != now.phoneModelId()
                || prior.path("codeItemId").asLong(0) != now.codeItemId()
                || !Objects.equals(text(prior.path("modelName")), now.modelName())
                || !Objects.equals(text(prior.path("phoneModelCode")), now.phoneModelCode())
                || !Objects.equals(text(prior.path("brandName")), now.brandName())
                || !Objects.equals(text(prior.path("networkType")), now.networkType())
                || prior.path("moldCodeBase").asBoolean() != now.moldCodeBase()) return false;
        }
        return true;
    }

    private static boolean isZero(Object value) {
        return value instanceof Number number && number.intValue() == 0;
    }

    private static long number(Object value) {
        if (value instanceof Number number) return number.longValue();
        throw conflict("PLM 组合型号映射数据不完整");
    }

    private static String text(Object value) {
        if (value == null) return null;
        String text = Objects.toString(value).strip();
        return text.isEmpty() ? null : text;
    }

    private static String text(JsonNode value) {
        return value != null && value.isTextual() ? text(value.asText()) : null;
    }

    private static BusinessException conflict(String message) {
        return new BusinessException(40901, message);
    }
}
