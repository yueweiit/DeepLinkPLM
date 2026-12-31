package com.yuewei.plm.module.aiassistant;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuewei.plm.common.exception.BusinessException;
import com.yuewei.plm.module.moldsales.MoldSalesAnalyticsService;
import com.yuewei.plm.module.notification.NotificationSecretCipher;
import com.yuewei.plm.module.pilot.PilotAccessService;
import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

@Service
public class PlmAiAssistantService {
    public record ConfigInput(boolean enabled, String provider, String baseUrl, String model, String apiKey,
                              boolean clearApiKey, Double temperature, Integer maxTokens, Integer timeoutSeconds,
                              Integer retryCount, String systemPrompt, boolean enableKnowledge,
                              boolean enableSalesAnalytics) {}
    public record ChatInput(String message) {}
    private record Config(boolean enabled, String provider, String baseUrl, String model, String encryptedKey,
                          double temperature, int maxTokens, int timeoutSeconds, int retryCount,
                          String systemPrompt, boolean enableKnowledge, boolean enableSalesAnalytics) {}
    private record ModelReply(String content, int inputTokens, int outputTokens) {}
    private record KnowledgeContext(String text, List<Map<String, Object>> evidence) {}

    private static final Pattern SALES_WORDS = Pattern.compile("销量|卖得|卖了|卖的怎么样|卖得怎么样|卖得好吗|卖得好不好|好不好卖|销售情况|销售表现|销售如何|销量如何|销售|订单量|排行|排名|多少.*件|哪个.*(?:卖|销量|销售)|(?:颜色|型号|机型|产品).*(?:卖|销量|销售|多少|排行|表现|好卖|最好|最差|趋势|占比|热销|畅销|热卖)|(?:卖|销量|销售|多少|表现|好卖|最好|最差|趋势|占比|热销|畅销|热卖).*(?:颜色|型号|机型|产品)|合作.*(?:卖|销量|销售|表现)|自有.*(?:卖|销量|销售|表现)");
    private static final Pattern MODEL_CODE_REFERENCE = Pattern.compile("(?:型号|机型)\\s*(?:代码|编码|编号)\\s*[:：]?\\s*([0-9]{4})");
    private static final Pattern SHORT_MODEL_VERSION = Pattern.compile("(?<![0-9])([0-9]{1,2})(?![0-9])");
    private static final ObjectMapper HISTORY_JSON = new ObjectMapper();
    private static final String DEFAULT_PROMPT = "你是 PLM 产品研发协同平台的 AI 助手。回答要清楚、简洁，涉及销量时只依据系统提供的统计结果，不推测缺失的产品、型号、颜色或订单身份。用户要求普通聊天时正常对话。";
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final PilotAccessService access;
    private final NotificationSecretCipher cipher;
    private final MoldSalesAnalyticsService analytics;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();

    public PlmAiAssistantService(JdbcTemplate jdbc, ObjectMapper json, PilotAccessService access,
                                 NotificationSecretCipher cipher, MoldSalesAnalyticsService analytics) {
        this.jdbc = jdbc;
        this.json = json;
        this.access = access;
        this.cipher = cipher;
        this.analytics = analytics;
    }

    public Map<String, Object> status() {
        requireAssistantUse();
        Config config = readConfig();
        return Map.of("enabled", config.enabled(), "enableKnowledge", config.enableKnowledge(),
            "enableSalesAnalytics", config.enableSalesAnalytics(), "modelConfigured", !config.model().isBlank(),
            "apiKeyConfigured", config.encryptedKey() != null && !config.encryptedKey().isBlank());
    }

    public Map<String, Object> config() {
        access.requireAdministrator();
        Config config = readConfig();
        return Map.ofEntries(Map.entry("enabled", config.enabled()), Map.entry("provider", config.provider()),
            Map.entry("baseUrl", config.baseUrl()), Map.entry("model", config.model()),
            Map.entry("apiKeyConfigured", config.encryptedKey() != null && !config.encryptedKey().isBlank()),
            Map.entry("temperature", config.temperature()), Map.entry("maxTokens", config.maxTokens()),
            Map.entry("timeoutSeconds", config.timeoutSeconds()), Map.entry("retryCount", config.retryCount()),
            Map.entry("systemPrompt", config.systemPrompt()), Map.entry("enableKnowledge", config.enableKnowledge()),
            Map.entry("enableSalesAnalytics", config.enableSalesAnalytics()));
    }

    public Map<String, Object> testModel() {
        return testModel(null);
    }

    public Map<String, Object> testModel(ConfigInput input) {
        access.requireAdministrator();
        Config config = input == null ? readConfig() : testConfig(input);
        if (config.model().isBlank() || config.encryptedKey() == null || config.encryptedKey().isBlank()) return Map.of("ok", false, "message", "请先填写模型地址、模型名称和密钥");
        long startedAt = System.nanoTime();
        try {
            var response = complete(config, systemPrompt(config, null), List.of(Map.of("role", "user", "content", "请只回复：PLM AI 助手连接成功")));
            long duration = Duration.ofNanos(System.nanoTime() - startedAt).toMillis();
            writeLog(null, "config_test", config, response.inputTokens(), response.outputTokens(), duration, true, null, Map.of());
            return Map.of("ok", true, "message", "模型调用测试成功");
        } catch (Exception failure) {
            long duration = Duration.ofNanos(System.nanoTime() - startedAt).toMillis();
            writeLog(null, "config_test", config, 0, 0, duration, false, "MODEL_CALL_FAILED", Map.of());
            return Map.of("ok", false, "message", "模型调用失败，请检查模型地址、模型名称、密钥和服务端网络");
        }
    }

    private Config testConfig(ConfigInput input) {
        Config saved = readConfig();
        String provider = text(input.provider()).trim();
        if (!List.of("openai-compatible", "anthropic", "responses").contains(provider)) throw invalid("模型提供方无效");
        String baseUrl = text(input.baseUrl()).trim();
        String model = text(input.model()).trim();
        if (baseUrl.isBlank() || model.isBlank()) throw invalid("请填写模型地址和模型名称");
        if (!(baseUrl.startsWith("https://") || baseUrl.startsWith("http://"))) throw invalid("模型地址须使用 HTTP 或 HTTPS");
        double temperature = input.temperature() == null ? 0.2 : input.temperature();
        int maxTokens = input.maxTokens() == null ? 2048 : input.maxTokens();
        int timeout = input.timeoutSeconds() == null ? 60 : input.timeoutSeconds();
        int retries = input.retryCount() == null ? 0 : input.retryCount();
        if (!Double.isFinite(temperature) || temperature < 0 || temperature > 2) throw invalid("温度范围应为 0 到 2");
        if (maxTokens < 128 || maxTokens > 32768) throw invalid("输出长度范围应为 128 到 32768");
        if (timeout < 5 || timeout > 180) throw invalid("超时时间范围应为 5 到 180 秒");
        if (retries < 0 || retries > 3) throw invalid("重试次数范围应为 0 到 3");
        String encryptedKey;
        if (input.clearApiKey()) encryptedKey = "";
        else if (input.apiKey() != null && !input.apiKey().isBlank()) {
            if (!cipher.isConfigured()) throw invalid("请在服务端配置 APP_NOTIFICATION_ENCRYPTION_KEY 后再测试模型密钥");
            encryptedKey = cipher.encrypt(input.apiKey().trim());
        } else encryptedKey = saved.encryptedKey();
        String prompt = input.systemPrompt() == null ? DEFAULT_PROMPT : input.systemPrompt().trim();
        if (prompt.length() > 12000) throw invalid("系统提示词不能超过 12000 个字符");
        return new Config(input.enabled(), provider, baseUrl, model, encryptedKey, temperature, maxTokens, timeout,
            retries, prompt, input.enableKnowledge(), input.enableSalesAnalytics());
    }

