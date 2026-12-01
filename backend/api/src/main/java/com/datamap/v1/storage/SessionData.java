package com.datamap.v1.storage;

import com.datamap.v1.ai.V1AiDtos;
import com.datamap.v1.dto.V1Dtos;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

/**
 * In-memory session workspace holding uploaded files, analysis snapshots, and exports.
 * Never persisted as raw cell values to disk or PostgreSQL.
 */
public class SessionData {

    public static class StoredFile {
        private final String fileId;
        private final String name;
        private final String type;
        private final long sizeBytes;
        private final String sha256;
        private byte[] rawBytes;
        private final List<String> headers;
        private final List<String> originalNames;
        private final List<List<String>> rows;
        private final List<String> rowRefs;
        private final List<V1Dtos.FileWarning> warnings;

        public StoredFile(
            String fileId,
            String name,
            String type,
            long sizeBytes,
            String sha256,
            byte[] rawBytes,
            List<String> headers,
            List<String> originalNames,
            List<List<String>> rows,
            List<String> rowRefs,
            List<V1Dtos.FileWarning> warnings
        ) {
            this.fileId = fileId;
            this.name = name;
            this.type = type;
            this.sizeBytes = sizeBytes;
            this.sha256 = sha256;
            this.rawBytes = rawBytes;
            this.headers = headers;
            this.originalNames = originalNames;
            this.rows = rows;
            this.rowRefs = rowRefs;
            this.warnings = warnings;
        }

        public String getFileId() { return fileId; }
        public String getName() { return name; }
        public String getType() { return type; }
        public long getSizeBytes() { return sizeBytes; }
        public String getSha256() { return sha256; }
        public byte[] getRawBytes() { return rawBytes; }
        public List<String> getHeaders() { return headers; }
        public List<String> getOriginalNames() { return originalNames; }
        public List<List<String>> getRows() { return rows; }
        public List<String> getRowRefs() { return rowRefs; }
        public List<V1Dtos.FileWarning> getWarnings() { return warnings; }

        public V1Dtos.FileSummary toSummary() {
            List<V1Dtos.FileColumnMeta> cols = new ArrayList<>(headers.size());
            for (int i = 0; i < headers.size(); i++) {
                cols.add(new V1Dtos.FileColumnMeta(i + 1, headers.get(i), originalNames.get(i)));
            }
            return new V1Dtos.FileSummary(
                fileId,
                name,
                type,
                sizeBytes,
                sha256,
                rows.size(),
                headers.size(),
                cols,
                List.copyOf(warnings)
            );
        }

        public void purge() {
            if (rawBytes != null) {
                Arrays.fill(rawBytes, (byte) 0);
                rawBytes = null;
            }
            rows.clear();
        }
    }

    public static class StoredExport {
        private final V1Dtos.ExportResultResponse result;
        private final V1Dtos.ReleaseReceiptResponse receipt;
        private final String receiptHtml;
        private byte[] csvBytes;
        private final List<String> headers;
        private final List<List<String>> rows;

        public StoredExport(
            V1Dtos.ExportResultResponse result,
            V1Dtos.ReleaseReceiptResponse receipt,
            String receiptHtml,
            byte[] csvBytes,
            List<String> headers,
            List<List<String>> rows
        ) {
            this.result = result;
            this.receipt = receipt;
            this.receiptHtml = receiptHtml;
            this.csvBytes = csvBytes;
            this.headers = headers;
            this.rows = rows;
        }

        public V1Dtos.ExportResultResponse getResult() { return result; }
        public V1Dtos.ReleaseReceiptResponse getReceipt() { return receipt; }
        public String getReceiptHtml() { return receiptHtml; }
        public byte[] getCsvBytes() { return csvBytes; }
        public List<String> getHeaders() { return headers; }
        public List<List<String>> getRows() { return rows; }

        public void purge() {
            if (csvBytes != null) {
                Arrays.fill(csvBytes, (byte) 0);
                csvBytes = null;
            }
            rows.clear();
        }
    }

