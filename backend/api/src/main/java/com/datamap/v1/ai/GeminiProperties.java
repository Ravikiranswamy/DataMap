package com.datamap.v1.ai;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Configuration properties for optional Google Gemini AI integration.
 * Disabled by default unless DATAMAP_AI_ENABLED=true and GEMINI_API_KEY is supplied.
 */
@Component
@ConfigurationProperties(prefix = "datamap.ai")
public class GeminiProperties {

    private boolean enabled = false;
    private String apiKey = "";
    private String model = "gemini-4-hydrogen";
    private String baseUrl = "https://generativelanguage.googleapis.com";
    private String apiVersion = "v1beta";
    private String apiRevision = "";
    private boolean store = false;
    private int timeoutMs = 30_000;
    private int maxRetries = 2;
    private int maxRequestBytes = 32_768;
    private int maxResponseBytes = 131_072;
    private int maxRequestsPerSession = 20;
    private String thinkingLevel = "low";
    private int maxOutputTokens = 32_768;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getApiKey() {
        return apiKey;
    }

    public void setApiKey(String apiKey) {
        this.apiKey = apiKey == null ? "" : apiKey.trim();
    }

    public String getModel() {
        return model;
    }

    public void setModel(String model) {
        this.model = (model == null || model.isBlank()) ? "gemini-4-hydrogen" : model.trim();
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = (baseUrl == null || baseUrl.isBlank())
            ? "https://generativelanguage.googleapis.com"
            : baseUrl.trim().replaceAll("/+$", "");
    }

    public String getApiVersion() {
        return apiVersion;
    }

    public void setApiVersion(String apiVersion) {
        this.apiVersion = (apiVersion == null || apiVersion.isBlank())
            ? "v1beta"
            : apiVersion.trim().replaceAll("^/+|/+$", "");
    }

    public String getApiRevision() {
        return apiRevision;
    }

    public void setApiRevision(String apiRevision) {
        this.apiRevision = apiRevision == null ? "" : apiRevision.trim();
    }

    public boolean isStore() {
        return store;
    }

    public void setStore(boolean store) {
        this.store = store;
    }

    public int getTimeoutMs() {
        return timeoutMs;
    }

    public void setTimeoutMs(int timeoutMs) {
        this.timeoutMs = Math.max(1_000, timeoutMs);
    }

    public int getMaxRetries() {
        return maxRetries;
    }

    public void setMaxRetries(int maxRetries) {
        this.maxRetries = Math.max(0, Math.min(3, maxRetries));
    }

    public int getMaxRequestBytes() {
        return maxRequestBytes;
    }

    public void setMaxRequestBytes(int maxRequestBytes) {
        this.maxRequestBytes = Math.max(2_048, maxRequestBytes);
    }

    public int getMaxResponseBytes() {
        return maxResponseBytes;
    }

    public void setMaxResponseBytes(int maxResponseBytes) {
        this.maxResponseBytes = Math.max(4_096, maxResponseBytes);
    }

    public int getMaxRequestsPerSession() {
        return maxRequestsPerSession;
    }

    public void setMaxRequestsPerSession(int maxRequestsPerSession) {
        this.maxRequestsPerSession = Math.max(1, maxRequestsPerSession);
    }

    public String getThinkingLevel() {
        return thinkingLevel;
    }

    public void setThinkingLevel(String thinkingLevel) {
        this.thinkingLevel = (thinkingLevel == null || thinkingLevel.isBlank()) ? "low" : thinkingLevel.trim();
    }

    public int getMaxOutputTokens() {
        return maxOutputTokens;
    }

    public void setMaxOutputTokens(int maxOutputTokens) {
        this.maxOutputTokens = Math.max(1_024, maxOutputTokens);
    }

    public boolean hasApiKey() {
        return apiKey != null && !apiKey.isBlank();
    }

    public boolean isOperational() {
        return enabled && hasApiKey();
    }
}