    @Transactional
    public Map<String, Object> saveConfig(ConfigInput input) {
        access.requireAdministrator();
        if (input == null) throw invalid("配置不能为空");
        String provider = text(input.provider()).trim();
        if (!List.of("openai-compatible", "anthropic", "responses").contains(provider)) throw invalid("模型提供方无效");
        String baseUrl = text(input.baseUrl()).trim();
        String model = text(input.model()).trim();
        if (input.enabled() && (model.isBlank() || baseUrl.isBlank())) throw invalid("启用助手前请填写模型地址和模型名称");
        if (!baseUrl.isBlank() && !(baseUrl.startsWith("https://") || baseUrl.startsWith("http://"))) throw invalid("模型地址须使用 HTTP 或 HTTPS");
        double temperature = input.temperature() == null ? 0.2 : input.temperature();
        int maxTokens = input.maxTokens() == null ? 2048 : input.maxTokens();
        int timeout = input.timeoutSeconds() == null ? 60 : input.timeoutSeconds();
        int retries = input.retryCount() == null ? 0 : input.retryCount();
        if (!Double.isFinite(temperature) || temperature < 0 || temperature > 2) throw invalid("温度范围应为 0 到 2");
        if (maxTokens < 128 || maxTokens > 32768) throw invalid("输出长度范围应为 128 到 32768");
        if (timeout < 5 || timeout > 180) throw invalid("超时时间范围应为 5 到 180 秒");
        if (retries < 0 || retries > 3) throw invalid("重试次数范围应为 0 到 3");
        String systemPrompt = input.systemPrompt() == null ? DEFAULT_PROMPT : input.systemPrompt().trim();
        if (systemPrompt.length() > 12000) throw invalid("系统提示词不能超过 12000 个字符");
        String existingKey = readConfig().encryptedKey();
        String encryptedKey = null;
        String effectiveKey = existingKey;
        if (input.clearApiKey()) { encryptedKey = ""; effectiveKey = ""; }
        else if (input.apiKey() != null && !input.apiKey().isBlank()) {
            if (!cipher.isConfigured()) throw invalid("请在服务端配置 APP_NOTIFICATION_ENCRYPTION_KEY 后再保存模型密钥");
            encryptedKey = cipher.encrypt(input.apiKey().trim());
            effectiveKey = encryptedKey;
        }
        if (input.enabled() && (effectiveKey == null || effectiveKey.isBlank())) throw invalid("启用助手前请配置模型密钥");
        String operator = access.actor().username();
        jdbc.update("""
            insert into plm_ai_assistant_config(config_id,enabled,provider,base_url,model,api_key_ciphertext,temperature,
                max_tokens,timeout_seconds,retry_count,system_prompt,enable_knowledge,enable_sales_analytics,created_by,updated_by)
            values(1,?,?,?,?,?, ?,?,?,?,?,?,?,?,?)
            on conflict(config_id) do update set enabled=excluded.enabled,provider=excluded.provider,base_url=excluded.base_url,
                model=excluded.model,api_key_ciphertext=case when ? then null else coalesce(?,plm_ai_assistant_config.api_key_ciphertext) end,
                temperature=excluded.temperature,max_tokens=excluded.max_tokens,timeout_seconds=excluded.timeout_seconds,
                retry_count=excluded.retry_count,system_prompt=excluded.system_prompt,enable_knowledge=excluded.enable_knowledge,
                enable_sales_analytics=excluded.enable_sales_analytics,updated_at=now(),updated_by=excluded.updated_by
            """, input.enabled(), provider, baseUrl, model, encryptedKey, temperature, maxTokens, timeout, retries,
            systemPrompt, input.enableKnowledge(), input.enableSalesAnalytics(), operator, operator, input.clearApiKey(), encryptedKey);
        return config();
    }

    public List<Map<String, Object>> conversations() {
        requireAssistantUse();
        return jdbc.queryForList("select conversation_id as \"conversationId\",title,created_at as \"createdAt\",updated_at as \"updatedAt\" from plm_ai_assistant_conversation where user_id=? and deleted_at is null order by updated_at desc limit 100", access.actorId());
    }

    @Transactional
    public Map<String, Object> createConversation() {
        requireAssistantUse();
        UUID id = UUID.randomUUID();
        jdbc.update("insert into plm_ai_assistant_conversation(conversation_id,user_id,title) values(?,?,?)", id, access.actorId(), "新对话");
        return Map.of("conversationId", id, "title", "新对话");
    }

    public Map<String, Object> messages(UUID conversationId) {
        requireAssistantUse();
        requireConversation(conversationId);
        var messages = jdbc.queryForList("select message_id as \"messageId\",role,content,capability,evidence::text as evidence,created_at as \"createdAt\" from plm_ai_assistant_message where conversation_id=? and user_id=? order by message_id", conversationId, access.actorId());
        for (var message : messages) try { message.put("evidence", json.readTree(text(message.get("evidence")))); } catch (Exception ignored) { message.put("evidence", json.createArrayNode()); }
        return Map.of("conversationId", conversationId, "messages", messages);
    }

    public void deleteConversation(UUID conversationId) {
        requireAssistantUse();
        int changed = jdbc.update("update plm_ai_assistant_conversation set deleted_at=now(),updated_at=now() where conversation_id=? and user_id=? and deleted_at is null", conversationId, access.actorId());
        if (changed != 1) throw denied("会话不存在或未获授权");
    }

