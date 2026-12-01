# DataMap API Contract v1.0 (Implemented Reference)

- **Machine-readable OpenAPI 3.1 specification:** [openapi.yaml](openapi.yaml) (exported from live Springdoc `/v3/api-docs.yaml`)
- **Base URL:** `/api/v1` (backward-compatible legacy routes `/api/health`, `/api/scans`, `/api/mask` remain intact)
- **Transport & Headers:** `snake_case` JSON, explicit `null` keys, `X-Request-Id`, `X-Session-Expires-At` (30 min sliding TTL), `Cache-Control: no-store`, and `FRONTEND_ORIGIN`-restricted CORS.
- **Privacy Guarantee (SP-1 – SP-7):** Uploaded spreadsheets and parsed rows live strictly in volatile in-memory session storage (`SessionStore`), never on disk (`spring.servlet.multipart.file-size-threshold=15MB`), never in logs, and never in PostgreSQL. PostgreSQL stores metadata-only `release_receipts` (plus legacy scan summary metrics).

---

## Endpoints Summary (All 25 Contract v1.0 Routes)

| # | Method | Path | State Required | Next State | Purpose |
|---|---|---|---|---|---|
| 1 | `GET` | `/api/v1/health` | — | — | Service, ruleset version (`sha256:...`), persistence status |
| 2 | `GET` | `/api/v1/config` | — | — | Limits, recipient types, `k` presets, QI visibility, persistence stores |
| 3 | `POST` | `/api/v1/sessions` | — | `CREATED` | Create isolated in-memory session (128-bit URL-safe `session_id`) |
| 4 | `GET` | `/api/v1/sessions/{sid}` | any | — | Rehydrate session snapshot & `next_step` |
| 5 | `DELETE` | `/api/v1/sessions/{sid}` | any | `GONE` | Immediately purge session bytes, rows, and exports from RAM |
| 6 | `POST` | `/api/v1/sessions/{sid}/files` | any | `UPLOADED` | Upload 1–3 CSV / single-sheet XLSX files (`<=10 MB`, macro/zip-bomb safe) |
| 7 | `GET` | `/api/v1/sessions/{sid}/files` | `CREATED` | — | List uploaded file summaries & column headers |
| 8 | `GET` | `/api/v1/sessions/{sid}/files/{fid}` | `UPLOADED` | — | Single uploaded file metadata |
| 9 | `DELETE` | `/api/v1/sessions/{sid}/files/{fid}` | `UPLOADED` | `UPLOADED`/`CREATED` | Remove file (clears downstream scan/link/purpose/exports) |
| 10 | `POST` | `/api/v1/sessions/{sid}/scan` | `UPLOADED` | `SCANNED` | Run pure Java Stage 2 detection (Verhoeff Aadhaar, PAN, Mobile, Email, Roll No, Free-Text) |
| 11 | `GET` | `/api/v1/sessions/{sid}/scan` | `SCANNED` | — | Re-read scan findings (one entry per column, cleared traps included) |
| 12 | `POST` | `/api/v1/sessions/{sid}/link` | `SCANNED` | `LINKED` | Discover cross-file join keys, QI sets, per-file & left-joined risk metrics |
| 13 | `GET` | `/api/v1/sessions/{sid}/link` | `LINKED` | — | Re-read linkage & risk result |
| 14 | `GET` | `/api/v1/sessions/{sid}/risk/rows` | `LINKED` | — | List riskiest rows (`?file_id=...&limit=1..100`) for Replay target picker |
| 15 | `POST` | `/api/v1/sessions/{sid}/replay` | `LINKED`, 2+ files | — | Live sequential filter funnel (`steps` + `final_pool_size` + disclaimer) |
| 16 | `PUT` | `/api/v1/sessions/{sid}/purpose` | `LINKED` | `PURPOSE_SET` | Declare recipient/purpose, evaluate blocking issues, propose transform plan |
| 17 | `GET` | `/api/v1/sessions/{sid}/purpose` | `PURPOSE_SET` | — | Re-read current Purpose Lock assessment |
| 18 | `POST` | `/api/v1/sessions/{sid}/exports` | `PURPOSE_SET` | `APPLIED` | Apply transform plan on a copy, write formula-safe CSV, re-scan/re-link, issue receipt |
| 19 | `GET` | `/api/v1/sessions/{sid}/exports` | `APPLIED` | — | List session exports (newest first) |
| 20 | `GET` | `/api/v1/sessions/{sid}/exports/{eid}` | `APPLIED` | — | Fetch export verification (`before_metrics`, `after_metrics`, `tests_run`, `tests_not_run`) |
| 21 | `GET` | `/api/v1/sessions/{sid}/exports/{eid}/download` | `APPLIED` | — | Download protected CSV with `X-Content-SHA256` & `X-DataMap-Verdict` |
| 22 | `GET` | `/api/v1/sessions/{sid}/exports/{eid}/receipt` | `APPLIED` | — | Fetch metadata-only Release Receipt (`?format=json` or `html` with strict CSP) |
| 23 | `GET` | `/api/v1/sessions/{sid}/files/{fid}/preview` | `LINKED` | — | Masked preview of uploaded file rows (`?limit=1..20`) |
| 24 | `GET` | `/api/v1/sessions/{sid}/exports/{eid}/preview` | `APPLIED` | — | Preview protected export rows (`?limit=1..20`) |
| 25 | `GET` | `/api/v1/receipts/{release_id}` | — | — | Retrieve persisted receipt after session deletion/expiry (`?format=json` or `html`) |

### Optional Gemini AI Intelligence Endpoints (Additive)

AI endpoints are disabled by default (`DATAMAP_AI_ENABLED=false`), require explicit user consent (`consent_granted: true`), operate strictly on sanitized metadata snapshots (never raw files or cell values), and never alter deterministic scan, linkage, k-anonymity, or release verdicts.

| # | Method | Path | State Required | Next State | Purpose |
|---|---|---|---|---|---|
| 26 | `GET` | `/api/v1/ai/status` | — | — | Report AI availability, configured model, stateless `store=false` flag, and shared/never-shared metadata lists |
| 27 | `GET` | `/api/v1/sessions/{sid}/ai` | any | — | Read cached in-memory AI insights & consent status for the active session |
| 28 | `POST` | `/api/v1/sessions/{sid}/ai/analyze` | `SCANNED` / `LINKED` | unchanged | Run consent-gated Gemini analysis (`SCAN`, `LINK_RISK`, or `PURPOSE_RECOMMENDATIONS`) on sanitized metadata |

Additional AI error codes (returned in the same `V1ErrorEnvelope`): `AI_DISABLED` (503), `AI_CONSENT_REQUIRED` (428), `AI_AUTH_FAILED` (502), `AI_MODEL_NOT_FOUND` (502), `AI_PROVIDER_INVALID_REQUEST` (502), `AI_PROVIDER_UNAVAILABLE` (503), `AI_RATE_LIMITED` (429), `AI_INVALID_RESPONSE` (502), `AI_REQUEST_TOO_LARGE` (413), `AI_ANALYSIS_FAILED` (502).

---

## Error Envelope (Section 8)

All `/api/v1/**` errors (including unmapped routes, wrong HTTP methods, malformed JSON, and oversized multipart payloads) return:

```json
{
  "code": "STATE_CONFLICT",
  "message": "Step requires state SCANNED but current state is UPLOADED.",
  "request_id": "req_8f2c1a904e1b",
  "details": { "required_state": "SCANNED", "current_state": "UPLOADED" }
}
```
