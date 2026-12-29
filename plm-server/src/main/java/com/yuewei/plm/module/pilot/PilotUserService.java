package com.yuewei.plm.module.pilot;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuewei.plm.common.exception.BusinessException;
import com.yuewei.plm.common.security.CurrentUser;
import com.yuewei.plm.module.operationlog.service.OperationLogCreateCommand;
import com.yuewei.plm.module.operationlog.service.OperationLogService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class PilotUserService {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final PasswordEncoder encoder;
    private final OperationLogService logs;

    @Transactional(propagation = Propagation.MANDATORY)
    long createManagedAccount(RolePermission.AccountInput input, String accountType, HttpServletRequest request, CurrentUser actor) {
        if (input.password() == null || input.password().isBlank() || input.password().length() < 12) {
            throw invalid("新账号须设置至少12位密码");
        }
        if (count("select count(*) from sys_user where lower(username)=lower(?)", input.username()) > 0) {
            throw invalid("登录账号已存在");
        }
        String ding = input.dingtalkUserId() == null || input.dingtalkUserId().isBlank() ? null : input.dingtalkUserId().trim();
        if (ding != null && count("select count(*) from plm_pilot_account where dingtalk_user_id=?", ding) > 0) {
            throw invalid("钉钉身份已关联其他账号");
        }
        String name = input.displayName().trim();
        String department = input.departmentName().trim();
        long id = jdbc.queryForObject("""
            insert into sys_user(user_code,username,login_name,user_name,display_name,department_name,password_hash,
              formal_flag,all_permissions,status,created_by,updated_by)
            values(?,?,?,?,?,?,?,1,false,?,?,?) returning user_id
            """, Long.class, input.username(), input.username(), input.username(), name, name, department,
            encoder.encode(input.password()), input.status(), actor.username(), actor.username());
        String identityCode = "internal".equals(accountType) ? "domestic" : accountType;
        jdbc.update("""
            insert into plm_pilot_account(user_id,role_code,dingtalk_user_id,created_by,updated_by)
            values(?,?,?,?,?)
            """, id, identityCode, ding, actor.username(), actor.username());
        setDefaultTimeZone(id, accountType, actor.username());

        var detail = new LinkedHashMap<String, Object>();
        detail.put("username", input.username());
        detail.put("displayName", name);
        detail.put("departmentName", department);
        detail.put("accountType", accountType);
        detail.put("status", input.status());
        detail.put("dingtalkUserId", ding);
        logs.logRequired(OperationLogCreateCommand.builder().request(request).action("PERMISSION_ACCOUNT_CREATE")
            .businessType("PILOT_USER").businessId(Long.toString(id)).detailJson(json.valueToTree(detail).toString()).build(), actor);
        return id;
    }

    private void setDefaultTimeZone(long userId, String accountType, String operator) {
        Boolean available = jdbc.queryForObject("""
            select exists (
                select 1 from information_schema.columns
                where table_name='sys_user' and column_name='preferred_time_zone'
            )
            """, Boolean.class);
        if (Boolean.TRUE.equals(available)) {
            jdbc.update("update sys_user set preferred_time_zone=?,updated_at=now(),updated_by=? where user_id=?",
                "mexico".equals(accountType) ? "America/Mexico_City" : "Asia/Shanghai", operator, userId);
        }
    }

    private long count(String sql, Object value) {
        return jdbc.queryForObject(sql, Long.class, value);
    }

    List<Map<String,Object>> managedScopeOptions(String type,String keyword){
     if(!Set.of("item","mold","product","file","partner","customer","supplier_profile").contains(type)) {
      throw invalid("授权对象类型无效");
     }
     String select=switch(type){
      case "item" -> "select item_id id,style_name||' / '||compatible_models label from plm_collaboration_item where deleted_flag=0";
      case "mold" -> "select mold_set_id id,'MS-'||mold_set_id||' / '||set_name label from plm_collaboration_mold_set where deleted_flag=0";
      case "product" -> "select product_id id,product_code||' / '||product_name label from plm_product where deleted_flag=0";
      case "partner" -> "select record_id id,code||' / '||name label from plm_partner_record where deleted_flag=0";
      case "customer" -> "select customer_id id,customer_code||' / '||customer_name label from plm_customer where deleted_flag=0";
      case "supplier_profile" -> "select supplier_id id,supplier_code||' / '||supplier_name label from plm_supplier_profile where deleted_flag=0";
      default -> "select attachment_id id,original_file_name label from plm_attachment where deleted_flag=0";
     };
     boolean phones=Set.of("item","mold","product").contains(type);
     var rows=jdbc.queryForList("select * from ("+select+") x where lower(coalesce(label,'')) like ? order by id desc"
       +(phones?"":" limit 100"),"%"+Objects.toString(keyword,"").trim().toLowerCase(Locale.ROOT)+"%");
     if(phones)com.yuewei.plm.module.moldreference.PhoneSelectionMetadata.enrich(jdbc,rows,"id",type.equals("mold")?"mold_set":type);
     return rows;
    }

    private static BusinessException invalid(String message) {
        return new BusinessException(40001, message);
    }
}