    public Map<String, Object> chat(UUID conversationId, ChatInput input) {
        requireAssistantUse();
        if (conversationId == null || input == null || input.message() == null || input.message().isBlank()) throw invalid("请输入消息");
        String question = input.message().trim();
        if (question.length() > 12000) throw invalid("单条消息不能超过 12000 个字符");
        requireConversation(conversationId);
        Config config = readConfig();
        if (!config.enabled()) throw denied("PLM AI 助手尚未启用");
        if (config.model().isBlank() || config.encryptedKey() == null || config.encryptedKey().isBlank()) throw invalid("AI 助手模型尚未配置完整");
        long startedAt = System.nanoTime();
        int inputTokens = 0;
        int outputTokens = 0;
        String capability = "chat";
        try {
            jdbc.update("insert into plm_ai_assistant_message(conversation_id,user_id,role,content,capability) values(?,?,'user',?,?)", conversationId, access.actorId(), question, "chat");
            var history = jdbc.queryForList("select role,content,capability,evidence::text as evidence from plm_ai_assistant_message where conversation_id=? and user_id=? order by message_id desc limit 20", conversationId, access.actorId());
            var orderedHistory = new ArrayList<Map<String, Object>>(history);
            java.util.Collections.reverse(orderedHistory);
            var evidence = new ArrayList<Map<String, Object>>();
            String answer;
            boolean salesQuestion = looksLikeSalesQuestion(question);
            boolean hasSalesContext = hasSalesContext(orderedHistory);
            Map<String, Object> salesOptions = config.enableSalesAnalytics()
                && (salesQuestion || shouldInspectSalesFollowUp(question, orderedHistory, hasSalesContext))
                ? analytics.options() : null;
            if (config.enableSalesAnalytics() && (salesQuestion || isSalesFollowUp(question, orderedHistory, salesOptions))) {
                capability = "sales_analytics";
                if (salesOptions == null) salesOptions = analytics.options();
                var planReply = salesPlan(config, question, orderedHistory, salesOptions);
                inputTokens += planReply.inputTokens(); outputTokens += planReply.outputTokens();
                MoldSalesAnalyticsService.Query query = parseSalesPlan(planReply.content());
                query = applyKnownModel(query, question, orderedHistory, salesOptions);
                query = applyColorFollowUp(query, question, orderedHistory);
                query = applySalesFollowUpContext(query, question, orderedHistory, salesOptions);
                var result = analytics.query(query);
                @SuppressWarnings("unchecked") List<Map<String, Object>> statisticsRows = (List<Map<String, Object>>) result.get("rows");
                BigDecimal totalQuantity = statisticsRows.stream().map(row -> number(row.get("quantity"), 0)).reduce(BigDecimal.ZERO, BigDecimal::add);
                String dataContext = "已按用户权限执行的 PLM 销量统计结果。查询条件、全量精确合计和排序靠前的明细如下。明细最多展示前 40 行，精确合计覆盖全部结果。\n"
                    + json.writeValueAsString(Map.of("query", query, "rowCount", statisticsRows.size(), "totalQuantity", totalQuantity,
                        "requestedModels", selectedModelDetails(query.modelCodes(), salesOptions),
                        "topRows", statisticsRows.stream().limit(40).toList()));
                String analysisPrompt = systemPrompt(config, null) + "\n\n销量分析规则：回答当前问题，只依据本轮查询结果。续问也要先按上下文重新查询，不要求用户重复说明或再次提醒查询。总件数必须使用 totalQuantity，不能把 topRows 的数量相加当作总数。用户问颜色整体表现时，说明颜色名称、件数和统计范围。用户要求与全部颜色比较时，按各颜色结果比较。零结果时说明本轮实际使用的筛选条件和没有匹配记录，不要把数字单独猜成颜色或型号。如果按上下文补全了短型号问法，明确说明对应的型号名称和编码。结论简洁，使用规范 Markdown 标题、列表和表格，不输出原始 Markdown 标记作为普通文本。\n\n" + dataContext;
                var reply = complete(config, analysisPrompt, orderedHistory);
                answer = reply.content(); inputTokens += reply.inputTokens(); outputTokens += reply.outputTokens();
                evidence.add(Map.of("type", "sales_statistics", "source", query.source(), "startDate", text(query.startDate()), "endDate", text(query.endDate()), "groupBy", query.groupBy(), "rowCount", statisticsRows.size(), "totalQuantity", totalQuantity, "query", query));
            } else {
                KnowledgeContext knowledge = config.enableKnowledge() ? knowledgeContext(question) : new KnowledgeContext("", List.of());
                if (!knowledge.evidence().isEmpty()) capability = "knowledge";
                var reply = complete(config, systemPrompt(config, knowledge.text()), orderedHistory);
                answer = reply.content(); inputTokens += reply.inputTokens(); outputTokens += reply.outputTokens(); evidence.addAll(knowledge.evidence());
            }
            long duration = Duration.ofNanos(System.nanoTime() - startedAt).toMillis();
            jdbc.update("insert into plm_ai_assistant_message(conversation_id,user_id,role,content,capability,evidence) values(?,?,'assistant',?,?,?::jsonb)", conversationId, access.actorId(), answer, capability, json.writeValueAsString(evidence));
            jdbc.update("update plm_ai_assistant_conversation set title=case when title='新对话' then left(?,40) else title end,updated_at=now() where conversation_id=? and user_id=?", question, conversationId, access.actorId());
            writeLog(conversationId, capability, config, inputTokens, outputTokens, duration, true, null, Map.of("evidenceCount", evidence.size()));
            return Map.of("conversationId", conversationId, "role", "assistant", "content", answer, "capability", capability, "evidence", evidence);
        } catch (Exception failure) {
            long duration = Duration.ofNanos(System.nanoTime() - startedAt).toMillis();
            writeLog(conversationId, capability, config, inputTokens, outputTokens, duration, false, "MODEL_CALL_FAILED", Map.of());
            if (failure instanceof BusinessException business) throw business;
            throw new BusinessException(50001, "AI 助手调用失败，请检查模型配置或稍后重试");
        }
    }

    public Map<String, Object> knowledge() {
        access.requireAdministrator();
        var rows = jdbc.queryForList("select document_id as \"documentId\",file_name as \"fileName\",file_type as \"fileType\",status,uploaded_by as \"uploadedBy\",uploaded_at as \"uploadedAt\",updated_at as \"updatedAt\",length(extracted_text) as \"textLength\" from plm_ai_knowledge_document where deleted_at is null order by updated_at desc");
        return Map.of("documents", rows);
    }

    @Transactional
    public Map<String, Object> uploadKnowledge(MultipartFile file) {
        access.requireAdministrator();
        if (file == null || file.isEmpty()) throw invalid("请选择知识库文件");
        if (file.getSize() > 20L * 1024 * 1024) throw invalid("知识库文件不能超过 20 MB");
        String fileName = Objects.requireNonNullElse(file.getOriginalFilename(), "").strip();
        if (fileName.isBlank() || fileName.length() > 255) throw invalid("文件名无效或过长");
        String extension = fileName.contains(".") ? fileName.substring(fileName.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT) : "";
        if (!List.of("txt", "md", "markdown", "pdf", "docx").contains(extension)) throw invalid("仅支持 TXT、Markdown、PDF 和 DOCX 文件");
        try {
            byte[] bytes = file.getBytes();
            String extracted = extract(extension, bytes).trim();
            if (extracted.isBlank()) throw invalid("文件中没有可读取的文本");
            if (extracted.length() > 500000) extracted = extracted.substring(0, 500000);
            String hash = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
            UUID id = UUID.randomUUID();
            String fileType = extension.equals("markdown") ? "md" : extension;
            jdbc.update("insert into plm_ai_knowledge_document(document_id,file_name,file_type,source_hash,extracted_text,uploaded_by,updated_by) values(?,?,?,?,?,?,?)", id, fileName, fileType, hash, extracted, access.actorId(), access.actorId());
            return Map.of("documentId", id, "fileName", fileName, "fileType", fileType, "status", "draft", "textLength", extracted.length());
        } catch (BusinessException failure) {
            throw failure;
        } catch (Exception failure) {
            throw new BusinessException(40001, "文件读取失败，请检查文件格式");
        }
    }

    @Transactional
    public void publishKnowledge(UUID documentId, boolean publish) {
        access.requireAdministrator();
        int changed = jdbc.update("update plm_ai_knowledge_document set status=?,updated_by=?,updated_at=now() where document_id=? and deleted_at is null", publish ? "published" : "draft", access.actorId(), documentId);
        if (changed != 1) throw denied("知识库文件不存在");
    }

