package com.yuewei.plm.module.notification;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuewei.plm.common.exception.BusinessException;
import com.yuewei.plm.module.pilot.PilotAccessService;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class SystemNotificationService {
    private static final String MODULE_MOLD_APPROVAL = "mold_approval";
    private static final String LEGACY_EVENT_MIGRATION = "legacy_mold_approval_events_v1";
    private static final String LEGACY_GROUP_MIGRATION = "legacy_mold_approval_groups_v1";
    private static final Set<String> SOURCES = Set.of("model", "research");
    private static final List<String> EVENT_CODES = List.of("task_assigned", "node_result", "final_result", "sync_error", "cc");

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final PilotAccessService access;
    private final NotificationSecretCipher cipher;
    private final DingTalkRobotNotificationClient robot;

    @Transactional
    public Map<String, Object> settings() {
        access.requireAdministrator();
        migrateLegacyEventSettings();
        migrateLegacyGroups();

        var settings = jdbc.queryForMap("""
                select enabled,system_enabled as "systemEnabled",robot_private_enabled as "privateEnabled",
                       robot_group_enabled as "groupEnabled",coalesce(robot_code,'') as "robotCode",
                       coalesce(robot_client_id,'') as "robotClientId",
                       robot_client_secret_ciphertext is not null as "robotClientSecretConfigured"
                  from plm_system_notification_settings where settings_id=1
                """);
        settings.put("robotClientSecretMask", Boolean.TRUE.equals(settings.get("robotClientSecretConfigured")) ? "••••••••" : "");
        settings.put("encryptionKeyConfigured", cipher.isConfigured());

        var groups = jdbc.queryForList("""
                select group_id as "groupId",group_name as "groupName",enabled,
                       webhook_ciphertext is not null as "webhookConfigured",
                       sign_secret_ciphertext is not null as "signSecretConfigured",fixed_at_user_ids as "fixedAtUserIds"
                  from plm_system_notification_group where deleted_flag=0 order by group_id
                """);
        for (var group : groups) group.put("fixedAtUserIds", readJson(group.get("fixedAtUserIds")));

        var events = jdbc.queryForList("""
                select module_key as "moduleKey",source_type as "sourceType",event_code as "eventCode",
                       event_name as "eventName",settings_json as settings
                  from plm_system_notification_event
                 order by case source_type when 'model' then 1 when 'research' then 2 else 3 end,event_id
                """);
        for (var event : events) event.put("settings", readJson(event.get("settings")));

        var accounts = jdbc.queryForList("""
                select u.user_id as "userId",coalesce(nullif(btrim(u.display_name),''),u.username) as name,
                       nullif(btrim(p.dingtalk_user_id),'') as "dingtalkUserId"
                  from sys_user u left join plm_pilot_account p on p.user_id=u.user_id
                 where u.status='active' and u.deleted_flag=0
                 order by coalesce(nullif(btrim(u.display_name),''),u.username),u.user_id
                """);
        long pendingLegacyGroups = countPendingLegacyGroups();
        return Map.of("global", settings, "groups", groups, "events", events, "accounts", accounts,
                "pendingLegacyGroupMigration", pendingLegacyGroups);
    }

    @Transactional
    public void registerEvent(String moduleKey, String sourceType, String eventCode, String eventName) {
        String module = text(moduleKey);
        String source = text(sourceType);
        String code = text(eventCode);
        String name = text(eventName);
        if (!module.matches("[a-z][a-z0-9_]{1,63}") || !source.isEmpty() && !source.matches("[a-z][a-z0-9_-]{0,31}")
                || !code.matches("[a-z][a-z0-9_-]{1,63}") || name.isBlank() || name.length() > 128) {
            throw invalid("系统通知事件注册信息无效");
        }
        ObjectNode defaults = json.createObjectNode();
        defaults.putObject("system").put("enabled", false).putArray("recipients");
        defaults.putObject("private").put("enabled", false).putArray("recipients");
        defaults.putObject("group").put("enabled", false).putArray("groupIds");
        ((ObjectNode) defaults.path("group")).putArray("atRecipients");
        jdbc.update("""
                insert into plm_system_notification_event(module_key,source_type,event_code,event_name,settings_json)
                values(?,?,?,?,?::jsonb) on conflict(module_key,source_type,event_code) do nothing
                """, module, source, code, name, write(defaults));
    }

    @Transactional
    public Map<String, Object> saveSettings(Map<String, Object> input) {
        access.requireAdministrator();
        migrateLegacyEventSettings();
        var current = jdbc.queryForMap("select * from plm_system_notification_settings where settings_id=1");
        String robotCode = text(input.get("robotCode"));
        String clientId = text(input.get("robotClientId"));
        if (robotCode.length() > 256 || clientId.length() > 256) throw invalid("机器人 RobotCode 和 Client ID 不能超过256字");

        String secretCiphertext = Objects.toString(current.get("robot_client_secret_ciphertext"), null);
        if (Boolean.TRUE.equals(input.get("clearRobotClientSecret"))) secretCiphertext = null;
        String clientSecret = text(input.get("robotClientSecret"));
        if (!clientSecret.isBlank()) secretCiphertext = encrypt(clientSecret);

        jdbc.update("""
                update plm_system_notification_settings
                   set enabled=?,system_enabled=?,robot_private_enabled=?,robot_group_enabled=?,robot_code=?,
                       robot_client_id=?,robot_client_secret_ciphertext=?,updated_at=now(),updated_by=?
                 where settings_id=1
                """, bool(input.get("enabled")), bool(input.get("systemEnabled")), bool(input.get("privateEnabled")),
                bool(input.get("groupEnabled")), blankToNull(robotCode), blankToNull(clientId), secretCiphertext,
                access.actor().username());

        List<Map<String, Object>> groups = objectList(input.get("groups"), "群机器人配置格式无效");
        Set<Long> savedGroupIds = new LinkedHashSet<>();
        Map<Long, Long> newGroupIds = new LinkedHashMap<>();
        for (Map<String, Object> group : groups) {
            long requestedId = number(group.get("groupId"));
            long savedId = saveGroup(group);
            savedGroupIds.add(savedId);
            if (requestedId <= 0) newGroupIds.put(requestedId, savedId);
        }
        var existingGroupIds = jdbc.queryForList("select group_id from plm_system_notification_group where deleted_flag=0", Long.class);
        for (long id : existingGroupIds) if (!savedGroupIds.contains(id)) {
            jdbc.update("update plm_system_notification_group set deleted_flag=1,updated_at=now(),updated_by=? where group_id=?",
                    access.actor().username(), id);
        }

        List<Map<String, Object>> events = objectList(input.get("events"), "通知事件配置格式无效");
        for (Map<String, Object> event : events) {
            remapNewGroupIds(event, newGroupIds);
            saveEvent(event, savedGroupIds);
        }
        migrateLegacyGroups();
        return settings();
    }

    public Map<String, Object> testPrivate(long userId) {
        access.requireAdministrator();
        var target = accountDingtalkId(userId);
        var global = globalSettings();
        String title = "PLM 钉钉机器人私信测试";
        String message = "通知机器人私信连接测试成功。";
        try {
            robot.sendPrivate(text(global.get("robot_code")), text(global.get("robot_client_id")),
                    decrypt(global.get("robot_client_secret_ciphertext")), target, title, message);
            recordTest("dingtalk_personal", userId, null, title, message, "sent", null);
            return Map.of("sent", true, "message", "钉钉机器人私信已发送");
        } catch (RuntimeException failure) {
            recordTest("dingtalk_personal", userId, null, title, message, "failed", safeFailure(failure));
            if (failure instanceof DingTalkRobotNotificationClient.DeliveryFailure deliveryFailure) {
                throw notificationTestFailure(deliveryFailure);
            }
            throw failure;
        }
    }

    public Map<String, Object> testGroup(long groupId, Map<String, Object> input) {
        access.requireAdministrator();
        var group = group(groupId);
        var accountIds = new ArrayList<>(numericIds(input.get("atUserIds")));
        accountIds.addAll(numericIds(readJson(group.get("fixed_at_user_ids"))));
        try {
            List<String> atIds = resolveDingtalkIds(accountIds, true);
            String title = "PLM 钉钉群机器人测试";
            String message = "通知群机器人连接测试成功。";
            robot.sendGroup(decrypt(group.get("webhook_ciphertext")), decrypt(group.get("sign_secret_ciphertext")), title, message, atIds);
            recordTest("dingtalk_group", null, groupId, title, message, "sent", null);
            return Map.of("sent", true, "message", "钉钉群机器人消息已发送");
        } catch (RuntimeException failure) {
            recordTest("dingtalk_group", null, groupId, "PLM 钉钉群机器人测试", "通知群机器人连接测试", "failed", safeFailure(failure));
            if (failure instanceof DingTalkRobotNotificationClient.DeliveryFailure deliveryFailure) {
                throw notificationTestFailure(deliveryFailure);
            }
            throw failure;
        }
    }

    private BusinessException notificationTestFailure(DingTalkRobotNotificationClient.DeliveryFailure failure) {
        int code = failure.uncertain() ? 50301 : 40001;
        return new BusinessException(code, failure.getMessage());
    }

    public Map<String, Object> deliveries() {
        access.requireAdministrator();
        return Map.of("items", jdbc.queryForList("""
                select n.notification_id as "notificationId",n.record_kind as "recordKind",n.module_key as "moduleKey",n.source_type as "sourceType",
                       n.event_type as "eventType",n.channel,n.recipient_user_id as "recipientUserId",
                       coalesce(u.display_name,u.username) as "recipientName",n.group_id as "groupId",
                       g.group_name as "groupName",n.title,n.message,
                       n.status,n.last_error as "lastError",n.attempt_count as "attemptCount",n.created_at as "createdAt",
                       n.updated_at as "updatedAt"
                  from plm_mold_approval_notification n
                  left join sys_user u on u.user_id=n.recipient_user_id
                  left join plm_system_notification_group g on g.group_id=n.group_id
                  where n.channel in ('dingtalk_personal','dingtalk_group')
                  order by n.notification_id desc limit 100
                """));
    }

    @Transactional
    public void retry(long notificationId) {
        access.requireAdministrator();
        int changed = jdbc.update("""
                update plm_mold_approval_notification
                   set status='queued',attempt_count=0,last_error=null,retry_requested=true,next_attempt_at=now(),updated_at=now()
                 where notification_id=? and record_kind='event' and channel in ('dingtalk_personal','dingtalk_group')
                   and status in ('failed','pending_review')
                """, notificationId);
        if (changed != 1) throw invalid("当前通知不处于可重试状态");
    }

    public Map<String, Object> inbox() {
        long userId = access.actorId();
        return Map.of("items", jdbc.queryForList("""
                select notification_id as "notificationId",module_key as "moduleKey",source_type as "sourceType",
                       instance_id as "instanceId",event_type as "eventType",title,message,status,
                       created_at as "createdAt",read_at as "readAt"
                  from plm_mold_approval_notification
                 where channel='plm' and recipient_user_id=?
                 order by notification_id desc limit 200
                """, userId));
    }

    public Map<String, Object> unreadCount() {
        long userId = access.actorId();
        Integer count = jdbc.queryForObject("""
                select count(*)
                  from plm_mold_approval_notification
                 where channel='plm' and recipient_user_id=? and read_at is null
                """, Integer.class, userId);
        return Map.of("count", count == null ? 0 : count);
    }

    public Map<String, Object> moldApprovalInbox() {
        long userId = access.actorId();
        return Map.of("items", jdbc.queryForList("""
                select notification_id as "notificationId",module_key as "moduleKey",source_type as "sourceType",
                       instance_id as "instanceId",event_type as "eventType",title,message,status,
                       created_at as "createdAt",read_at as "readAt"
                  from plm_mold_approval_notification
                 where channel='plm' and module_key=? and recipient_user_id=?
                 order by notification_id desc limit 200
                """, MODULE_MOLD_APPROVAL, userId));
    }

    @Transactional
    public void markRead(long notificationId) {
        jdbc.update("update plm_mold_approval_notification set read_at=coalesce(read_at,now()) where notification_id=? and channel='plm' and recipient_user_id=?",
                notificationId, access.actorId());
    }

    @Transactional
    public void enqueueMoldApproval(long instanceId, String sourceType, String eventCode, String eventKey,
                                    String title, String message, long applicantId, List<Long> approverIds) {
        if (!SOURCES.contains(sourceType) || !EVENT_CODES.contains(eventCode)) return;
        List<Long> safeApprovers = approverIds == null ? List.of() : approverIds;
        enqueueEvent(MODULE_MOLD_APPROVAL, sourceType, eventCode, instanceId + ":" + eventKey,
                title, message, Map.of("applicant", List.of(applicantId), "approver", safeApprovers, "cc", safeApprovers), instanceId);
    }

    @Transactional
    public void enqueueEvent(String moduleKey, String sourceType, String eventCode, String eventKey,
                             String title, String message, Map<String, List<Long>> audienceUsers) {
        enqueueEvent(moduleKey, sourceType, eventCode, eventKey, title, message, audienceUsers, null);
    }

    private void enqueueEvent(String moduleKey, String sourceType, String eventCode, String eventKey,
                              String title, String message, Map<String, List<Long>> audienceUsers, Long instanceId) {
        if (text(eventKey).isBlank() || text(title).isBlank() || text(title).length() > 256) throw invalid("通知事件内容无效");
        migrateLegacyEventSettings();
        migrateLegacyGroups();
        var global = globalSettings();
        if (!Boolean.TRUE.equals(global.get("enabled"))) return;
        var rows = jdbc.queryForList("select settings_json from plm_system_notification_event where module_key=? and source_type=? and event_code=?",
                moduleKey, sourceType, eventCode);
        if (rows.size() != 1) return;
        JsonNode settings = readJson(rows.get(0).get("settings_json"));
        Map<String, List<Long>> recipientsByAudience = audienceUsers == null ? Map.of() : audienceUsers;
        var recipients = resolveAudienceIds(settings.path("system").path("recipients"), recipientsByAudience);
        if (Boolean.TRUE.equals(global.get("system_enabled")) && settings.path("system").path("enabled").asBoolean(false)) {
            for (long userId : recipients) insertNotification(instanceId, moduleKey, sourceType, eventCode, eventKey,
                    "plm", userId, null, List.of(), title, message, "sent", null);
        }

        recipients = resolveAudienceIds(settings.path("private").path("recipients"), recipientsByAudience);
        if (Boolean.TRUE.equals(global.get("robot_private_enabled")) && settings.path("private").path("enabled").asBoolean(false)) {
            for (long userId : recipients) insertNotification(instanceId, moduleKey, sourceType, eventCode, eventKey,
                    "dingtalk_personal", userId, null, List.of(), title, message, "queued", null);
        }

        JsonNode groupSettings = settings.path("group");
        if (!Boolean.TRUE.equals(global.get("robot_group_enabled")) || !groupSettings.path("enabled").asBoolean(false)) return;
        List<Long> mentionedUsers = resolveAudienceIds(groupSettings.path("atRecipients"), recipientsByAudience);
        var groupIds = numericIds(groupSettings.path("groupIds"));
        for (long groupId : groupIds) {
            var groupRows = jdbc.queryForList("select fixed_at_user_ids from plm_system_notification_group where group_id=? and enabled and deleted_flag=0", groupId);
            if (groupRows.size() != 1) continue;
            var allMentions = new LinkedHashSet<Long>(mentionedUsers);
            allMentions.addAll(numericIds(readJson(groupRows.get(0).get("fixed_at_user_ids"))));
            insertNotification(instanceId, moduleKey, sourceType, eventCode, eventKey, "dingtalk_group", null,
                    groupId, List.copyOf(allMentions), title, message, "queued", null);
        }
    }

    public void sendQueuedNotification(Map<String, Object> row) {
        String channel = text(row.get("channel"));
        if ("dingtalk_personal".equals(channel)) {
            long userId = number(row.get("recipient_user_id"));
            String userDingtalkId = accountDingtalkId(userId);
            var global = globalSettings();
            robot.sendPrivate(text(global.get("robot_code")), text(global.get("robot_client_id")),
                    decrypt(global.get("robot_client_secret_ciphertext")), userDingtalkId,
                    text(row.get("title")), text(row.get("message")));
            return;
        }
        if (!"dingtalk_group".equals(channel)) throw new IllegalStateException("通知渠道无效");
        long groupId = number(row.get("group_id"));
        var group = group(groupId);
        if (!Boolean.TRUE.equals(group.get("enabled"))) throw new DingTalkRobotNotificationClient.DeliveryFailure(false, "通知目标群已停用");
        List<String> atIds = resolveDingtalkIds(numericIds(readJson(row.get("mention_user_ids"))), true);
        robot.sendGroup(decrypt(group.get("webhook_ciphertext")), decrypt(group.get("sign_secret_ciphertext")),
                text(row.get("title")), text(row.get("message")), atIds);
    }

    private void migrateLegacyEventSettings() {
        var marker = jdbc.queryForList("select 1 from plm_system_notification_migration_item where migration_key=? and source_type='*' and event_code='*' and source_fingerprint='complete'",
                LEGACY_EVENT_MIGRATION);
        if (!marker.isEmpty()) return;
        boolean systemEnabled = false;
        boolean privateEnabled = false;
        boolean groupEnabled = false;
        for (String sourceType : SOURCES) {
            var workflows = jdbc.queryForList("""
                    select notification_settings from plm_mold_approval_workflow
                     where source_type=? and status='published' and default_flag and deleted_flag=0
                     order by version_no desc limit 1
                    """, sourceType);
            JsonNode legacy = workflows.isEmpty() ? json.createObjectNode() : readJson(workflows.get(0).get("notification_settings"));
            for (String eventCode : EVENT_CODES) {
                JsonNode old = legacy.path(eventCode);
                var migrated = json.createObjectNode();
                ObjectNode system = migrated.putObject("system");
                ArrayNode systemRecipients = system.putArray("recipients");
                addIfTrue(systemRecipients, old, "plmApprover", "approver");
                addIfTrue(systemRecipients, old, "plmApplicant", "applicant");
                system.put("enabled", !systemRecipients.isEmpty());
                ObjectNode personal = migrated.putObject("private");
                ArrayNode personalRecipients = personal.putArray("recipients");
                addIfTrue(personalRecipients, old, "dingtalkPersonalApprover", "approver");
                addIfTrue(personalRecipients, old, "dingtalkPersonalApplicant", "applicant");
                personal.put("enabled", !personalRecipients.isEmpty());
                ObjectNode group = migrated.putObject("group");
                group.put("enabled", old.path("dingtalkGroup").asBoolean(false));
                group.putArray("groupIds");
                group.putArray("atRecipients");
                systemEnabled |= system.path("enabled").asBoolean(false);
                privateEnabled |= personal.path("enabled").asBoolean(false);
                groupEnabled |= group.path("enabled").asBoolean(false);
                String name = eventName(eventCode);
                jdbc.update("""
                        insert into plm_system_notification_event(module_key,source_type,event_code,event_name,settings_json)
                        values(?,?,?,?,?::jsonb) on conflict(module_key,source_type,event_code) do nothing
                        """, MODULE_MOLD_APPROVAL, sourceType, eventCode, name, write(migrated));
            }
        }
        jdbc.update("""
                update plm_system_notification_settings
                   set system_enabled=?,robot_private_enabled=?,robot_group_enabled=?,updated_at=now()
                 where settings_id=1
                """, systemEnabled, privateEnabled, groupEnabled);
        jdbc.update("""
                insert into plm_system_notification_migration_item(migration_key,source_type,event_code,source_fingerprint)
                values(?,'*','*','complete') on conflict do nothing
                """, LEGACY_EVENT_MIGRATION);
    }

    private void migrateLegacyGroups() {
        if (!cipher.isConfigured()) return;
        var workflows = jdbc.queryForList("""
                select source_type,notification_settings from plm_mold_approval_workflow
                 where status='published' and default_flag and deleted_flag=0
                """);
        for (var workflow : workflows) {
            String sourceType = text(workflow.get("source_type"));
            JsonNode settings = readJson(workflow.get("notification_settings"));
            for (String eventCode : EVENT_CODES) {
                JsonNode legacy = settings.path(eventCode);
                String webhook = text(legacy.path("groupTarget").asText(""));
                if (!legacy.path("dingtalkGroup").asBoolean(false) || webhook.isBlank()) continue;
                try {
                    validateWebhook(webhook);
                } catch (IllegalArgumentException invalid) {
                    continue;
                }
                String fingerprint = cipher.fingerprint(webhook);
                Long groupId = findOrCreateLegacyGroup(webhook, fingerprint);
                int claimed = jdbc.update("""
                        insert into plm_system_notification_migration_item(migration_key,source_type,event_code,source_fingerprint)
                        values(?,?,?,?) on conflict do nothing
                        """, LEGACY_GROUP_MIGRATION, sourceType, eventCode, fingerprint);
                if (claimed == 0) continue;
                var rows = jdbc.queryForList("""
                        select settings_json from plm_system_notification_event
                         where module_key=? and source_type=? and event_code=?
                        """, MODULE_MOLD_APPROVAL, sourceType, eventCode);
                if (rows.size() != 1) continue;
                ObjectNode eventSettings = readJson(rows.get(0).get("settings_json")).deepCopy();
                ObjectNode groupSettings = eventSettings.path("group").isObject()
                        ? (ObjectNode) eventSettings.path("group") : eventSettings.putObject("group");
                groupSettings.put("enabled", true);
                ArrayNode ids = groupSettings.path("groupIds").isArray()
                        ? (ArrayNode) groupSettings.path("groupIds") : groupSettings.putArray("groupIds");
                boolean exists = false;
                for (JsonNode id : ids) if (id.asLong() == groupId) exists = true;
                if (!exists) ids.add(groupId);
                jdbc.update("update plm_system_notification_event set settings_json=?::jsonb,updated_at=now() where module_key=? and source_type=? and event_code=?",
                        write(eventSettings), MODULE_MOLD_APPROVAL, sourceType, eventCode);
            }
        }
    }

    private Long findOrCreateLegacyGroup(String webhook, String fingerprint) {
        var existing = jdbc.queryForList("select group_id from plm_system_notification_group where webhook_fingerprint=? and deleted_flag=0", Long.class, fingerprint);
        if (!existing.isEmpty()) return existing.get(0);
        var inserted = jdbc.queryForList("""
                insert into plm_system_notification_group(group_name,enabled,webhook_ciphertext,webhook_fingerprint)
                values(?,true,?,?)
                on conflict(webhook_fingerprint) where webhook_fingerprint is not null and deleted_flag=0 do nothing
                returning group_id
                """, Long.class, "历史开模审批群", cipher.encrypt(webhook), fingerprint);
        if (!inserted.isEmpty()) return inserted.get(0);
        return jdbc.queryForObject("select group_id from plm_system_notification_group where webhook_fingerprint=? and deleted_flag=0", Long.class, fingerprint);
    }

    private long saveGroup(Map<String, Object> input) {
        long id = number(input.get("groupId"));
        String name = text(input.get("groupName"));
        if (name.isBlank() || name.length() > 128) throw invalid("群机器人名称必填且不能超过128字");
        String webhook = text(input.get("webhook"));
        String signSecret = text(input.get("signSecret"));
        List<Long> fixedAt = numericIds(input.get("fixedAtUserIds"));
        validateAccounts(fixedAt);

        if (id > 0) {
            var rows = jdbc.queryForList("select webhook_ciphertext,sign_secret_ciphertext from plm_system_notification_group where group_id=? and deleted_flag=0", id);
            if (rows.size() != 1) throw invalid("通知群机器人不存在");
            var current = rows.get(0);
            String webhookCiphertext = Objects.toString(current.get("webhook_ciphertext"), null);
            String signCiphertext = Objects.toString(current.get("sign_secret_ciphertext"), null);
            String fingerprint = null;
            if (Boolean.TRUE.equals(input.get("clearWebhook"))) {
                webhookCiphertext = null;
                fingerprint = null;
            } else if (!webhook.isBlank()) {
                validateWebhook(webhook);
                webhookCiphertext = encrypt(webhook);
                fingerprint = cipher.fingerprint(webhook);
            } else {
                var fingerprintRows = jdbc.queryForList("select webhook_fingerprint from plm_system_notification_group where group_id=?", id);
                if (!fingerprintRows.isEmpty()) fingerprint = Objects.toString(fingerprintRows.get(0).get("webhook_fingerprint"), null);
            }
            if (Boolean.TRUE.equals(input.get("clearSignSecret"))) signCiphertext = null;
            else if (!signSecret.isBlank()) signCiphertext = encrypt(signSecret);
            if (fingerprint != null) {
                Long duplicate = jdbc.query("select group_id from plm_system_notification_group where webhook_fingerprint=? and group_id<>? and deleted_flag=0",
                        rs -> rs.next() ? rs.getLong(1) : null, fingerprint, id);
                if (duplicate != null) throw invalid("相同 Webhook 已配置为另一个通知群");
            }
            jdbc.update("""
                    update plm_system_notification_group
                       set group_name=?,enabled=?,webhook_ciphertext=?,sign_secret_ciphertext=?,webhook_fingerprint=?,
                           fixed_at_user_ids=?::jsonb,updated_at=now(),updated_by=? where group_id=?
                    """, name, bool(input.get("enabled")), webhookCiphertext, signCiphertext, fingerprint,
                    write(fixedAt), access.actor().username(), id);
            return id;
        }

        if (webhook.isBlank()) throw invalid("新建通知群需要填写机器人 Webhook");
        validateWebhook(webhook);
        String webhookCiphertext = encrypt(webhook);
        String signCiphertext = signSecret.isBlank() ? null : encrypt(signSecret);
        return jdbc.queryForObject("""
                insert into plm_system_notification_group(group_name,enabled,webhook_ciphertext,sign_secret_ciphertext,
                    webhook_fingerprint,fixed_at_user_ids,updated_by)
                values(?,?,?,?,?,?::jsonb,?) returning group_id
                """, Long.class, name, bool(input.get("enabled")), webhookCiphertext, signCiphertext,
                cipher.fingerprint(webhook), write(fixedAt), access.actor().username());
    }

    private void saveEvent(Map<String, Object> input, Set<Long> allowedGroupIds) {
        String module = text(input.get("moduleKey"));
        String source = text(input.get("sourceType"));
        String code = text(input.get("eventCode"));
        String name = text(input.get("eventName"));
        if (!module.matches("[a-z][a-z0-9_]{1,63}") || !source.isEmpty() && !source.matches("[a-z][a-z0-9_-]{0,31}")
                || !code.matches("[a-z][a-z0-9_-]{1,63}")) {
            throw invalid("通知事件无效");
        }
        if (name.isBlank() || name.length() > 128) throw invalid("通知事件名称无效");
        JsonNode value = json.valueToTree(input.get("settings"));
        ObjectNode normalized = json.createObjectNode();
        normalized.set("system", normalizeChannel(value.path("system"), false));
        normalized.set("private", normalizeChannel(value.path("private"), false));
        JsonNode groupValue = value.path("group");
        ObjectNode group = json.createObjectNode().put("enabled", groupValue.path("enabled").asBoolean(false));
        ArrayNode groupIds = group.putArray("groupIds");
        for (long groupId : numericIds(groupValue.path("groupIds"))) {
            if (!allowedGroupIds.contains(groupId)) throw invalid("通知事件选择了不存在的群机器人");
            groupIds.add(groupId);
        }
        ArrayNode atRecipients = group.putArray("atRecipients");
        for (String recipient : audienceIds(groupValue.path("atRecipients"))) atRecipients.add(recipient);
        if (group.path("enabled").asBoolean(false) && groupIds.isEmpty()) throw invalid("启用群通知时至少选择一个目标群");
        normalized.set("group", group);
        jdbc.update("""
                insert into plm_system_notification_event(module_key,source_type,event_code,event_name,settings_json,updated_at,updated_by)
                values(?,?,?,?,?::jsonb,now(),?)
                on conflict(module_key,source_type,event_code) do update
                    set event_name=excluded.event_name,settings_json=excluded.settings_json,updated_at=now(),updated_by=excluded.updated_by
                """, module, source, code, name, write(normalized), access.actor().username());
    }

    @SuppressWarnings("unchecked")
    private void remapNewGroupIds(Map<String, Object> event, Map<Long, Long> newGroupIds) {
        Object rawSettings = event.get("settings");
        if (!(rawSettings instanceof Map<?, ?> root)) return;
        Object rawGroup = root.get("group");
        if (!(rawGroup instanceof Map<?, ?> group)) return;
        Object rawIds = group.get("groupIds");
        if (!(rawIds instanceof List<?> ids)) return;
        var remapped = new ArrayList<Long>();
        for (Object value : ids) {
            long requestedId = number(value);
            Long savedId = newGroupIds.get(requestedId);
            remapped.add(savedId == null ? requestedId : savedId);
        }
        ((Map<String, Object>) group).put("groupIds", remapped);
    }

    private ObjectNode normalizeChannel(JsonNode value, boolean enabledByDefault) {
        ObjectNode result = json.createObjectNode().put("enabled", value.path("enabled").asBoolean(enabledByDefault));
        ArrayNode recipients = result.putArray("recipients");
        for (String recipient : audienceIds(value.path("recipients"))) recipients.add(recipient);
        return result;
    }

    private void insertNotification(Long instanceId, String module, String sourceType, String event, String eventKey, String channel,
                                    Long recipient, Long groupId, List<Long> mentionUserIds,
                                    String title, String message, String status, String error) {
        String identity = eventKey + ":" + channel + ":" + (recipient == null ? "group-" + groupId : recipient);
        String dedupe = module + ":" + sourceType + ":" + event + ":" + cipher.fingerprint(identity);
        jdbc.update("""
                insert into plm_mold_approval_notification(instance_id,module_key,source_type,event_type,channel,
                    recipient_user_id,group_id,mention_user_ids,title,message,status,last_error,dedupe_key,sender_version)
                values(?,?,?, ?,?,?,?,?,?,?,?, ?,?,2) on conflict do nothing
                """, instanceId, module, sourceType, event, channel, recipient, groupId,
                write(mentionUserIds), title, clip(message, 2000), status, clip(error, 1000), dedupe);
    }

    private void recordTest(String channel, Long recipient, Long groupId, String title, String message, String status, String error) {
        jdbc.update("""
                insert into plm_mold_approval_notification(module_key,event_type,channel,recipient_user_id,group_id,
                    title,message,status,last_error,dedupe_key,sender_version,record_kind)
                values('notification_test','test',?,?,?,?,?,?,?, ?,2,'test')
                """, channel, recipient, groupId, title, message, status, clip(error, 1000), "notification-test:" + UUID.randomUUID());
    }

    private Map<String, Object> group(long groupId) {
        var rows = jdbc.queryForList("select group_id,group_name,enabled,webhook_ciphertext,sign_secret_ciphertext,fixed_at_user_ids from plm_system_notification_group where group_id=? and deleted_flag=0", groupId);
        if (rows.size() != 1) throw invalid("通知群机器人不存在");
        return rows.get(0);
    }

    private Map<String, Object> globalSettings() {
        return jdbc.queryForMap("select * from plm_system_notification_settings where settings_id=1");
    }

    private String accountDingtalkId(long userId) {
        var rows = jdbc.queryForList("""
                select nullif(btrim(p.dingtalk_user_id),'') as id,coalesce(nullif(btrim(u.display_name),''),u.username) as name
                  from sys_user u left join plm_pilot_account p on p.user_id=u.user_id
                 where u.user_id=? and u.status='active' and u.deleted_flag=0
                """, userId);
        if (rows.size() != 1) throw invalid("通知收件账号不存在或已停用");
        String id = text(rows.get(0).get("id"));
        if (id.isBlank()) throw invalid("账号“" + text(rows.get(0).get("name")) + "”尚未绑定钉钉 UserID");
        return id;
    }

    private List<String> resolveDingtalkIds(List<Long> userIds, boolean requireAll) {
        if (userIds.isEmpty()) return List.of();
        var rows = jdbc.queryForList("""
                select u.user_id as "userId",nullif(btrim(p.dingtalk_user_id),'') as "dingtalkUserId",
                       coalesce(nullif(btrim(u.display_name),''),u.username) as name
                  from sys_user u left join plm_pilot_account p on p.user_id=u.user_id
                 where u.user_id in (%s) and u.status='active' and u.deleted_flag=0
                """.formatted(String.join(",", java.util.Collections.nCopies(userIds.size(), "?"))), userIds.toArray());
        var ids = new ArrayList<String>();
        var found = new LinkedHashSet<Long>();
        var missing = new ArrayList<String>();
        for (var row : rows) {
            long id = number(row.get("userId"));
            found.add(id);
            String dingtalkId = text(row.get("dingtalkUserId"));
            if (dingtalkId.isBlank()) missing.add(text(row.get("name")));
            else ids.add(dingtalkId);
        }
        for (long userId : userIds) if (!found.contains(userId)) missing.add("账号#" + userId);
        if (requireAll && !missing.isEmpty()) throw new DingTalkRobotNotificationClient.DeliveryFailure(false,
                "以下通知人员未绑定钉钉 UserID：" + String.join("、", missing));
        return ids;
    }

    private void validateAccounts(List<Long> ids) {
        if (ids.isEmpty()) return;
        int count = jdbc.queryForObject("""
                select count(distinct u.user_id)
                  from sys_user u join plm_pilot_account p on p.user_id=u.user_id
                 where u.user_id in (%s) and u.status='active' and u.deleted_flag=0
                   and nullif(btrim(p.dingtalk_user_id),'') is not null
                """.formatted(String.join(",", java.util.Collections.nCopies(ids.size(), "?"))), Integer.class, ids.toArray());
        if (count != ids.size()) throw invalid("固定 @ 人员中包含不存在、已停用或未绑定钉钉 UserID 的账号");
    }

    private void validateWebhook(String value) {
        try {
            URI uri = URI.create(value.trim());
            if (!"https".equalsIgnoreCase(uri.getScheme()) || !"oapi.dingtalk.com".equalsIgnoreCase(uri.getHost())
                    || uri.getPort() != -1 && uri.getPort() != 443
                    || !"/robot/send".equals(uri.getRawPath()) || uri.getRawQuery() == null
                    || !uri.getRawQuery().matches("access_token=[A-Za-z0-9_-]+")
                    || uri.getUserInfo() != null || uri.getFragment() != null) throw new IllegalArgumentException();
        } catch (IllegalArgumentException invalid) {
            throw invalid("钉钉群机器人 Webhook 必须是官方 HTTPS 机器人地址");
        }
    }

    private long countPendingLegacyGroups() {
        long expected = 0;
        var workflows = jdbc.queryForList("select notification_settings from plm_mold_approval_workflow where status='published' and default_flag and deleted_flag=0");
        for (var workflow : workflows) {
            JsonNode settings = readJson(workflow.get("notification_settings"));
            for (String eventCode : EVENT_CODES) if (settings.path(eventCode).path("dingtalkGroup").asBoolean(false)
                    && !text(settings.path(eventCode).path("groupTarget").asText("")).isBlank()) expected++;
        }
        if (expected == 0) return 0;
        long migrated = jdbc.queryForObject("select count(*) from plm_system_notification_migration_item where migration_key=?", Long.class, LEGACY_GROUP_MIGRATION);
        return Math.max(0, expected - migrated);
    }

    private List<Long> resolveAudienceIds(JsonNode audience, Map<String, List<Long>> audienceUsers) {
        var ids = new LinkedHashSet<Long>();
        for (String value : audienceIds(audience)) {
            List<Long> users = audienceUsers.get(value);
            if (users != null) ids.addAll(users);
        }
        return List.copyOf(ids);
    }

    private List<String> audienceIds(JsonNode value) {
        var result = new ArrayList<String>();
        if (!value.isArray()) return result;
        for (JsonNode item : value) {
            String audience = item.asText("");
            if (audience.matches("[a-z][a-z0-9_-]{1,31}") && !result.contains(audience)) result.add(audience);
        }
        return result;
    }

    private List<Long> numericIds(Object value) {
        JsonNode node = value instanceof JsonNode jsonNode ? jsonNode : json.valueToTree(value);
        var result = new LinkedHashSet<Long>();
        if (node != null && node.isArray()) {
            for (JsonNode item : node) if (item.canConvertToLong() && item.asLong() > 0) result.add(item.asLong());
        } else if (value instanceof Number number && number.longValue() > 0) result.add(number.longValue());
        return List.copyOf(result);
    }

    private List<Map<String, Object>> objectList(Object value, String message) {
        JsonNode node = json.valueToTree(value);
        if (node == null || !node.isArray()) throw invalid(message);
        var result = new ArrayList<Map<String, Object>>();
        for (JsonNode row : node) {
            if (!row.isObject()) throw invalid(message);
            result.add(json.convertValue(row, new com.fasterxml.jackson.core.type.TypeReference<>() {}));
        }
        return result;
    }

    private void addIfTrue(ArrayNode target, JsonNode source, String key, String value) {
        if (source.path(key).asBoolean(false)) target.add(value);
    }

    private String eventName(String code) {
        return switch (code) {
            case "task_assigned" -> "待办分派";
            case "node_result" -> "节点审批结果";
            case "final_result" -> "最终审批结果";
            case "sync_error" -> "外部同步异常";
            case "cc" -> "审批抄送";
            default -> code;
        };
    }

    private JsonNode readJson(Object value) {
        try {
            if (value instanceof JsonNode node) return node;
            if (value == null) return json.createObjectNode();
            return json.readTree(value.toString());
        } catch (Exception failure) {
            return json.createObjectNode();
        }
    }

    private String write(Object value) {
        try { return json.writeValueAsString(value); }
        catch (Exception failure) { throw new IllegalStateException("通知设置无法序列化", failure); }
    }

    private String encrypt(String value) {
        if (!cipher.isConfigured()) throw invalid("请先在服务端配置 APP_NOTIFICATION_ENCRYPTION_KEY，再保存钉钉机器人凭证");
        return cipher.encrypt(value);
    }

    private String decrypt(Object value) {
        if (value == null || text(value).isBlank()) return "";
        return cipher.decrypt(text(value));
    }

    private static boolean bool(Object value) { return Boolean.TRUE.equals(value); }
    private static long number(Object value) { return value instanceof Number number ? number.longValue() : Long.parseLong(text(value)); }
    private static String text(Object value) { return Objects.toString(value, "").trim(); }
    private static String blankToNull(String value) { return value == null || value.isBlank() ? null : value.trim(); }
    private static String clip(String value, int max) { String result = Objects.toString(value, ""); return result.length() <= max ? result : result.substring(0, max); }
    private static String safeFailure(Throwable failure) { return clip(Objects.toString(failure.getMessage(), "通知发送失败"), 1000); }
    private static BusinessException invalid(String message) { return new BusinessException(40001, message); }
}
