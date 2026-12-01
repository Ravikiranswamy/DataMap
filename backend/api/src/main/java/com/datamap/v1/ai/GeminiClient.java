package com.datamap.v1.ai;

import java.util.Map;

/**
 * Abstraction for calling Google Gemini with structured JSON output.
 */
public interface GeminiClient {

    /**
     * Sends a sanitized metadata payload and JSON Schema to Gemini and returns the raw JSON response string.
     */
    String generateStructuredJson(
        String systemInstruction,
        String userPayloadJson,
        Map<String, Object> responseJsonSchema
    );
}