    @Transactional
    public void deleteKnowledge(UUID documentId) {
        access.requireAdministrator();
        int changed = jdbc.update("update plm_ai_knowledge_document set deleted_at=now(),updated_at=now(),updated_by=? where document_id=? and deleted_at is null", access.actorId(), documentId);
        if (changed != 1) throw denied("知识库文件不存在");
    }

    public Map<String, Object> usage() {
        access.requireAdministrator();
        var totals = jdbc.queryForMap("select count(*) as calls,count(*) filter(where outcome='success') as successes,count(*) filter(where outcome='failed') as failures,coalesce(sum(input_tokens),0) as \"inputTokens\",coalesce(sum(output_tokens),0) as \"outputTokens\",coalesce(avg(duration_ms),0)::bigint as \"averageDurationMs\" from plm_ai_assistant_call_log");
        var byCapability = jdbc.queryForList("select capability,count(*) as calls,coalesce(sum(input_tokens+output_tokens),0) as tokens from plm_ai_assistant_call_log group by capability order by calls desc");
        return Map.of("totals", totals, "byCapability", byCapability);
    }

    public Map<String, Object> logs(int page, int size) {
        access.requireAdministrator();
        int safePage = Math.max(1, page), safeSize = Math.max(1, Math.min(100, size));
        long total = jdbc.queryForObject("select count(*) from plm_ai_assistant_call_log", Long.class);
        var rows = jdbc.queryForList("select log.call_id as \"callId\",log.user_id as \"userId\",coalesce(u.username,'') as username,log.capability,log.provider,log.model,log.input_tokens as \"inputTokens\",log.output_tokens as \"outputTokens\",log.duration_ms as \"durationMs\",log.outcome,log.error_code as \"errorCode\",log.detail,log.created_at as \"createdAt\" from plm_ai_assistant_call_log log left join sys_user u on u.user_id=log.user_id order by log.created_at desc,log.call_id desc limit ? offset ?", safeSize, (long) (safePage - 1) * safeSize);
        return Map.of("items", rows, "page", safePage, "size", safeSize, "totalElements", total);
    }

    private ModelReply salesPlan(Config config, String question, List<Map<String, Object>> conversationHistory,
                                 Map<String, Object> options) throws Exception {
        ObjectNode instruction = json.createObjectNode();
        instruction.put("task", "将用户问题转换成受控 PLM 销量查询条件。只返回 JSON 对象，不要 Markdown，不要 SQL。");
        instruction.put("shape", "{source:self|partner|all,startDate:YYYY-MM-DD或空,endDate:YYYY-MM-DD或空,productKeys:字符串数组,modelCodes:四位手机编码数组,colorKeys:颜色筛选键数组,groupBy:product/model/color数组}");
        instruction.set("allowedValues", json.valueToTree(options));
        instruction.put("question", question);
        instruction.put("currentDate", LocalDate.now(ZoneId.of("Asia/Shanghai")).toString());
        var priorConversation = new ArrayList<>(conversationHistory);
        if (!priorConversation.isEmpty()) {
            var last = priorConversation.get(priorConversation.size() - 1);
            if ("user".equals(text(last.get("role"))) && question.equals(text(last.get("content")))) priorConversation.remove(priorConversation.size() - 1);
        }
        instruction.set("priorConversation", json.valueToTree(priorConversation));
        instruction.put("defaultSource", "all");
        instruction.put("defaultGroupBy", "按问题需要选择，不要默认展开产品、型号、颜色全部组合");
        return complete(config, "你是 PLM 销量查询条件解析器。严格依据允许值映射产品、型号和颜色，颜色筛选键必须逐字使用允许值中的 filterKey。型号匹配同时查看型号名称、品牌加型号名称和别名，返回对应的四位型号编码。当前日期供‘本月’、‘今年’等日期范围换算。用户明确指代之前问题中的产品、型号、颜色或日期时，结合 priorConversation 延续条件；用户换了主题时使用当前问题。用户只问某个颜色整体卖得如何时，只按颜色汇总该颜色，不展开每个产品和型号。用户要求把该颜色和全部颜色比较时，清除颜色筛选条件并按颜色分组，保留之前明确的产品、型号、来源和日期条件。短追问‘统计全部的’应结合最近对话理解为移除刚才的颜色筛选，查询并比较全部颜色。只输出 JSON。", List.of(Map.of("role", "user", "content", instruction.toString())));
    }

    MoldSalesAnalyticsService.Query applyKnownModel(MoldSalesAnalyticsService.Query planned, String question,
                                                     List<Map<String, Object>> history,
                                                     Map<String, Object> options) {
        MoldSalesAnalyticsService.Query previous = previousSalesQuery(history);
        List<String> modelCodes = modelCodesInQuestion(question, options, history);
        if (modelCodes.isEmpty()) return planned;

        String lower = question.toLowerCase(Locale.ROOT);
        boolean sourceWasSpecified = lower.contains("合作") || lower.contains("自有")
            || lower.contains("全部来源") || lower.contains("所有来源");
        MoldSalesAnalyticsService.Query basis = previous == null ? planned : previous;
        List<String> colorKeys = hasColorReference(question, options) ? planned.colorKeys()
            : previous == null ? List.of() : basis.colorKeys();
        return new MoldSalesAnalyticsService.Query(
            planned.startDate().isBlank() ? basis.startDate() : planned.startDate(),
            planned.endDate().isBlank() ? basis.endDate() : planned.endDate(),
            previous != null && !sourceWasSpecified ? previous.source() : planned.source(),
            planned.productKeys().isEmpty() ? basis.productKeys() : planned.productKeys(),
            modelCodes,
            colorKeys,
            List.of("model"));
    }

    MoldSalesAnalyticsService.Query applySalesFollowUpContext(MoldSalesAnalyticsService.Query planned, String question,
                                                                List<Map<String, Object>> history,
                                                                Map<String, Object> options) {
        MoldSalesAnalyticsService.Query previous = previousSalesQuery(history);
        if (previous == null) return planned;

        List<String> dimensions = requestedDimensions(question);
        List<String> modelCodes = modelCodesInQuestion(question, options, history);
        String pendingQuestion = "";
        if (dimensions.isEmpty() && isStatsRetryQuestion(question)) {
            pendingQuestion = latestPendingDimensionQuestion(history, question);
            dimensions = requestedDimensions(pendingQuestion);
        }
        if (dimensions.isEmpty() && !isStatsRetryQuestion(question) && modelCodes.isEmpty()) return planned;

        boolean sourceWasSpecified = containsAny(question, "合作", "自有", "全部来源", "所有来源");
        boolean explicitDates = containsAny(question, "本月", "上个月", "上月", "本周", "上周", "今年", "去年", "最近", "近")
            || question.matches(".*20[0-9]{2}.*");
        boolean clearProducts = containsAny(question, "所有产品", "全部产品", "全部產品", "所有產品", "哪些产品", "哪几个产品", "什么产品", "哪些產品", "哪幾個產品", "什麼產品");
        boolean clearModels = containsAny(question, "所有型号", "全部型号", "所有机型", "全部机型", "所有型号的", "全部型号的");
        boolean clearColors = containsAny(question, "所有颜色", "全部颜色", "各个颜色", "其他颜色", "其它颜色", "别的颜色");
        boolean hasColorReference = hasColorReference(question, options);
        List<String> groupBy = dimensions.isEmpty() && !modelCodes.isEmpty() ? List.of("model")
            : dimensions.isEmpty() ? previous.groupBy() : dimensions;

        return new MoldSalesAnalyticsService.Query(
            explicitDates && !planned.startDate().isBlank() ? planned.startDate() : previous.startDate(),
            explicitDates && !planned.endDate().isBlank() ? planned.endDate() : previous.endDate(),
            sourceWasSpecified ? planned.source() : previous.source(),
            clearProducts ? List.of() : previous.productKeys(),
            clearModels ? List.of() : modelCodes.isEmpty() ? previous.modelCodes() : modelCodes,
            clearColors ? List.of() : hasColorReference ? planned.colorKeys() : previous.colorKeys(),
            groupBy);
    }