    private final String sessionId;
    private final Instant createdAt;
    private volatile Instant expiresAt;
    private SessionState state = SessionState.CREATED;
    private final ReentrantLock lock = new ReentrantLock();
    private int nextFileSeq = 1;
    private final Map<String, StoredFile> files = new LinkedHashMap<>();

    private V1Dtos.ScanResultResponse scanResult;
    private V1Dtos.LinkResultResponse linkResult;
    private V1Dtos.PurposeRequest purposeRequest;
    private V1Dtos.PurposeResponse purposeResponse;
    private final Map<String, StoredExport> exports = new LinkedHashMap<>();
    private boolean aiConsentGranted = false;
    private int aiRequestCount = 0;
    private final Map<String, V1AiDtos.AiAnalysisResponse> aiCache = new LinkedHashMap<>();

    public SessionData(String sessionId, Instant createdAt, Instant expiresAt) {
        this.sessionId = sessionId;
        this.createdAt = createdAt;
        this.expiresAt = expiresAt;
    }

    public String getSessionId() { return sessionId; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getExpiresAt() { return expiresAt; }
    public void setExpiresAt(Instant expiresAt) { this.expiresAt = expiresAt; }
    public SessionState getState() { return state; }
    public void setState(SessionState state) { this.state = state; }
    public ReentrantLock getLock() { return lock; }

    public String allocateFileId() {
        return "f" + (nextFileSeq++);
    }

    public Map<String, StoredFile> getFiles() { return files; }
    public V1Dtos.ScanResultResponse getScanResult() { return scanResult; }
    public void setScanResult(V1Dtos.ScanResultResponse scanResult) { this.scanResult = scanResult; }
    public V1Dtos.LinkResultResponse getLinkResult() { return linkResult; }
    public void setLinkResult(V1Dtos.LinkResultResponse linkResult) { this.linkResult = linkResult; }
    public V1Dtos.PurposeRequest getPurposeRequest() { return purposeRequest; }
    public void setPurposeRequest(V1Dtos.PurposeRequest purposeRequest) { this.purposeRequest = purposeRequest; }
    public V1Dtos.PurposeResponse getPurposeResponse() { return purposeResponse; }
    public void setPurposeResponse(V1Dtos.PurposeResponse purposeResponse) { this.purposeResponse = purposeResponse; }
    public Map<String, StoredExport> getExports() { return exports; }
    public boolean isAiConsentGranted() { return aiConsentGranted; }
    public void setAiConsentGranted(boolean aiConsentGranted) { this.aiConsentGranted = aiConsentGranted; }
    public int getAiRequestCount() { return aiRequestCount; }
    public void incrementAiRequestCount() { this.aiRequestCount++; }
    public Map<String, V1AiDtos.AiAnalysisResponse> getAiCache() { return aiCache; }

    public void clearDownstream() {
        this.scanResult = null;
        this.linkResult = null;
        this.purposeRequest = null;
        this.purposeResponse = null;
        for (StoredExport exp : exports.values()) {
            exp.purge();
        }
        this.exports.clear();
        this.aiCache.clear();
    }

    public NextStep computeNextStep() {
        return switch (state) {
            case CREATED, UPLOADED -> files.isEmpty() ? NextStep.UPLOAD_FILES : NextStep.SCAN;
            case SCANNED -> NextStep.LINK;
            case LINKED -> NextStep.SET_PURPOSE;
            case PURPOSE_SET -> NextStep.APPLY;
            case APPLIED, GONE -> NextStep.DONE;
        };
    }

    public List<V1Dtos.FileSummary> toFileSummaries() {
        return files.values().stream().map(StoredFile::toSummary).toList();
    }

    public void purgeAll() {
        state = SessionState.GONE;
        for (StoredFile sf : files.values()) {
            sf.purge();
        }
        files.clear();
        clearDownstream();
        this.aiConsentGranted = false;
        this.aiRequestCount = 0;
        this.aiCache.clear();
    }
}
