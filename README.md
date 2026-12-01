# DataMap — Privacy Risk Discovery, Linkage & Safe Release Platform

DataMap is a privacy-first spreadsheet scanner and minimizer built with **Java 21 + Spring Boot 4.1.3** over a **pure Java analysis engine** (`datamap-engine`), paired with a React/TypeScript frontend (`frontend/`). It implements **API Contract v1.0** across all 25 `/api/v1/**` endpoints while preserving legacy `/api/health`, `/api/scans`, and `/api/mask` endpoints.

---

## 1. Architecture Overview

```
Datamap/
├── backend/
│   ├── pom.xml                           # Multi-module parent (Java 21, Spring Boot 4.1.3, JUnit 5)
│   ├── engine/                           # Module 1: PURE Java Engine (zero Spring/HTTP/JPA deps)
│   │   └── src/main/java/com/datamap/engine/
│   │       ├── checksum/                 # Verhoeff D5 dihedral checksum validator
│   │       ├── detector/                 # Aadhaar, PAN, Mobile, Email detectors
│   │       ├── header/                   # HeaderMatcher (token + Levenshtein)
│   │       ├── masker/                   # Masker utilities (last-4 / generic masking)
│   │       ├── scoring/                  # Sampler & ConfidenceScorer
│   │       └── v1/                       # Contract v1.0 pure Java engines:
│   │           ├── V1DetectionEngine     # 1 finding/col, roll_number/pan/scheme clues, remarks hits
│   │           ├── V1LinkageAndRiskEngine # Directional join-key coverage, QI sets, k-groups
│   │           ├── V1ReplayEngine        # Live step-by-step Replay filter funnel
│   │           └── V1MinimizerAndVerifierEngine # Purpose Lock, transforms, k-refinement, verify
│   └── api/                              # Module 2: Spring Boot REST API + SessionStore + Metadata JPA
│       └── src/main/java/com/datamap/
│           ├── config/                   # WebConfig (FRONTEND_ORIGIN CORS), OpenApiConfig
│           └── v1/                       # Contract v1.0 controllers, services, filters, storage, JPA
├── docs/
│   ├── API_CONTRACT_V1.md                # Endpoint & error envelope summary
│   └── openapi.yaml                      # Exported OpenAPI 3.1 spec matching live /v3/api-docs.yaml
└── samples/
    ├── generate_synthetic_data.py        # Reproducible synthetic golden dataset generator
    ├── admissions.csv                    # f1: 400 rows x 10 cols
    ├── scholarships.csv                  # f2: 240 rows x 6 cols
    ├── placements.csv                    # f3: 120 rows x 10 cols
    ├── ground_truth.csv                  # 26 column expected findings
    └── ground_truth.json                 # Expected linkage, Replay T1 (400->70->24->4->1), risk metrics
```

### Dependency Rule
`datamap-api ---> datamap-engine` (pure Java with zero Spring/Servlet/JPA imports in `engine/`).

---

## 2. Privacy & Security Safeguards (SP-1 – SP-7)

- **SP-1 No Raw Values on Disk or in Database:** `spring.servlet.multipart.file-size-threshold=15MB` keeps uploads (`<=10 MB`) in memory only. `SessionStore` holds parsed tables exclusively in volatile RAM (`purgeAll()` zeroes byte arrays and clears rows on `DELETE /api/v1/sessions/{sid}` or 30-minute sliding expiry). PostgreSQL stores only metadata-only `release_receipts` (plus legacy scan summary metrics).
- **SP-2 No Raw Values in Logs or Errors:** HTTP request body logging, multipart debug logging, and Hibernate SQL parameter logging are disabled; exception messages never echo spreadsheet cell contents.
- **SP-3 Formula Injection Neutralization:** String cells starting with `=`, `+`, `-`, `@`, `\t`, or `\r` are prefixed with `'` on CSV export while numeric columns stay untouched.
- **SP-4 Strict Upload Validation:** Verifies actual UTF-8 CSV content and ZIP/OOXML structure, rejects `.xlsm` / `vbaProject.bin` macros, enforces zip-bomb uncompressed bounds, and caps files at 3 files, 10 MB, 200,000 rows, and 100 columns.
- **SP-7 Source Integrity & Honest Receipts:** Source SHA-256 is verified unchanged after export (`source.unchanged_after_export: true`), and every receipt lists both `tests_run` and `tests_not_run` with the explicit disclaimer: *"Results are tested estimates, not proof of anonymity."*

---

## 3. Running & Testing

### Regenerate Synthetic Golden Datasets
```powershell
python samples/generate_synthetic_data.py
```

### Run Full Backend Test Suite (74 Tests)
```powershell
cd backend
.\mvnw.cmd clean test
```
Runs **38** pure engine tests (`datamap-engine`) + **36** integration, benchmark, OpenAPI, `show_quasi_identifier_values=false`, and live-server SP-1..SP-7 privacy canary tests (`datamap-api`).

### Package & Run Executable JAR (Requires Java 21+)
```powershell
cd backend
.\mvnw.cmd package -DskipTests
java -jar api/target/datamap-0.0.1-SNAPSHOT.jar --spring.profiles.active=demo
```