    MoldSalesAnalyticsService.Query parseSalesPlan(String content) {
        try {
            String normalized = content.trim().replaceAll("^```(?:json)?\\s*|\\s*```$", "");
            JsonNode plan = json.readTree(normalized);
            return new MoldSalesAnalyticsService.Query(plan.path("startDate").asText(""), plan.path("endDate").asText(""),
                plan.path("source").asText("all"), strings(plan.path("productKeys")), strings(plan.path("modelCodes")),
                strings(plan.path("colorKeys")), strings(plan.path("groupBy")).isEmpty() ? List.of("product", "model", "color") : strings(plan.path("groupBy")));
        } catch (Exception failure) {
            throw invalid("AI 没有解析出有效的销量统计条件，请换一种方式描述产品、型号或颜色");
        }
    }

    MoldSalesAnalyticsService.Query applyColorFollowUp(MoldSalesAnalyticsService.Query planned, String question,
                                                        List<Map<String, Object>> history) {
        MoldSalesAnalyticsService.Query previous = previousSalesQuery(history);
        String lower = question.toLowerCase(Locale.ROOT);
        boolean allColors = lower.contains("颜色") && (lower.contains("全部") || lower.contains("所有") || lower.contains("各个")
            || lower.contains("其他") || lower.contains("其它") || lower.contains("别的"));
        boolean allFollowUp = isAllResultsFollowUp(question) && previous != null
            && (previous.groupBy().contains("color") || !previous.colorKeys().isEmpty());
        if (allColors || allFollowUp) {
            var basis = previous == null ? planned : previous;
            return new MoldSalesAnalyticsService.Query(basis.startDate(), basis.endDate(), basis.source(), basis.productKeys(),
                basis.modelCodes(), List.of(), List.of("color"));
        }
        boolean colorPerformance = !planned.colorKeys().isEmpty()
            && (lower.contains("颜色") || lower.contains("color") || lower.contains("卖") || lower.contains("销量")
                || lower.contains("销售") || lower.contains("表现") || lower.contains("热销") || lower.contains("畅销"));
        if (!colorPerformance) return planned;
        var dimensions = new ArrayList<String>();
        boolean compareProducts = lower.contains("产品") && (lower.contains("所有") || lower.contains("全部")
            || lower.contains("各个") || lower.contains("每个") || lower.contains("分别") || lower.contains("哪些") || lower.contains("哪个"));
        boolean compareModels = (lower.contains("型号") || lower.contains("机型"))
            && (lower.contains("所有") || lower.contains("全部") || lower.contains("各个") || lower.contains("每个")
                || lower.contains("分别") || lower.contains("哪些") || lower.contains("哪个"));
        if (!planned.productKeys().isEmpty() || compareProducts) dimensions.add("product");
        if (!planned.modelCodes().isEmpty() || compareModels) dimensions.add("model");
        dimensions.add("color");
        return new MoldSalesAnalyticsService.Query(planned.startDate(), planned.endDate(), planned.source(), planned.productKeys(),
            planned.modelCodes(), planned.colorKeys(), dimensions);
    }

    private MoldSalesAnalyticsService.Query previousSalesQuery(List<Map<String, Object>> history) {
        for (int index = history.size() - 1; index >= 0; index--) {
            var message = history.get(index);
            if (!"assistant".equals(text(message.get("role"))) || !"sales_analytics".equals(text(message.get("capability")))) continue;
            try {
                JsonNode evidence = json.readTree(text(message.get("evidence")));
                for (JsonNode item : evidence) {
                    JsonNode query = item.path("query");
                    if (item.path("type").asText().equals("sales_statistics") && query.isObject()) {
                        return new MoldSalesAnalyticsService.Query(query.path("startDate").asText(""), query.path("endDate").asText(""),
                            query.path("source").asText("all"), strings(query.path("productKeys")), strings(query.path("modelCodes")),
                            strings(query.path("colorKeys")), strings(query.path("groupBy")));
                    }
                }
            } catch (Exception ignored) {
                return null;
            }
        }
        return null;
    }

    static boolean isSalesFollowUp(String question, List<Map<String, Object>> history) {
        return isSalesFollowUp(question, history, null);
    }

    static boolean isSalesFollowUp(String question, List<Map<String, Object>> history, Map<String, Object> options) {
        return hasSalesContext(history)
            && (isAllResultsFollowUp(question) || isStatsRetryQuestion(question)
                || !requestedDimensions(question).isEmpty()
                || isModelSalesFollowUp(question, options, history));
    }

    static boolean looksLikeSalesQuestion(String question) {
        return SALES_WORDS.matcher(question).find();
    }

    private static boolean hasSalesContext(List<Map<String, Object>> history) {
        return history.stream().anyMatch(message -> ("assistant".equals(text(message.get("role")))
                && "sales_analytics".equals(text(message.get("capability"))))
            || ("user".equals(text(message.get("role"))) && looksLikeSalesQuestion(text(message.get("content")))));
    }

    private static boolean isModelSalesFollowUp(String question, Map<String, Object> options,
                                                List<Map<String, Object>> history) {
        List<String> modelCodes = modelCodesInQuestion(question, options, history);
        if (modelCodes.isEmpty()) return false;
        if (looksLikeSalesQuestion(question) || containsAny(question, "呢", "怎么样", "如何", "好不好", "多少", "表现",
            "只要", "就要", "型号代码", "型号编码", "机型代码", "机型编码")) return true;
        String normalizedQuestion = normalizeModelText(question);
        return modelOptions(options).stream().filter(model -> modelCodes.contains(text(model.get("modelCode"))))
            .flatMap(model -> modelAliases(model).stream())
            .map(PlmAiAssistantService::normalizeModelText).anyMatch(normalizedQuestion::equals);
    }

    private static boolean shouldInspectSalesFollowUp(String question, List<Map<String, Object>> history,
                                                       boolean hasSalesContext) {
        if (!hasSalesContext) return false;
        if (isAllResultsFollowUp(question) || isStatsRetryQuestion(question) || !requestedDimensions(question).isEmpty()
            || MODEL_CODE_REFERENCE.matcher(text(question)).find()) return true;
        String trimmed = text(question).trim();
        if (trimmed.matches("(?is).*[a-z].*[0-9].*|.*[0-9].*[a-z].*")) return true;
        return !previousModelCodes(history).isEmpty() && trimmed.matches("^(?:那|那麼|那么)?[0-9]{1,2}(?:的)?(?:呢)?[？?。]?$");
    }

