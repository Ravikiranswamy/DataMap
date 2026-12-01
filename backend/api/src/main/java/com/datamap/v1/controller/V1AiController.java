package com.datamap.v1.controller;

import com.datamap.v1.ai.V1AiAnalysisService;
import com.datamap.v1.ai.V1AiDtos;
import com.datamap.v1.storage.SessionStore;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Optional, consent-gated Gemini AI endpoints under /api/v1.
 * Placed in com.datamap.v1.controller so V1ExceptionHandler applies uniformly.
 */
@RestController
@RequestMapping("/api/v1")
public class V1AiController {

    private final V1AiAnalysisService aiAnalysisService;
    private final SessionStore sessionStore;

    public V1AiController(V1AiAnalysisService aiAnalysisService, SessionStore sessionStore) {
        this.aiAnalysisService = aiAnalysisService;
        this.sessionStore = sessionStore;
    }

    @GetMapping("/ai/status")
    public ResponseEntity<V1AiDtos.AiStatusResponse> getAiStatus() {
        return ResponseEntity.ok(aiAnalysisService.getStatus());
    }

    @GetMapping("/sessions/{sid}/ai")
    public ResponseEntity<V1AiDtos.AiSessionInsightsResponse> getSessionAiInsights(@PathVariable("sid") String sid) {
        V1AiDtos.AiSessionInsightsResponse body = aiAnalysisService.getSessionInsights(sid);
        String expiresAt = sessionStore.getActiveSessionOrThrow(sid).getExpiresAt().toString();
        return ResponseEntity.ok()
            .header("X-Session-Expires-At", expiresAt)
            .body(body);
    }

    @PostMapping("/sessions/{sid}/ai/analyze")
    public ResponseEntity<V1AiDtos.AiAnalysisResponse> analyzeWithAi(
        @PathVariable("sid") String sid,
        @RequestBody(required = false) V1AiDtos.AiAnalyzeRequest request
    ) {
        V1AiDtos.AiAnalysisResponse body = aiAnalysisService.analyze(sid, request);
        String expiresAt = sessionStore.getActiveSessionOrThrow(sid).getExpiresAt().toString();
        return ResponseEntity.ok()
            .header("X-Session-Expires-At", expiresAt)
            .body(body);
    }
}