Or with PostgreSQL configured via environment variables:
- `SPRING_DATASOURCE_URL` (default `jdbc:postgresql://localhost:5432/datamap`)
- `SPRING_DATASOURCE_USERNAME` (default `postgres`)
- `SPRING_DATASOURCE_PASSWORD` (default `postgres`)
- `FRONTEND_ORIGIN` (default `http://localhost:5173,http://localhost:3000,http://127.0.0.1:5173`)
- `DATAMAP_PRIVACY_SHOW_QUASI_IDENTIFIER_VALUES` (default `true`; maps via `datamap.privacy.show-quasi-identifier-values`)

OpenAPI / Swagger UI: `http://localhost:8080/swagger-ui.html` (and `/v3/api-docs`). See [docs/API_CONTRACT_V1.md](docs/API_CONTRACT_V1.md) and [docs/openapi.yaml](docs/openapi.yaml) for the complete `/api/v1/**` contract.

### Run Frontend (Next.js 16)
```powershell
cd frontend
npm install
npm run dev
```
Set `NEXT_PUBLIC_USE_MOCK_API=true` in `frontend/.env.local` to run in browser mock mode without a backend.

---

## 4. Optional Google Gemini AI Intelligence Layer

DataMap includes an **optional, consent-gated Gemini AI layer** inside `backend/api` (`com.datamap.v1.ai` + `V1AiController`) that complements the deterministic Java engines without replacing or altering them:

- **Feature A — Semantic Column Detection:** Interprets sanitized column headers (e.g., `citizen_reference`, `beneficiary_ref`, `emergency_contact`) and flags unverified `AI_SUGGESTION` candidates alongside deterministic findings.
- **Feature B — Privacy Explanations:** Translates deterministic scan findings, cross-file linkage, `k`-anonymity metrics, small equivalence groups, and Replay funnel narrowing into plain language using exact engine numbers.
- **Feature C — Advisory Recommendations:** Suggests column-level transforms mapped strictly to existing engine operations (`keep`, `drop`, `mask`, `generalize_number`, `generalize_date`, `merge_rare`) with privacy-improvement and utility-tradeoff notes. Recommendations are never auto-applied.

### Privacy & Security Controls for AI
- **Pure Engine Untouched:** `backend/engine` remains 100% pure Java with zero AI or HTTP dependencies.
- **Strict Metadata-Only Egress (`AiMetadataSanitizer`):** Sends only sanitized column labels (length-capped and scrubbed of embedded emails/phones/PAN/Aadhaar/USN/control chars), coarse data-type/null/uniqueness buckets, deterministic status codes, aggregated linkage/`k` metrics, and recipient enum presets.
- **Never Sent to Gemini:** Complete CSV/XLSX files, raw rows or cell values, Aadhaar/PAN/phone/email/USN values, masked samples, small-group values, row-level replay values, raw filenames, raw purpose text, session IDs, or API keys.
- **Disabled by Default & Explicit Consent:** AI is disabled unless `DATAMAP_AI_ENABLED=true` and `GEMINI_API_KEY` is provided on the backend. The frontend displays a consent dialog explaining external metadata processing before any request is sent.
- **Stateless & Validated:** Requests use the Gemini Interactions API (`POST /v1beta/interactions` by default, configurable via `GEMINI_API_VERSION`) with `store=false` and strict JSON-schema structured output validated in Java (`AiResponseValidator`). Cached AI results live only in `SessionStore` RAM and are invalidated on file changes and cleared on session expiry/deletion.
- **Resilient & Free-Tier Safe:** Enforces timeouts, request/response byte caps, transient 5xx retries, and per-session request quotas. Any Gemini outage or rate limit (`429`) surfaces a non-blocking banner while all deterministic scanning, linking, minimization, and release receipts continue working normally.

### AI Configuration (Backend Only — Never `NEXT_PUBLIC_*`)
See [.env.example](.env.example):
- `DATAMAP_AI_ENABLED` (default `false`)
- `GEMINI_API_KEY` (default empty; keep secret on backend)
- `GEMINI_MODEL` (default `gemini-4-hydrogen`)
- `DATAMAP_AI_STORE` (default `false`)
- `DATAMAP_AI_TIMEOUT_MS` (default `25000`), `DATAMAP_AI_MAX_RETRIES` (default `1`)
- `DATAMAP_AI_MAX_REQUEST_BYTES` (`32768`), `DATAMAP_AI_MAX_RESPONSE_BYTES` (`131072`), `DATAMAP_AI_MAX_REQUESTS_PER_SESSION` (`20`)

### AI Endpoints & Testing
- `GET /api/v1/ai/status` — AI availability, model, and shared/never-shared metadata policy
- `GET /api/v1/sessions/{sid}/ai` — Cached in-memory AI insights for the session
- `POST /api/v1/sessions/{sid}/ai/analyze` — On-demand consent-gated analysis (`SCAN`, `LINK_RISK`, `PURPOSE_RECOMMENDATIONS`)
- All AI unit, privacy-canary, and integration tests run with mocked `GeminiClient` / local `HttpServer` stubs — no live Gemini API key is required to run `cd backend && .\mvnw.cmd test` or `cd frontend && node --experimental-strip-types --test lib/datamap-api.test.mjs`.
- *Note: AI insights are advisory estimates based on sanitized metadata and are not proof of anonymity.*