    private static List<String> modelCodesInQuestion(String question, Map<String, Object> options,
                                                      List<Map<String, Object>> history) {
        List<String> exactNames = modelCodesByName(question, options);
        if (!exactNames.isEmpty()) return exactNames;

        var explicitCodes = new LinkedHashSet<String>();
        var codeMatcher = MODEL_CODE_REFERENCE.matcher(text(question));
        while (codeMatcher.find()) {
            String code = codeMatcher.group(1);
            if (modelOptionHasCode(options, code)) explicitCodes.add(code);
        }
        if (!explicitCodes.isEmpty()) return List.copyOf(explicitCodes);
        List<String> familyCodes = modelCodesByExplicitFamilyVersion(question, options);
        return familyCodes.isEmpty() ? modelCodesByContextVersion(question, options, history) : familyCodes;
    }

    private static List<String> modelCodesByExplicitFamilyVersion(String question, Map<String, Object> options) {
        String normalizedQuestion = normalizeModelText(question);
        var matches = new LinkedHashSet<String>();
        for (Map<String, Object> model : modelOptions(options)) {
            String code = text(model.get("modelCode"));
            for (String alias : modelAliases(model)) {
                Matcher aliasVersion = SHORT_MODEL_VERSION.matcher(alias);
                if (!aliasVersion.find()) continue;
                String version = aliasVersion.group(1);
                String[] prefixWords = alias.substring(0, aliasVersion.start()).trim().split("\\s+");
                for (int firstWord = 0; firstWord < prefixWords.length; firstWord++) {
                    String prefix = normalizeModelText(String.join(" ", java.util.Arrays.copyOfRange(prefixWords, firstWord, prefixWords.length)));
                    if (prefix.length() >= 4 && normalizedQuestion.contains(prefix + version)) {
                        matches.add(code);
                        break;
                    }
                }
            }
        }
        return List.copyOf(matches);
    }

    private static List<Map<String, String>> selectedModelDetails(List<String> modelCodes, Map<String, Object> options) {
        return modelOptions(options).stream()
            .filter(model -> modelCodes.contains(text(model.get("modelCode"))))
            .map(model -> Map.of("modelCode", text(model.get("modelCode")), "modelName", text(model.get("modelName"))))
            .toList();
    }

    private static List<String> modelCodesByName(String question, Map<String, Object> options) {
        List<Map<String, Object>> models = modelOptions(options);
        if (models.isEmpty() || question == null || question.isBlank()) return List.of();
        String normalizedQuestion = normalizeModelText(question);
        int longestMatch = 0;
        var matchedCodes = new LinkedHashSet<String>();
        for (Map<String, Object> model : models) {
            String modelCode = text(model.get("modelCode"));
            if (!modelCode.matches("[0-9]{4}")) continue;
            for (String alias : modelAliases(model)) {
                String normalizedAlias = normalizeModelText(alias);
                if (normalizedAlias.length() < 3 || !normalizedQuestion.contains(normalizedAlias)) continue;
                if (normalizedAlias.length() > longestMatch) {
                    longestMatch = normalizedAlias.length();
                    matchedCodes.clear();
                }
                if (normalizedAlias.length() == longestMatch) matchedCodes.add(modelCode);
            }
        }
        return List.copyOf(matchedCodes);
    }

    private static List<Map<String, Object>> modelOptions(Map<String, Object> options) {
        Object rawModels = options == null ? null : options.get("models");
        if (!(rawModels instanceof List<?> models)) return List.of();
        var result = new ArrayList<Map<String, Object>>();
        for (Object rawModel : models) {
            if (!(rawModel instanceof Map<?, ?> model)) continue;
            var normalized = new LinkedHashMap<String, Object>();
            model.forEach((key, value) -> normalized.put(Objects.toString(key, ""), value));
            result.add(normalized);
        }
        return result;
    }

    private static List<String> modelAliases(Map<String, Object> model) {
        var aliases = new LinkedHashSet<String>();
        aliases.add(text(model.get("modelName")));
        aliases.addAll(stringValues(model.get("aliases")));
        return aliases.stream().filter(alias -> !alias.isBlank()).toList();
    }

    private static boolean modelOptionHasCode(Map<String, Object> options, String requestedCode) {
        return modelOptions(options).stream().anyMatch(model -> requestedCode.equals(text(model.get("modelCode"))));
    }

    private static List<String> modelCodesByContextVersion(String question, Map<String, Object> options,
                                                            List<Map<String, Object>> history) {
        Matcher requestedVersionMatcher = SHORT_MODEL_VERSION.matcher(text(question));
        if (!requestedVersionMatcher.find()) return List.of();
        String requestedVersion = requestedVersionMatcher.group(1);
        if (requestedVersionMatcher.find()) return List.of();

        List<String> referenceCodes = previousModelCodes(history);
        if (referenceCodes.isEmpty()) {
            for (int index = history.size() - 1; index >= 0; index--) {
                var message = history.get(index);
                if (!"user".equals(text(message.get("role"))) || text(message.get("content")).equals(question)) continue;
                referenceCodes = modelCodesByName(text(message.get("content")), options);
                if (!referenceCodes.isEmpty()) break;
            }
        }
        if (referenceCodes.isEmpty()) return List.of();

        var familyPrefixes = new LinkedHashSet<String>();
        for (Map<String, Object> model : modelOptions(options)) {
            if (!referenceCodes.contains(text(model.get("modelCode")))) continue;
            for (String alias : modelAliases(model)) {
                Matcher versionMatcher = SHORT_MODEL_VERSION.matcher(alias);
                if (!versionMatcher.find()) continue;
                String prefix = normalizeModelText(alias.substring(0, versionMatcher.start()));
                if (prefix.length() >= 5) familyPrefixes.add(prefix + requestedVersion);
            }
        }
        if (familyPrefixes.isEmpty()) return List.of();

        var matchedCodes = new LinkedHashSet<String>();
        for (Map<String, Object> model : modelOptions(options)) {
            for (String alias : modelAliases(model)) {
                String normalizedAlias = normalizeModelText(alias);
                if (familyPrefixes.stream().anyMatch(normalizedAlias::startsWith)) {
                    matchedCodes.add(text(model.get("modelCode")));
                    break;
                }
            }
        }
        return List.copyOf(matchedCodes);
    }

    private static List<String> previousModelCodes(List<Map<String, Object>> history) {
        MoldSalesAnalyticsService.Query previous = null;
        for (int index = history.size() - 1; index >= 0; index--) {
            var message = history.get(index);
            if (!"assistant".equals(text(message.get("role"))) || !"sales_analytics".equals(text(message.get("capability")))) continue;
            try {
                JsonNode evidence = HISTORY_JSON.readTree(text(message.get("evidence")));
                for (JsonNode item : evidence) {
                    JsonNode query = item.path("query");
                    if (item.path("type").asText().equals("sales_statistics") && query.isObject()) {
                        previous = new MoldSalesAnalyticsService.Query("", "", "all", List.of(), strings(query.path("modelCodes")), List.of(), List.of());
                        break;
                    }
                }
            } catch (Exception ignored) {
                return List.of();
            }
            if (previous != null) break;
        }
        if (previous != null && !previous.modelCodes().isEmpty()) return previous.modelCodes();
        return List.of();
    }

