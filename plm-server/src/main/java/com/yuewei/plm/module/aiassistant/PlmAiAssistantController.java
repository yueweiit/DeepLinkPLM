package com.yuewei.plm.module.aiassistant;

import com.yuewei.plm.common.util.RequestIdUtil;
import com.yuewei.plm.common.vo.ResponseVO;
import jakarta.servlet.http.HttpServletRequest;
import java.time.OffsetDateTime;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/ai-assistant")
public class PlmAiAssistantController {
    private final PlmAiAssistantService service;

    private Object ok(Object data, HttpServletRequest request) {
        return ResponseVO.success(data, RequestIdUtil.getRequestId(request), OffsetDateTime.now());
    }

    @GetMapping("/status")
    public Object status(HttpServletRequest request) { return ok(service.status(), request); }

    @GetMapping("/admin/config")
    public Object config(HttpServletRequest request) { return ok(service.config(), request); }

    @PutMapping("/admin/config")
    public Object saveConfig(@RequestBody PlmAiAssistantService.ConfigInput input, HttpServletRequest request) {
        return ok(service.saveConfig(input), request);
    }

    @PostMapping("/admin/config/test")
    public Object testModel(@RequestBody PlmAiAssistantService.ConfigInput input, HttpServletRequest request) {
        return ok(service.testModel(input), request);
    }

    @GetMapping("/conversations")
    public Object conversations(HttpServletRequest request) { return ok(service.conversations(), request); }

    @PostMapping("/conversations")
    public Object createConversation(HttpServletRequest request) { return ok(service.createConversation(), request); }

    @GetMapping("/conversations/{conversationId}/messages")
    public Object messages(@PathVariable UUID conversationId, HttpServletRequest request) {
        return ok(service.messages(conversationId), request);
    }

    @PostMapping("/conversations/{conversationId}/chat")
    public Object chat(@PathVariable UUID conversationId, @RequestBody PlmAiAssistantService.ChatInput input,
                       HttpServletRequest request) {
        return ok(service.chat(conversationId, input), request);
    }

    @DeleteMapping("/conversations/{conversationId}")
    public Object deleteConversation(@PathVariable UUID conversationId, HttpServletRequest request) {
        service.deleteConversation(conversationId);
        return ok(java.util.Map.of("deleted", true), request);
    }

    @GetMapping("/admin/knowledge")
    public Object knowledge(HttpServletRequest request) { return ok(service.knowledge(), request); }

    @PostMapping("/admin/knowledge")
    public Object uploadKnowledge(@RequestPart("file") MultipartFile file, HttpServletRequest request) {
        return ok(service.uploadKnowledge(file), request);
    }

    @PutMapping("/admin/knowledge/{documentId}/publication")
    public Object publishKnowledge(@PathVariable UUID documentId, @RequestParam boolean published,
                                   HttpServletRequest request) {
        service.publishKnowledge(documentId, published);
        return ok(java.util.Map.of("published", published), request);
    }

    @DeleteMapping("/admin/knowledge/{documentId}")
    public Object deleteKnowledge(@PathVariable UUID documentId, HttpServletRequest request) {
        service.deleteKnowledge(documentId);
        return ok(java.util.Map.of("deleted", true), request);
    }

    @GetMapping("/admin/usage")
    public Object usage(HttpServletRequest request) { return ok(service.usage(), request); }

    @GetMapping("/admin/logs")
    public Object logs(@RequestParam(defaultValue = "1") int page,
                       @RequestParam(defaultValue = "50") int size, HttpServletRequest request) {
        return ok(service.logs(page, size), request);
    }
}