    private static List<String> requestedDimensions(String question) {
        String lower = text(question).toLowerCase(Locale.ROOT);
        var dimensions = new ArrayList<String>();
        if (containsAny(lower, "按产品", "按產品", "产品区分", "產品區分", "各产品", "各產品", "产品分别", "產品分別", "哪些产品", "哪几个产品", "什么产品", "哪些產品", "哪幾個產品", "什麼產品")) {
            dimensions.add("product");
        }
        if (containsAny(lower, "按型号", "按机型", "型号区分", "机型区分", "各型号", "各机型", "型号分别", "机型分别")) {
            dimensions.add("model");
        }
        if (containsAny(lower, "按颜色", "颜色区分", "各颜色", "颜色分别")) dimensions.add("color");
        return dimensions;
    }

    private static boolean isStatsRetryQuestion(String question) {
        String normalized = text(question).toLowerCase(Locale.ROOT).replaceAll("[\\s，。！？、,.!?]", "");
        return normalized.matches("^(查一下|查下|查一遍|重新查|重新统计|再查一下|再查|查查|统计一下|重新跑一下|执行查询)$");
    }

    private static String latestPendingDimensionQuestion(List<Map<String, Object>> history, String currentQuestion) {
        for (int index = history.size() - 1; index >= 0; index--) {
            var message = history.get(index);
            if ("assistant".equals(text(message.get("role"))) && "sales_analytics".equals(text(message.get("capability")))) break;
            if (!"user".equals(text(message.get("role"))) || currentQuestion.equals(text(message.get("content")))) continue;
            if (!requestedDimensions(text(message.get("content"))).isEmpty()) return text(message.get("content"));
        }
        return "";
    }

    private static boolean hasColorReference(String question, Map<String, Object> options) {
        String normalizedQuestion = normalizeModelText(question);
        for (Object rawColor : options == null ? List.of() : (List<?>) options.getOrDefault("colors", List.of())) {
            if (!(rawColor instanceof Map<?, ?> color)) continue;
            String name = normalizeModelText(text(color.get("colorName")));
            String code = normalizeModelText(text(color.get("colorCode")));
            if (name.length() >= 2 && normalizedQuestion.contains(name)) return true;
            if (code.length() == 2 && normalizedQuestion.contains(code)) return true;
        }
        return false;
    }

    private static boolean containsAny(String value, String... fragments) {
        for (String fragment : fragments) if (value.contains(fragment)) return true;
        return false;
    }

    private static List<String> stringValues(Object value) {
        if (!(value instanceof List<?> values)) return List.of();
        return values.stream().filter(Objects::nonNull).map(Object::toString).toList();
    }

    private static String normalizeModelText(String value) {
        return text(value).toLowerCase(Locale.ROOT)
            .replaceAll("[\\s\\p{Punct}，。！？、：；（）【】《》“”‘’]+", "");
    }

    private static boolean isAllResultsFollowUp(String question) {
        String normalized = question.toLowerCase(Locale.ROOT).replaceAll("[\\s，。！？、,.!?]", "");
        return normalized.matches("^(统计|查询|查|看看|看一下|对比|比较)?(全部|所有|整体|都)(的|颜色|产品|型号|机型|订单|销量)*(数据|销量|表现|排行|排名|呢|怎么样|吗)?$");
    }

    private KnowledgeContext knowledgeContext(String question) {
        var documents = jdbc.queryForList("select document_id as \"documentId\",file_name as \"fileName\",extracted_text as content from plm_ai_knowledge_document where status='published' and deleted_at is null order by updated_at desc limit 200");
        if (documents.isEmpty()) return new KnowledgeContext("", List.of());
        List<String> terms = terms(question);
        var matches = new ArrayList<Map<String, Object>>();
        for (var document : documents) {
            String content = text(document.get("content"));
            for (int offset = 0; offset < content.length(); offset += 1600) {
                String chunk = content.substring(offset, Math.min(content.length(), offset + 2000));
                String lower = chunk.toLowerCase(Locale.ROOT);
                int score = 0;
                for (String term : terms) if (!term.isBlank() && lower.contains(term.toLowerCase(Locale.ROOT))) score += Math.min(term.length(), 8);
                if (score > 0) matches.add(Map.of("score", score, "fileName", text(document.get("fileName")), "documentId", document.get("documentId"), "content", chunk));
            }
        }
        matches.sort(Comparator.<Map<String, Object>, Integer>comparing(row -> (Integer) row.get("score")).reversed());
        var evidence = new ArrayList<Map<String, Object>>();var excerpts = new ArrayList<String>();
        for (var match : matches.stream().limit(4).toList()) {
            String name = text(match.get("fileName"));String excerpt = text(match.get("content"));
            excerpts.add("【" + name + "】\n" + excerpt);
            evidence.add(Map.of("type", "knowledge", "documentId", match.get("documentId"), "fileName", name, "excerpt", excerpt));
        }
        return new KnowledgeContext(excerpts.isEmpty() ? "" : "已发布知识库检索片段。回答相关问题时优先依据这些内容，并说明资料来源。\n" + String.join("\n\n", excerpts), evidence);
    }

    private ModelReply complete(Config config, String system, List<Map<String, Object>> history) throws Exception {
        String apiKey = cipher.decrypt(config.encryptedKey());
        var messages = new ArrayList<Map<String, String>>();
        for (var message : history) messages.add(Map.of("role", text(message.get("role")), "content", text(message.get("content"))));
        return switch (config.provider()) {
            case "anthropic" -> anthropic(config, apiKey, system, messages);
            case "responses" -> responses(config, apiKey, system, messages);
            default -> openAi(config, apiKey, system, messages);
        };
    }

    private ModelReply openAi(Config config, String apiKey, String system, List<Map<String, String>> messages) throws Exception {
        ArrayNode input = json.createArrayNode();input.add(json.createObjectNode().put("role", "system").put("content", system));
        for (var row : messages) input.add(json.valueToTree(row));
        ObjectNode body = json.createObjectNode().put("model", config.model()).put("temperature", config.temperature()).put("max_tokens", config.maxTokens()).set("messages", input);
        JsonNode response = request(config, endpoint(config, "/chat/completions"), apiKey, "application/json", body, Map.of("Authorization", "Bearer " + apiKey));
        String content = response.path("choices").path(0).path("message").path("content").asText("");
        return reply(content, response);
    }

    private ModelReply anthropic(Config config, String apiKey, String system, List<Map<String, String>> messages) throws Exception {
        ObjectNode body = json.createObjectNode().put("model", config.model()).put("max_tokens", config.maxTokens()).put("temperature", config.temperature()).put("system", system);
        body.set("messages", json.valueToTree(messages.stream().filter(row -> !row.get("role").equals("system")).toList()));
        JsonNode response = request(config, endpoint(config, "/v1/messages"), apiKey, "application/json", body, Map.of("x-api-key", apiKey, "anthropic-version", "2023-06-01"));
        var text = new StringBuilder();for (JsonNode block : response.path("content")) if (block.path("type").asText().equals("text")) text.append(block.path("text").asText());
        return new ModelReply(text.toString(), response.path("usage").path("input_tokens").asInt(), response.path("usage").path("output_tokens").asInt());
    }

    private ModelReply responses(Config config, String apiKey, String system, List<Map<String, String>> messages) throws Exception {
        ObjectNode body = json.createObjectNode().put("model", config.model()).put("instructions", system).put("max_output_tokens", config.maxTokens()).put("temperature", config.temperature());
        body.set("input", json.valueToTree(messages.stream().filter(row -> !row.get("role").equals("system")).toList()));
        JsonNode response = request(config, endpoint(config, "/responses"), apiKey, "application/json", body, Map.of("Authorization", "Bearer " + apiKey));
        StringBuilder content = new StringBuilder();
        if (response.path("output_text").isTextual()) content.append(response.path("output_text").asText());
        else for (JsonNode item : response.path("output")) for (JsonNode block : item.path("content")) if (block.path("type").asText().contains("text")) content.append(block.path("text").asText());
        return reply(content.toString(), response);
    }

    private JsonNode request(Config config, URI uri, String key, String contentType, JsonNode body, Map<String, String> headers) throws Exception {
        Exception last = null;
        for (int attempt = 0; attempt <= config.retryCount(); attempt++) {
            try {
                HttpRequest.Builder builder = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(config.timeoutSeconds())).header("Content-Type", contentType).POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body), StandardCharsets.UTF_8));
                headers.forEach(builder::header);
                HttpResponse<String> response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                if (response.statusCode() < 200 || response.statusCode() >= 300) throw new IllegalStateException("provider_http_" + response.statusCode());
                return json.readTree(response.body());
            } catch (Exception failure) {
                last = failure;
            }
        }
        throw Objects.requireNonNull(last);
    }

    private URI endpoint(Config config, String path) {
        String base = config.baseUrl().trim().replaceAll("/+$", "");
        if (config.provider().equals("anthropic")) {
            if (base.isBlank()) base = "https://api.anthropic.com";
            return URI.create(base.endsWith("/v1") ? base + path.substring(3) : base + path);
        }
        if (base.isBlank()) base = "https://api.openai.com/v1";
        if (path.equals("/responses") && base.endsWith("/v1")) return URI.create(base + path);
        return URI.create(base + path);
    }

    private ModelReply reply(String content, JsonNode response) {
        JsonNode usage = response.path("usage");
        int input = usage.path("input_tokens").asInt(usage.path("prompt_tokens").asInt());
        int output = usage.path("output_tokens").asInt(usage.path("completion_tokens").asInt());
        return new ModelReply(content == null ? "" : content, input, output);
    }

    private String systemPrompt(Config config, String knowledge) {
        return (config.systemPrompt().isBlank() ? DEFAULT_PROMPT : config.systemPrompt()) + (knowledge == null || knowledge.isBlank() ? "" : "\n\n" + knowledge);
    }

    private Config readConfig() {
        var rows = jdbc.queryForList("select enabled,provider,base_url,model,api_key_ciphertext,temperature,max_tokens,timeout_seconds,retry_count,system_prompt,enable_knowledge,enable_sales_analytics from plm_ai_assistant_config where config_id=1");
        if (rows.isEmpty()) return new Config(false, "openai-compatible", "", "", null, 0.2, 2048, 60, 0, DEFAULT_PROMPT, true, true);
        var row = rows.get(0);
        return new Config(Boolean.TRUE.equals(row.get("enabled")), text(row.get("provider")), text(row.get("base_url")), text(row.get("model")), (String) row.get("api_key_ciphertext"), number(row.get("temperature"), 0.2).doubleValue(), number(row.get("max_tokens"), 2048).intValue(), number(row.get("timeout_seconds"), 60).intValue(), number(row.get("retry_count"), 0).intValue(), text(row.get("system_prompt")), Boolean.TRUE.equals(row.get("enable_knowledge")), Boolean.TRUE.equals(row.get("enable_sales_analytics")));
    }

    private void writeLog(UUID conversation, String capability, Config config, int inputTokens, int outputTokens, long duration, boolean success, String error, Map<String, Object> detail) {
        try {
            jdbc.update("insert into plm_ai_assistant_call_log(user_id,conversation_id,capability,provider,model,input_tokens,output_tokens,duration_ms,outcome,error_code,detail) values(?,?,?,?,?,?,?,?,?,?,?::jsonb)", access.actorId(), conversation, capability, config.provider(), config.model(), Math.max(0, inputTokens), Math.max(0, outputTokens), Math.max(0, duration), success ? "success" : "failed", error, json.writeValueAsString(detail));
        } catch (Exception ignored) {
            // A logging failure must not replace the assistant result or its safe user-facing error.
        }
    }

    private void requireConversation(UUID id) {
        if (id == null || jdbc.queryForObject("select count(*) from plm_ai_assistant_conversation where conversation_id=? and user_id=? and deleted_at is null", Integer.class, id, access.actorId()) != 1) throw denied("会话不存在或未获授权");
    }

    private void requireAssistantUse() {
        if (!access.actor().allPermissions() && !access.hasPermission("collaboration:view") && !access.hasPermission("partner:view")) throw denied("当前账号没有 AI 助手使用权限");
    }

    private static List<String> terms(String value) {
        var result = new java.util.LinkedHashSet<String>();
        for (String part : value.toLowerCase(Locale.ROOT).split("[^\\p{IsHan}a-z0-9]+")) if (part.length() > 1 && !part.matches("\\p{IsHan}+")) result.add(part);
        var chinese = Pattern.compile("[\\p{IsHan}]{2,}").matcher(value);
        while (chinese.find()) {
            String phrase = chinese.group();result.add(phrase);
            for (int length : List.of(2, 3)) for (int offset = 0; offset + length <= phrase.length() && result.size() < 500; offset++) result.add(phrase.substring(offset, offset + length));
        }
        return List.copyOf(result);
    }
    private static List<String> strings(JsonNode node) { var result = new ArrayList<String>();if (node.isArray()) for (JsonNode item : node) if (item.isTextual()) result.add(item.asText());return result; }
    private static java.math.BigDecimal number(Object value, double fallback) { try { return value == null ? java.math.BigDecimal.valueOf(fallback) : new java.math.BigDecimal(value.toString()); } catch (NumberFormatException failure) { return java.math.BigDecimal.valueOf(fallback); } }
    private static String extract(String extension, byte[] bytes) throws Exception {
        if (extension.equals("txt") || extension.equals("md") || extension.equals("markdown")) return new String(bytes, StandardCharsets.UTF_8);
        if (extension.equals("docx")) { try (var document = new XWPFDocument(new ByteArrayInputStream(bytes))) { var paragraphs = new ArrayList<String>();document.getParagraphs().forEach(paragraph -> paragraphs.add(paragraph.getText()));document.getTables().forEach(table -> table.getRows().forEach(row -> row.getTableCells().forEach(cell -> paragraphs.add(cell.getText()))));return String.join("\n", paragraphs); } }
        try (var document = Loader.loadPDF(bytes)) { return new PDFTextStripper().getText(document); }
    }
    private static String text(Object value) { return Objects.toString(value, ""); }
    private static BusinessException invalid(String message) { return new BusinessException(40001, message); }
    private static BusinessException denied(String message) { return new BusinessException(40103, message); }
}
