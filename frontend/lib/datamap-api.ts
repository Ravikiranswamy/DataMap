export type SessionState = 'CREATED' | 'UPLOADED' | 'SCANNED' | 'LINKED' | 'PURPOSE_SET' | 'APPLIED' | 'GONE'
export type Verdict = 'PASSED_TESTED_SCENARIOS' | 'NEEDS_CHANGES'
export type TransformOp = 'keep' | 'drop' | 'mask' | 'generalize_number' | 'generalize_date' | 'merge_rare'

export interface Health {
  status: string
  version: string
  ruleset_version: string
  persistence: 'ENABLED' | 'DISABLED' | 'DEGRADED'
}

export interface AppConfig {
  limits: {
    max_files: number
    max_file_bytes: number
    max_rows: number
    max_columns: number
    allowed_extensions: string[]
    session_ttl_minutes: number
    max_purpose_chars: number
    max_replay_facts: number
  }
  recipient_types: { id: string; preset: string }[]
  presets: { id: string; k: number }[]
  show_quasi_identifier_values: boolean
  persistence: {
    enabled: boolean
    stores: string[]
    never_stores: string[]
  }
}

export interface FileSummary {
  file_id: string
  name: string
  type: 'csv' | 'xlsx'
  size_bytes: number
  sha256: string
  row_count: number
  column_count: number
  columns: { ordinal: number; name: string; original_name: string | null }[]
  warnings: { code: string; detail: string }[]
}

export interface SessionSnapshot {
  session_id: string
  state: SessionState
  created_at: string
  expires_at: string
  next_step: string
  files: FileSummary[]
  progress: {
    scanned: boolean
    linked: boolean
    purpose_set: boolean
    export_count: number
  }
}

export interface Finding {
  file_id: string
  column: string
  ordinal: number
  flagged: boolean
  label: string
  confidence: 'high' | 'medium' | 'low' | null
  reasons: string[]
  explanation: string
  clues: { type: string; reveals: string[]; detail: string }[]
  hit_counts: Record<string, number> | null
  masked_sample: string | null
}

export interface ScanResult {
  state: 'SCANNED'
  scanned_at: string
  ruleset_version: string
  duration_ms: number
  summary: {
    files: number
    columns_scanned: number
    identifier_columns: number
    low_confidence_columns: number
    hidden_clues: number
  }
  findings: Finding[]
}

export interface LinkResult {
  state: 'LINKED'
  linked_at: string
  base_file_id: string
  join_keys: {
    join_key_id: string
    file_a: string
    col_a: string
    file_b: string
    col_b: string
    coverage_a_in_b: number
    coverage_b_in_a: number
    counts: { a_values: number; a_in_b: number; b_values: number; b_in_a: number }
    method: string
    qualifying_direction: string
    needs_review: boolean
    review_reasons: string[]
  }[]
  quasi_identifier_sets: { file_id: string; columns: string[] }[]
  risk: {
    small_group_limit: number
    results: {
      scope: string
      file_id: string | null
      qi_columns: string[]
      row_count: number
      group_count: number
      unique_rows: number
      unique_ratio: number
      k: number
      small_groups: { values: Record<string, string | null> | null; size: number }[]
    }[]
  }
}

export interface RiskRows {
  file_id: string
  qi_columns: string[]
  total_unique_rows: number
  rows: {
    row_ref: string
    group_size: number
    values: Record<string, string | null> | null
  }[]
}

export interface ReplayResult {
  target: { file_id: string; row_ref: string }
  base_file_id: string
  steps: { fact: string; pool_size: number; label: string | null }[]
  final_pool_size: number
  unique: boolean
  disclaimer: string
}

export interface Transform {
  column: string
  op: TransformOp
  params: Record<string, string | number>
  reason?: string
}

export interface IssueItem {
  check: string
  severity: 'blocking' | 'warning'
  column: string | null
  detail: string
}

export interface ReplayPoolEntry {
  row_ref: string
  pool_size: number | null
}

export interface MetricsSnapshot {
  row_count: number
  direct_identifier_columns: number
  retained_join_keys: number
  declared_set: string[]
  rows_unique_on_declared_set: number
  k: number
  replay_pools: ReplayPoolEntry[]
}

export interface PurposeResult {
  state: 'PURPOSE_SET'
  file_id: string
  preset: string
  k_threshold: number
  verdict: Verdict
  issues: IssueItem[]
  proposed_transforms: Transform[]
  before_metrics: MetricsSnapshot
}

export interface TestRunItem {
  id: string
  name: string
  result: 'PASS' | 'FAIL'
  detail: string
}

export interface TestNotRunItem {
  id: string
  name: string
  reason: string
}

export interface ExportResult {
  export_id: string
  created_at: string
  source_file_id: string
  filename: string
  format: 'csv'
  size_bytes: number
  row_count: number
  sha256: string
  verdict: Verdict
  failing_checks: IssueItem[]
  before_metrics: MetricsSnapshot
  after_metrics: MetricsSnapshot
  tests_run: TestRunItem[]
  tests_not_run: TestNotRunItem[]
  links: {
    download: string
    receipt: string
    receipt_html: string
  }
}

export interface Receipt {
  release_id: string
  created_at: string
  ruleset_version: string
  export: {
    filename: string
    format: 'csv'
    row_count: number
    sha256: string
  }
  source: {
    file_id: string
    name: string
    sha256: string
    unchanged_after_export: boolean
  }
  context: {
    recipient_type: string
    purpose_text: string
    preset: string
    k_threshold: number
  }
  fields_kept: {
    column: string
    op: TransformOp
    params: Record<string, string | number>
  }[]
  fields_removed: {
    column: string
    reason: string
  }[]
  before: MetricsSnapshot
  after: MetricsSnapshot
  tests_run: TestRunItem[]
  tests_not_run: TestNotRunItem[]
  verdict: Verdict
  failing_checks: IssueItem[]
  disclaimer: string
}

export interface PreviewResponse {
  file_id: string
  columns: { name: string; display: 'plain' | 'masked' }[]
  rows: { row_ref: string; cells: (string | null)[] }[]
}

export type AiScope = 'SCAN' | 'LINK_RISK' | 'PURPOSE_RECOMMENDATIONS'

export interface AiStatusResponse {
  enabled: boolean
  configured: boolean
  provider: string
  model: string
  store_disabled: boolean
  max_requests_per_session: number
  metadata_shared: string[]
  metadata_never_shared: string[]
  consent_notice: string
}

export interface AiAnalyzeRequest {
  scope: AiScope
  consent_granted?: boolean
  file_id?: string
  recipient_type?: string
  needed_fields?: string[]
  threshold_preset?: string
  replay?: {
    target: { file_id: string; row_ref: string }
    facts: string[]
  }
}

export interface SemanticColumnSuggestion {
  file_id: string
  column_ref: string
  column: string
  suggested_category:
    | 'POSSIBLE_PERSONAL_IDENTIFIER'
    | 'POSSIBLE_QUASI_IDENTIFIER'
    | 'POSSIBLE_SENSITIVE_ATTRIBUTE'
    | 'POSSIBLE_LINKING_KEY'
    | 'LIKELY_NON_SENSITIVE'
  confidence: 'HIGH' | 'MEDIUM' | 'LOW'
  reason: string
  recommended_action: 'REVIEW' | 'MASK' | 'GENERALIZE' | 'DROP' | 'KEEP'
  source: 'AI_SUGGESTION'
  verified: false
  deterministic_status: string
}

export interface AiColumnExplanation {
  file_id: string
  column_ref: string
  column: string
  explanation: string
}

export interface AiScanInsights {
  summary: string
  semantic_suggestions: SemanticColumnSuggestion[]
  column_explanations: AiColumnExplanation[]
  combination_risks: string[]
}

export interface AiLinkRiskInsights {
  linkage_summary: string
  k_anonymity_explanation: string
  small_groups_and_unique_rows_explanation: string
  replay_explanation: string | null
}

export interface AiTransformRecommendation {
  file_id: string
  column_ref: string
  column: string
  recommended_transform: TransformOp
  suggested_params: Record<string, string | number>
  priority: 'HIGH' | 'MEDIUM' | 'LOW'
  reason: string
  privacy_improvement: string
  utility_tradeoff: string
  advisory_only: true
}

export interface AiPurposeInsights {
  summary: string
  recommendations: AiTransformRecommendation[]
}

export interface AiAnalysisResponse {
  session_id: string
  scope: AiScope
  generated_at: string
  model: string
  cached: boolean
  consent_granted: boolean
  disclaimer: string
  scan_insights: AiScanInsights | null
  link_risk_insights: AiLinkRiskInsights | null
  purpose_insights: AiPurposeInsights | null
}

export interface AiSessionInsightsResponse {
  session_id: string
  consent_granted: boolean
  requests_used: number
  requests_remaining: number
  scan: AiAnalysisResponse | null
  link_risk: AiAnalysisResponse | null
  purpose_recommendations: AiAnalysisResponse | null
}

const configuredApiBaseUrl = process.env.NEXT_PUBLIC_API_BASE_URL?.trim().replace(/\/$/, '') || ''
const mockMode = process.env.NEXT_PUBLIC_USE_MOCK_API === 'true'
// When NEXT_PUBLIC_API_BASE_URL is unset, Next.js rewrites forward /api/v1/* cleanly to BACKEND_ORIGIN.
const apiRoot = `${configuredApiBaseUrl}/api/v1`

const mockFiles = new Map<string, FileSummary[]>()
const sessions = new Map<string, SessionSnapshot>()
const scans = new Map<string, ScanResult>()
const links = new Map<string, LinkResult>()
const purposes = new Map<string, PurposeResult>()
const exportsBySession = new Map<string, ExportResult[]>()
const receipts = new Map<string, Receipt>()
const aiConsent = new Map<string, boolean>()
const aiCache = new Map<string, { scan: AiAnalysisResponse | null; link_risk: AiAnalysisResponse | null; purpose_recommendations: AiAnalysisResponse | null }>()
let lastPurposeInput: {
  recipient_type: string
  purpose_text: string
  preset: string
  k_threshold: number
} = {
  recipient_type: 'external_research',
  purpose_text: 'Evaluate student support patterns across departments.',
  preset: 'research_body',
  k_threshold: 5,
}

const nowIso = () => new Date().toISOString()
const expire = () => new Date(Date.now() + 30 * 60_000).toISOString()
const delay = () => new Promise((resolve) => setTimeout(resolve, 250))
const id = () => `x_${Math.random().toString(36).slice(2, 12)}`

function error(code: string, message: string, status = 409): never {
  throw Object.assign(new Error(message), {
    code,
    status,
    request_id: `req_${Math.random().toString(36).slice(2, 9)}`,
  })
}

function ensureSession(sid: string) {
  const session = sessions.get(sid)
  if (!session || new Date(session.expires_at).getTime() < Date.now()) {
    error('SESSION_GONE', 'This session has expired. Start a fresh session to continue.', 404)
  }
  session.expires_at = expire()
  return session
}

function updateSession(sid: string, patch: Partial<SessionSnapshot>) {
  const s = ensureSession(sid)
  Object.assign(s, patch)
  return s
}

const benchmarkFiles = (): FileSummary[] => [
  {
    file_id: 'f1',
    name: 'admissions.csv',
    type: 'csv',
    size_bytes: 48213,
    sha256: '9c1d8a20e6bf0000',
    row_count: 400,
    column_count: 10,
    columns: [
      'usn',
      'student_name',
      'department',
      'batch',
      'gender',
      'category',
      'aadhaar_no',
      'application_no',
      'exam_seat_no',
      'mobile',
    ].map((name, i) => ({ ordinal: i + 1, name, original_name: null })),
    warnings: [],
  },
  {
    file_id: 'f2',
    name: 'scholarships.csv',
    type: 'csv',
    size_bytes: 31720,
    sha256: 'a1f40ce29b170000',
    row_count: 240,
    column_count: 6,
    columns: ['usn', 'department', 'scheme', 'amount_inr', 'pan_no', 'remarks'].map((name, i) => ({
      ordinal: i + 1,
      name,
      original_name: null,
    })),
    warnings: [],
  },
  {
    file_id: 'f3',
    name: 'placements.csv',
    type: 'csv',
    size_bytes: 22680,
    sha256: '4bb9c012b7ad0000',
    row_count: 120,
    column_count: 10,
    columns: [
      'usn',
      'contact_no',
      'email_id',
      'company',
      'package_lpa',
      'offer_date',
      'placement_code',
      'academic_year',
      'ref_id',
      'department',
    ].map((name, i) => ({ ordinal: i + 1, name, original_name: null })),
    warnings: [],
  },
]

const makeFindings = (): Finding[] => {
  const rows: Finding[] = []
  const flagged: Record<string, [string, Finding['confidence'], string[], string, Finding['clues']]> = {
    'f1:usn': [
      'roll_number',
      'high',
      ['header_hint', 'roll_number_regex'],
      'Roll number format found. The number itself encodes branch and batch.',
      [{ type: 'roll_number_encoding', reveals: ['branch', 'batch'], detail: 'Branch code and joining year can be decoded.' }],
    ],
    'f1:student_name': [
      'name',
      'low',
      ['header_hint'],
      'Header hint only; confirm before treating as a direct identifier.',
      [],
    ],
    'f1:aadhaar_no': [
      'aadhaar',
      'high',
      ['header_hint', 'valid_ratio_1.00', 'verhoeff_pass'],
      'Header matches and every sampled value passes the Aadhaar format and checksum.',
      [],
    ],
    'f1:mobile': [
      'phone',
      'high',
      ['header_hint', 'valid_ratio_1.00'],
      'Mobile phone column verified across sampled values.',
      [],
    ],
    'f2:usn': [
      'roll_number',
      'high',
      ['header_hint', 'roll_number_regex'],
      'Roll number format found.',
      [],
    ],
    'f2:scheme': [
      'none',
      null,
      ['scheme_keyword'],
      'Scheme names may imply a sensitive social category.',
      [{ type: 'implies_social_category', reveals: ['social_category'], detail: 'Scheme membership can imply a sensitive social category.' }],
    ],
    'f2:pan_no': [
      'pan',
      'high',
      ['header_hint', 'pan_pattern'],
      'PAN-like identifier detected; holder type and surname initial encoded.',
      [{ type: 'pan_holder_and_initial', reveals: ['holder_type', 'surname_initial'], detail: 'PAN exposes holder type and fifth-char initial.' }],
    ],
    'f2:remarks': [
      'free_text',
      'medium',
      ['free_text_scan'],
      'Free text contains phone numbers and email addresses.',
      [],
    ],
    'f3:usn': ['roll_number', 'high', ['header_hint', 'roll_number_regex'], 'Roll number format found.', []],
    'f3:contact_no': ['phone', 'high', ['header_hint', 'valid_ratio_1.00'], 'Mobile contact column verified.', []],
    'f3:email_id': ['email', 'high', ['header_hint', 'email_regex'], 'Email column verified.', []],
    'f3:ref_id': ['aadhaar', 'medium', ['valid_ratio_0.84', 'verhoeff_pass'], 'Numeric values pass Aadhaar format and Verhoeff checksum.', []],
  }
  for (const file of benchmarkFiles()) {
    for (const col of file.columns) {
      const entry = flagged[`${file.file_id}:${col.name}`]
      const [label, confidence, reasons, explanation, clues] =
        entry || [
          'none',
          null,
          col.name === 'application_no'
            ? ['verhoeff_fail']
            : col.name === 'exam_seat_no'
              ? ['phone_rule_not_met']
              : ['no_match'],
          col.name === 'application_no'
            ? 'Twelve digits, but the checksum fails, so it is not treated as an Aadhaar number.'
            : 'No supported identifier pattern was detected.',
          [],
        ]
      rows.push({
        file_id: file.file_id,
        column: col.name,
        ordinal: col.ordinal,
        flagged: !!entry && label !== 'none',
        label,
        confidence,
        reasons,
        explanation,
        clues,
        hit_counts: col.name === 'remarks' ? { phone: 8, email: 3 } : null,
        masked_sample:
          col.name === 'aadhaar_no' || col.name === 'ref_id'
            ? 'XXXX XXXX 1234'
            : col.name === 'usn'
              ? '1XX24XX...'
              : col.name === 'pan_no'
                ? 'XXXXXX234F'
                : col.name === 'mobile' || col.name === 'contact_no'
                  ? 'XXXXXX3210'
                  : null,
      })
    }
  }
  return rows
}

function handleCommonHeaders(response: Response) {
  const expiresAt = response.headers.get('X-Session-Expires-At')
  if (expiresAt && typeof window !== 'undefined') {
    window.dispatchEvent(new CustomEvent('datamap-session-expiry', { detail: expiresAt }))
  }
}

async function parseErrorResponse(response: Response): Promise<never> {
  const body = await response.json().catch(() => ({}))
  throw Object.assign(new Error(body.message || `Request failed (${response.status}).`), {
    code: body.code || 'INTERNAL',
    status: response.status,
    request_id: body.request_id || response.headers.get('X-Request-Id'),
    details: body.details || null,
  })
}

async function fetchRaw(path: string, init?: RequestInit): Promise<Response> {
  const controller = new AbortController()
  const timer = setTimeout(() => controller.abort(), 60_000)
  try {
    const response = await fetch(`${apiRoot}${path}`, {
      ...init,
      signal: controller.signal,
      headers: {
        ...(init?.body instanceof FormData ? {} : { 'Content-Type': 'application/json' }),
        ...(init?.headers || {}),
      },
      cache: 'no-store',
    })
    handleCommonHeaders(response)
    if (!response.ok) {
      await parseErrorResponse(response)
    }
    return response
  } finally {
    clearTimeout(timer)
  }
}

async function real<T>(path: string, init?: RequestInit): Promise<T> {
  const response = await fetchRaw(path, init)
  return response.status === 204 ? (undefined as T) : response.json()
}

const pathFor = (sid: string, suffix = '') => `/sessions/${encodeURIComponent(sid)}${suffix}`

export const api = {
  mode: mockMode ? ('MOCK' as const) : ('REAL' as const),

  async initialize() {
    if (!mockMode) {
      const [health, config] = await Promise.all([real<Health>('/health'), real<AppConfig>('/config')])
      return { health, config }
    }
    await delay()
    return {
      health: { status: 'UP', version: '1.0.0', ruleset_version: 'sha256:mock', persistence: 'ENABLED' } as Health,
      config: {
        limits: {
          max_files: 3,
          max_file_bytes: 10485760,
          max_rows: 200000,
          max_columns: 100,
          allowed_extensions: ['.csv', '.xlsx'],
          session_ttl_minutes: 30,
          max_purpose_chars: 500,
          max_replay_facts: 10,
        },
        recipient_types: [
          { id: 'external_research', preset: 'research_body' },
          { id: 'internal', preset: 'internal_department' },
          { id: 'public', preset: 'public_release' },
        ],
        presets: [
          { id: 'internal_department', k: 3 },
          { id: 'research_body', k: 5 },
          { id: 'public_release', k: 10 },
        ],
        show_quasi_identifier_values: true,
        persistence: {
          enabled: true,
          stores: ['column_headers', 'findings', 'metrics', 'release_receipts'],
          never_stores: ['cell_values'],
        },
      } as AppConfig,
    }
  },

  async createSession() {
    if (!mockMode) {
      return real<{ session_id: string; state: SessionState; created_at: string; expires_at: string }>('/sessions', {
        method: 'POST',
      })
    }
    await delay()
    const sid = `Zk${Math.random().toString(36).slice(2, 18)}Q9vTn2Lx`
    const s: SessionSnapshot = {
      session_id: sid,
      state: 'CREATED',
      created_at: nowIso(),
      expires_at: expire(),
      next_step: 'UPLOAD_FILES',
      files: [],
      progress: { scanned: false, linked: false, purpose_set: false, export_count: 0 },
    }
    sessions.set(sid, s)
    mockFiles.set(sid, [])
    return s
  },

  async getSession(sid: string) {
    if (!mockMode) return real<SessionSnapshot>(pathFor(sid))
    await delay()
    return ensureSession(sid)
  },

  async deleteSession(sid: string) {
    if (!mockMode) return real<void>(pathFor(sid), { method: 'DELETE' })
    await delay()
    sessions.delete(sid)
    mockFiles.delete(sid)
    scans.delete(sid)
    links.delete(sid)
    purposes.delete(sid)
    exportsBySession.delete(sid)
    aiConsent.delete(sid)
    aiCache.delete(sid)
  },

  async upload(sid: string, files: File[]) {
    if (!mockMode) {
      const form = new FormData()
      files.forEach((f) => form.append('files', f))
      return real<{ state: SessionState; downstream_cleared: boolean; files: FileSummary[] }>(pathFor(sid, '/files'), {
        method: 'POST',
        body: form,
      })
    }
    await delay()
    const s = ensureSession(sid)
    if (files.length + s.files.length > 3) error('TOO_MANY_FILES', 'A session can contain up to three files.', 400)
    for (const f of files) {
      const ext = f.name.toLowerCase().slice(f.name.lastIndexOf('.'))
      if (!['.csv', '.xlsx'].includes(ext)) error('FILE_TYPE_UNSUPPORTED', 'Choose a CSV or XLSX file.', 415)
      if (f.size > 10 * 1024 * 1024) error('FILE_TOO_LARGE', 'The selected file exceeds the 10 MB limit.', 413)
    }
    const all = [...s.files]
    let n = all.length
    for (const f of files) {
      n++
      const columns = f.name.toLowerCase().includes('scholar')
        ? ['usn', 'department', 'scheme', 'amount_inr', 'pan_no', 'remarks']
        : f.name.toLowerCase().includes('placement')
          ? ['usn', 'contact_no', 'company', 'batch', 'package_lpa']
          : ['usn', 'student_name', 'department', 'batch', 'gender', 'category', 'aadhaar_no', 'mobile']
      all.push({
        file_id: `f${n}`,
        name: f.name,
        type: f.name.endsWith('.xlsx') ? 'xlsx' : 'csv',
        size_bytes: f.size,
        sha256: `${Math.random().toString(16).slice(2, 14)}`,
        row_count: Math.max(1, Math.round(f.size / 120)),
        column_count: columns.length,
        columns: columns.map((name, i) => ({ ordinal: i + 1, name, original_name: null })),
        warnings: [],
      })
    }
    const cleared = ['SCANNED', 'LINKED', 'PURPOSE_SET', 'APPLIED'].includes(s.state)
    mockFiles.set(sid, all)
    const updated = updateSession(sid, {
      state: 'UPLOADED',
      files: all,
      next_step: 'SCAN',
      progress: { scanned: false, linked: false, purpose_set: false, export_count: 0 },
    })
    scans.delete(sid)
    links.delete(sid)
    purposes.delete(sid)
    exportsBySession.delete(sid)
    aiCache.delete(sid)
    return { state: updated.state, downstream_cleared: cleared, files: all }
  },

  async loadDemo(sid: string, domain: 'college' | 'hr' = 'college') {
    if (!mockMode) {
      const specs = domain === 'hr'
        ? [
            { path: 'hr/employees_master.csv', name: 'employees_master.csv' },
            { path: 'hr/payroll_compensation.csv', name: 'payroll_compensation.csv' },
            { path: 'hr/hr_benefits_notes.csv', name: 'hr_benefits_notes.csv' },
          ]
        : [
            { path: 'admissions.csv', name: 'admissions.csv' },
            { path: 'scholarships.csv', name: 'scholarships.csv' },
            { path: 'placements.csv', name: 'placements.csv' },
          ]
      const loaded = await Promise.all(
        specs.map(async ({ path, name }) => {
          const res = await fetch(`/samples/${path}`)
          if (!res.ok) throw new Error(`Missing demo dataset ${name}`)
          const blob = await res.blob()
          return new File([blob], name, { type: 'text/csv' })
        }),
      )
      return this.upload(sid, loaded)
    }
    await delay()
    const files = benchmarkFiles()
    mockFiles.set(sid, files)
    const s = ensureSession(sid)
    Object.assign(s, {
      state: 'UPLOADED',
      files,
      next_step: 'SCAN',
      progress: { scanned: false, linked: false, purpose_set: false, export_count: 0 },
    })
    return { state: s.state, downstream_cleared: false, files }
  },

  async listFiles(sid: string) {
    if (!mockMode) return real<{ files: FileSummary[] }>(pathFor(sid, '/files'))
    await delay()
    return { files: ensureSession(sid).files }
  },

  async getFile(sid: string, fileId: string) {
    if (!mockMode) return real<FileSummary>(pathFor(sid, `/files/${encodeURIComponent(fileId)}`))
    await delay()
    const found = ensureSession(sid).files.find((file) => file.file_id === fileId)
    if (!found) error('FILE_NOT_FOUND', 'That file is no longer in this session.', 404)
    return found
  },

  async deleteFile(sid: string, fileId: string) {
    if (!mockMode) {
      return real<{ state: SessionState; downstream_cleared: boolean; files: FileSummary[] }>(
        pathFor(sid, `/files/${encodeURIComponent(fileId)}`),
        { method: 'DELETE' },
      )
    }
    await delay()
    const s = ensureSession(sid)
    const remaining = s.files.filter((f) => f.file_id !== fileId)
    if (remaining.length === s.files.length) error('FILE_NOT_FOUND', 'That file is no longer in this session.', 404)
    const nextState: SessionState = remaining.length ? 'UPLOADED' : 'CREATED'
    mockFiles.set(sid, remaining)
    scans.delete(sid)
    links.delete(sid)
    purposes.delete(sid)
    exportsBySession.delete(sid)
    aiCache.delete(sid)
    updateSession(sid, {
      files: remaining,
      state: nextState,
      next_step: remaining.length ? 'SCAN' : 'UPLOAD_FILES',
      progress: { scanned: false, linked: false, purpose_set: false, export_count: 0 },
    })
    return { state: nextState, downstream_cleared: true, files: remaining }
  },

  async scan(sid: string) {
    if (!mockMode) return real<ScanResult>(pathFor(sid, '/scan'), { method: 'POST' })
    await delay()
    const s = ensureSession(sid)
    if (!s.files.length) error('STATE_CONFLICT', 'Upload a dataset before running the scan.')
    const all = makeFindings().filter((f) => s.files.some((x) => x.file_id === f.file_id))
    const result: ScanResult = {
      state: 'SCANNED',
      scanned_at: nowIso(),
      ruleset_version: 'sha256:mock',
      duration_ms: 420,
      summary: {
        files: s.files.length,
        columns_scanned: all.length,
        identifier_columns: all.filter((x) => x.flagged).length,
        low_confidence_columns: all.filter((x) => x.confidence === 'low').length,
        hidden_clues: all.reduce((n, x) => n + x.clues.length, 0),
      },
      findings: all,
    }
    scans.set(sid, result)
    updateSession(sid, { state: 'SCANNED', next_step: 'LINK', progress: { ...s.progress, scanned: true } })
    return result
  },

  async getScan(sid: string) {
    if (!mockMode) return real<ScanResult>(pathFor(sid, '/scan'))
    await delay()
    const s = scans.get(sid)
    if (!s) error('STATE_CONFLICT', 'Run the scan before viewing findings.')
    return s
  },

  async link(sid: string) {
    if (!mockMode) return real<LinkResult>(pathFor(sid, '/link'), { method: 'POST' })
    await delay()
    const s = ensureSession(sid)
    if (!s.progress.scanned) error('STATE_CONFLICT', 'Run the scan before linking.')
    const keys =
      s.files.length < 2
        ? []
        : [
            {
              join_key_id: 'jk1',
              file_a: 'f2',
              col_a: 'usn',
              file_b: 'f1',
              col_b: 'usn',
              coverage_a_in_b: 1,
              coverage_b_in_a: 0.6,
              counts: { a_values: 240, a_in_b: 240, b_values: 400, b_in_a: 240 },
              method: 'name+value',
              qualifying_direction: 'a_in_b',
              needs_review: false,
              review_reasons: [],
            },
            {
              join_key_id: 'jk2',
              file_a: 'f3',
              col_a: 'usn',
              file_b: 'f1',
              col_b: 'usn',
              coverage_a_in_b: 1,
              coverage_b_in_a: 0.3,
              counts: { a_values: 120, a_in_b: 120, b_values: 400, b_in_a: 120 },
              method: 'name+value',
              qualifying_direction: 'a_in_b',
              needs_review: false,
              review_reasons: [],
            },
            {
              join_key_id: 'jk3',
              file_a: 'f3',
              col_a: 'contact_no',
              file_b: 'f1',
              col_b: 'mobile',
              coverage_a_in_b: 0.8,
              coverage_b_in_a: 0.24,
              counts: { a_values: 120, a_in_b: 96, b_values: 400, b_in_a: 96 },
              method: 'value',
              qualifying_direction: 'a_in_b',
              needs_review: true,
              review_reasons: ['partial_coverage', 'names_differ'],
            },
          ]
    const res: LinkResult = {
      state: 'LINKED',
      linked_at: nowIso(),
      base_file_id: 'f1',
      join_keys: keys,
      quasi_identifier_sets: s.files.map((f) => ({
        file_id: f.file_id,
        columns: f.name.includes('scholarships')
          ? ['department', 'scheme', 'amount_inr']
          : f.name.includes('placements')
            ? ['department']
            : ['department', 'batch', 'gender', 'category'],
      })),
      risk: {
        small_group_limit: 10,
        results: s.files.map((f) => ({
          scope: 'file',
          file_id: f.file_id,
          qi_columns: f.name.includes('scholarships')
            ? ['department', 'scheme', 'amount_inr']
            : ['department', 'batch', 'gender', 'category'],
          row_count: f.row_count,
          group_count: f.file_id === 'f2' ? 57 : 42,
          unique_rows: f.file_id === 'f2' ? 23 : 2,
          unique_ratio: f.file_id === 'f2' ? 0.0958 : 0.005,
          k: f.file_id === 'f2' ? 1 : 1,
          small_groups: [{ values: { department: 'BT' }, size: 6 }],
        })),
      },
    }
    links.set(sid, res)
    updateSession(sid, { state: 'LINKED', next_step: 'SET_PURPOSE', progress: { ...s.progress, linked: true } })
    return res
  },

  async getLink(sid: string) {
    if (!mockMode) return real<LinkResult>(pathFor(sid, '/link'))
    await delay()
    const value = links.get(sid)
    if (!value) error('STATE_CONFLICT', 'Run link analysis before viewing relationships.')
    return value
  },

  async riskRows(sid: string, fileId: string, limit = 20) {
    if (!mockMode) {
      return real<RiskRows>(pathFor(sid, `/risk/rows?file_id=${encodeURIComponent(fileId)}&limit=${limit}`))
    }
    await delay()
    ensureSession(sid)
    return {
      file_id: fileId,
      qi_columns:
        fileId === 'f2' ? ['department', 'scheme', 'amount_inr'] : ['department', 'batch', 'gender', 'category'],
      total_unique_rows: fileId === 'f2' ? 30 : 2,
      rows: [
        { row_ref: 'r_85', group_size: 1, values: { department: 'ME', batch: '2022', gender: 'F', category: 'SC' } },
        { row_ref: 'r_36', group_size: 1, values: { department: 'ME', scheme: 'Merit', amount_inr: '37500' } },
        { row_ref: 'r_17', group_size: 6, values: { department: 'BT', batch: '2023', gender: null, category: null } },
      ],
    }
  },

  async replay(sid: string, target: { file_id: string; row_ref: string }, facts: string[]) {
    if (!mockMode) return real<ReplayResult>(pathFor(sid, '/replay'), { method: 'POST', body: JSON.stringify({ target, facts }) })
    await delay()
    if (!links.get(sid)) error('STATE_CONFLICT', 'Link datasets before running Replay.')
    if ((sessions.get(sid)?.files.length || 0) < 2) error('STATE_CONFLICT', 'Replay requires at least two files.')
    const sizes = [400, 70, 24, 4, 1]
    const steps = [
      { fact: 'none', pool_size: 400, label: null },
      ...facts.map((f, i) => ({
        fact: f,
        pool_size: sizes[Math.min(i + 1, sizes.length - 1)],
        label: `${f} = sample`,
      })),
    ]
    return {
      target,
      base_file_id: 'f1',
      steps,
      final_pool_size: steps.at(-1)?.pool_size ?? 1,
      unique: (steps.at(-1)?.pool_size ?? 1) === 1,
      disclaimer:
        'A pool of 1 means this record is unique in the supplied data, not that the person is identified in the real world.',
    }
  },

  async setPurpose(
    sid: string,
    input: {
      file_id: string
      recipient_type: string
      purpose_text: string
      needed_fields: string[]
      threshold_preset?: string
      scope_department?: string
    },
  ) {
    if (!mockMode) {
      return real<PurposeResult>(pathFor(sid, '/purpose'), { method: 'PUT', body: JSON.stringify(input) })
    }
    await delay()
    const s = ensureSession(sid)
    if (!s.progress.linked) error('STATE_CONFLICT', 'Link datasets before setting a purpose.')
    if (!input.needed_fields.length) error('PURPOSE_INVALID', 'Select at least one required field.', 422)
    const preset = input.threshold_preset || 'research_body'
    const kThreshold = preset === 'internal_department' ? 3 : preset === 'public_release' ? 10 : 5
    lastPurposeInput = { recipient_type: input.recipient_type, purpose_text: input.purpose_text, preset, k_threshold: kThreshold }

    const file = s.files.find((f) => f.file_id === input.file_id) || s.files[0]
    const metrics: MetricsSnapshot = {
      row_count: file?.row_count || 240,
      direct_identifier_columns: 2,
      retained_join_keys: 1,
      declared_set: input.needed_fields.filter((c) => !['usn', 'pan_no', 'mobile', 'aadhaar_no', 'ref_id', 'remarks'].includes(c)),
      rows_unique_on_declared_set: 30,
      k: 1,
      replay_pools: [
        { row_ref: 'r_36', pool_size: 1 },
        { row_ref: 'r_12', pool_size: 1 },
        { row_ref: 'r_90', pool_size: 1 },
      ],
    }

    const res: PurposeResult = {
      state: 'PURPOSE_SET',
      file_id: input.file_id,
      preset,
      k_threshold: kThreshold,
      verdict: 'NEEDS_CHANGES',
      issues: [
        { check: 'JOIN_KEY_PRESENT', severity: 'blocking', column: 'usn', detail: 'usn links this file to other files.' },
        { check: 'UNIQUE_ROWS_ON_DECLARED_SET', severity: 'blocking', column: null, detail: 'Unique rows remain on the declared set.' },
      ],
      proposed_transforms: (file?.columns || []).map((c): Transform => {
        const name = c.name
        if (!input.needed_fields.includes(name)) return { column: name, op: 'drop', params: {}, reason: 'not_needed' }
        if (['usn', 'pan_no', 'mobile', 'aadhaar_no', 'ref_id', 'remarks'].includes(name)) {
          return { column: name, op: 'drop', params: {}, reason: 'direct_identifier' }
        }
        if (name === 'amount_inr') return { column: name, op: 'generalize_number', params: { band: 20000 }, reason: 'default_generalization' }
        if (name === 'department') return { column: name, op: 'merge_rare', params: { min_count: kThreshold, label: 'Other' }, reason: 'raise_k' }
        return { column: name, op: 'keep', params: {}, reason: 'needed' }
      }),
      before_metrics: metrics,
    }
    purposes.set(sid, res)
    updateSession(sid, { state: 'PURPOSE_SET', next_step: 'APPLY', progress: { ...s.progress, purpose_set: true } })
    return res
  },

  async getPurpose(sid: string) {
    if (!mockMode) return real<PurposeResult>(pathFor(sid, '/purpose'))
    await delay()
    const p = purposes.get(sid)
    if (!p) error('STATE_CONFLICT', 'Set a purpose before viewing the plan.')
    return p
  },

  async createExport(sid: string, transforms?: Transform[]) {
    if (!mockMode) {
      return real<ExportResult>(pathFor(sid, '/exports'), {
        method: 'POST',
        body: JSON.stringify(transforms ? { transforms, format: 'csv' } : { format: 'csv' }),
      })
    }
    await delay()
    const p = purposes.get(sid)
    if (!p) error('STATE_CONFLICT', 'Set a purpose before applying transformations.')
    const s = ensureSession(sid)
    const plan = transforms || p.proposed_transforms
    const clean = plan.every((t) => t.op === 'drop' || t.op === 'mask' || !['usn', 'pan_no', 'mobile', 'aadhaar_no'].includes(t.column))
    const verdict: Verdict = clean ? 'PASSED_TESTED_SCENARIOS' : 'NEEDS_CHANGES'
    const exportId = id()
    const file = s.files.find((f) => f.file_id === p.file_id) || s.files[0]
    const before = p.before_metrics
    const after: MetricsSnapshot = {
      row_count: before.row_count,
      direct_identifier_columns: 0,
      retained_join_keys: 0,
      declared_set: before.declared_set,
      rows_unique_on_declared_set: clean ? 0 : 8,
      k: clean ? Math.max(5, p.k_threshold) : 2,
      replay_pools: before.replay_pools.map((rp) => ({ row_ref: rp.row_ref, pool_size: clean ? p.k_threshold : 2 })),
    }
    const testsRun: TestRunItem[] = [
      { id: 'DETECTION_RERUN', name: 'Direct-identifier detection on the export', result: 'PASS', detail: '0 direct-identifier columns' },
      { id: 'JOIN_KEY_RESCAN', name: 'Join-key scan against the original other files', result: 'PASS', detail: '0 join keys' },
      { id: 'UNIQUENESS_K', name: 'Uniqueness and k on the declared set', result: clean ? 'PASS' : 'FAIL', detail: `${after.rows_unique_on_declared_set} unique rows, k = ${after.k}` },
      { id: 'REPLAY_RISKIEST_ROWS', name: 'Replay on the three riskiest original rows', result: clean ? 'PASS' : 'FAIL', detail: `smallest pool = ${after.k}` },
    ]
    const testsNotRun: TestNotRunItem[] = [
      { id: 'FREE_TEXT_NAMES', name: 'Names inside free text', reason: 'No name detector in this version.' },
      { id: 'OUTSIDE_DATASETS', name: 'Linking with outside datasets', reason: 'No external data was provided.' },
      { id: 'MULTI_RELEASE_DIFFERENCES', name: 'Differences between several releases', reason: 'Each release is tested alone.' },
    ]
    const filename = `${(file?.name || 'dataset').replace(/\.(csv|xlsx)$/i, '')}_protected.csv`
    const res: ExportResult = {
      export_id: exportId,
      created_at: nowIso(),
      source_file_id: file?.file_id || 'f2',
      filename,
      format: 'csv',
      size_bytes: 9120,
      row_count: file?.row_count || 240,
      sha256: 'd84c2a19f0b71200',
      verdict,
      failing_checks: clean ? [] : [{ check: 'K_BELOW_THRESHOLD', severity: 'blocking', column: null, detail: `k=${after.k} below target` }],
      before_metrics: before,
      after_metrics: after,
      tests_run: testsRun,
      tests_not_run: testsNotRun,
      links: {
        download: `/api/v1/sessions/${sid}/exports/${exportId}/download`,
        receipt: `/api/v1/sessions/${sid}/exports/${exportId}/receipt`,
        receipt_html: `/api/v1/sessions/${sid}/exports/${exportId}/receipt?format=html`,
      },
    }
    const arr = exportsBySession.get(sid) || []
    arr.unshift(res)
    exportsBySession.set(sid, arr)
    receipts.set(exportId, {
      release_id: exportId,
      created_at: res.created_at,
      ruleset_version: 'sha256:mock',
      export: { filename: res.filename, format: 'csv', row_count: res.row_count, sha256: res.sha256 },
      source: { file_id: file?.file_id || 'f2', name: file?.name || 'scholarships.csv', sha256: file?.sha256 || 'c0de', unchanged_after_export: true },
      context: { ...lastPurposeInput },
      fields_kept: plan.filter((t) => t.op !== 'drop').map((t) => ({ column: t.column, op: t.op, params: t.params })),
      fields_removed: plan.filter((t) => t.op === 'drop').map((t) => ({ column: t.column, reason: t.reason || 'dropped' })),
      before,
      after,
      tests_run: testsRun,
      tests_not_run: testsNotRun,
      verdict,
      failing_checks: res.failing_checks,
      disclaimer: 'Results are tested estimates, not proof of anonymity.',
    })
    updateSession(sid, { state: 'APPLIED', next_step: 'DONE', progress: { ...s.progress, export_count: (s.progress.export_count || 0) + 1 } })
    return res
  },

  async listExports(sid: string): Promise<ExportResult[]> {
    if (!mockMode) {
      const body = await real<{ exports: ExportResult[] }>(pathFor(sid, '/exports'))
      return body.exports || []
    }
    await delay()
    ensureSession(sid)
    return exportsBySession.get(sid) || []
  },

  async getExport(sid: string, eid: string) {
    if (!mockMode) return real<ExportResult>(pathFor(sid, `/exports/${encodeURIComponent(eid)}`))
    await delay()
    ensureSession(sid)
    const found = (exportsBySession.get(sid) || []).find((x) => x.export_id === eid)
    if (!found) error('EXPORT_NOT_FOUND', 'Release not found.', 404)
    return found
  },

  async getReceipt(sid: string, eid: string, format: 'json' | 'html' = 'json') {
    if (!mockMode) {
      const response = await fetchRaw(pathFor(sid, `/exports/${encodeURIComponent(eid)}/receipt?format=${format}`))
      return format === 'html' ? response.text() : (response.json() as Promise<Receipt>)
    }
    await delay()
    ensureSession(sid)
    const r = receipts.get(eid)
    if (!r) error('EXPORT_NOT_FOUND', 'Receipt not found.', 404)
    return format === 'html'
      ? `<!doctype html><html><body style="font:15px system-ui;max-width:760px;margin:48px auto;color:#132b35"><h1>DataMap Release Receipt</h1><p>Release ${r.release_id}</p><p>Verdict: ${r.verdict}</p><p>SHA-256: ${r.export.sha256}</p><p>${r.disclaimer}</p></body></html>`
      : r
  },

  async getPersistedReceipt(releaseId: string) {
    if (!mockMode) return real<Receipt>(`/receipts/${encodeURIComponent(releaseId)}`)
    await delay()
    const r = receipts.get(releaseId)
    if (!r) error('EXPORT_NOT_FOUND', 'Persisted receipt not found.', 404)
    return r
  },

  async download(sid: string, eid: string) {
    if (!mockMode) {
      const response = await fetchRaw(pathFor(sid, `/exports/${encodeURIComponent(eid)}/download`))
      return {
        blob: await response.blob(),
        filename: response.headers.get('Content-Disposition')?.match(/filename="?([^";]+)"?/)?.[1] || 'protected.csv',
      }
    }
    await delay()
    ensureSession(sid)
    const exp = await this.getExport(sid, eid)
    const blob = new Blob(['department,scheme,amount_inr\nOther,Merit,20000-39999\n'], { type: 'text/csv' })
    return { blob, filename: exp.filename }
  },

  async previewFile(sid: string, fileId: string, limit = 8) {
    if (!mockMode) return real<PreviewResponse>(pathFor(sid, `/files/${encodeURIComponent(fileId)}/preview?limit=${limit}`))
    await delay()
    ensureSession(sid)
    return {
      file_id: fileId,
      columns: [
        { name: 'usn', display: 'masked' },
        { name: 'department', display: 'plain' },
      ],
      rows: [{ row_ref: 'r_0', cells: ['1XX24XX...', 'ME'] }],
    } as PreviewResponse
  },

  async previewExport(sid: string, eid: string, limit = 8) {
    if (!mockMode) return real<PreviewResponse>(pathFor(sid, `/exports/${encodeURIComponent(eid)}/preview?limit=${limit}`))
    await delay()
    ensureSession(sid)
    return {
      file_id: eid,
      columns: [
        { name: 'department', display: 'plain' },
        { name: 'amount_inr', display: 'plain' },
      ],
      rows: [{ row_ref: 'r_0', cells: ['ME', '20000-39999'] }],
    } as PreviewResponse
  },

  async getAiStatus(): Promise<AiStatusResponse> {
    if (!mockMode) return real<AiStatusResponse>('/ai/status')
    await delay()
    return {
      enabled: true,
      configured: true,
      provider: 'google_gemini',
      model: 'mock-gemini-4-hydrogen',
      store_disabled: true,
      max_requests_per_session: 20,
      metadata_shared: [
        'sanitized_column_labels',
        'coarse_data_types_and_bucketed_ratios',
        'deterministic_detection_categories_and_confidence',
        'aggregated_linkage_and_k_anonymity_metrics',
        'recipient_type_enum_and_allowed_transforms',
      ],
      metadata_never_shared: [
        'complete_files',
        'raw_spreadsheet_rows_or_cell_values',
        'aadhaar_pan_phone_email_usn_values',
        'masked_samples_and_small_group_values',
        'row_level_replay_values',
        'raw_filenames_and_raw_purpose_text',
        'session_ids_and_api_keys',
      ],
      consent_notice:
        'This optional feature sends only sanitized column labels, coarse column distributions, and aggregated deterministic findings to Google Gemini. Complete files, raw spreadsheet rows, cell values, identifiers, and release receipts are never shared.',
    }
  },

  async getSessionAi(sid: string): Promise<AiSessionInsightsResponse> {
    if (!mockMode) return real<AiSessionInsightsResponse>(pathFor(sid, '/ai'))
    await delay()
    ensureSession(sid)
    const entry = aiCache.get(sid) || { scan: null, link_risk: null, purpose_recommendations: null }
    const used = [entry.scan, entry.link_risk, entry.purpose_recommendations].filter(Boolean).length
    return {
      session_id: sid,
      consent_granted: Boolean(aiConsent.get(sid)),
      requests_used: used,
      requests_remaining: Math.max(0, 20 - used),
      scan: entry.scan,
      link_risk: entry.link_risk,
      purpose_recommendations: entry.purpose_recommendations,
    }
  },

  async analyzeWithAi(sid: string, req: AiAnalyzeRequest): Promise<AiAnalysisResponse> {
    if (!mockMode) {
      return real<AiAnalysisResponse>(pathFor(sid, '/ai/analyze'), {
        method: 'POST',
        body: JSON.stringify(req),
      })
    }
    await delay()
    const s = ensureSession(sid)
    if (req.consent_granted) {
      aiConsent.set(sid, true)
    }
    if (!aiConsent.get(sid)) {
      error('AI_CONSENT_REQUIRED', 'Explicit user consent is required before sending sanitized metadata to Google Gemini.', 428)
    }
    const existing = aiCache.get(sid) || { scan: null, link_risk: null, purpose_recommendations: null }
    const disclaimer =
      'AI-generated insights and recommendations are advisory only and based strictly on sanitized metadata. Deterministic DataMap checks remain authoritative.'

    if (req.scope === 'SCAN') {
      const scanRes = scans.get(sid)
      if (!scanRes) error('STATE_CONFLICT', 'Run the scan before analyzing scan findings with AI.')
      const semanticSuggestions: SemanticColumnSuggestion[] = scanRes.findings
        .filter((f) => !f.flagged)
        .slice(0, 4)
        .map((f, idx) => ({
          file_id: f.file_id,
          column_ref: `${f.file_id}:c_${f.ordinal}`,
          column: f.column,
          suggested_category:
            f.column.toLowerCase().includes('name') || f.column.toLowerCase().includes('ref') || f.column.toLowerCase().includes('contact')
              ? 'POSSIBLE_PERSONAL_IDENTIFIER'
              : 'POSSIBLE_QUASI_IDENTIFIER',
          confidence: idx === 0 ? 'MEDIUM' : 'LOW',
          reason: `Column label "${f.column}" may carry identifying or quasi-identifying attributes when combined with other fields.`,
          recommended_action: 'REVIEW',
          source: 'AI_SUGGESTION',
          verified: false,
          deterministic_status: f.reasons.some((r) => r.includes('checksum')) ? 'CLEARED_BY_RULES' : 'UNFLAGGED',
        }))
      const colExplanations: AiColumnExplanation[] = scanRes.findings
        .filter((f) => f.flagged)
        .slice(0, 4)
        .map((f) => ({
          file_id: f.file_id,
          column_ref: `${f.file_id}:c_${f.ordinal}`,
          column: f.column,
          explanation: `Flagged deterministically as ${f.label} (${f.confidence || 'unknown'} confidence) and should be dropped or masked before release.`,
        }))
      const res: AiAnalysisResponse = {
        session_id: sid,
        scope: 'SCAN',
        generated_at: nowIso(),
        model: 'mock-gemini-4-hydrogen',
        cached: false,
        consent_granted: true,
        disclaimer,
        scan_insights: {
          summary: `Reviewed ${scanRes.summary.columns_scanned} sanitized column profiles: ${scanRes.summary.identifier_columns} were deterministically flagged, and ${semanticSuggestions.length} unflagged columns merit manual review.`,
          semantic_suggestions: semanticSuggestions,
          column_explanations: colExplanations,
          combination_risks: [
            'Combining demographic quasi-identifiers (such as department, batch, gender, and category) can single out individuals even after direct IDs are removed.',
          ],
        },
        link_risk_insights: null,
        purpose_insights: null,
      }
      existing.scan = res
      aiCache.set(sid, existing)
      return res
    }

    if (req.scope === 'LINK_RISK') {
      const linkRes = links.get(sid)
      if (!linkRes) error('STATE_CONFLICT', 'Run link analysis before explaining linkage and risk.')
      const minK = Math.min(...linkRes.risk.results.map((r) => r.k))
      const totalUnique = linkRes.risk.results.reduce((acc, r) => acc + r.unique_rows, 0)
      const res: AiAnalysisResponse = {
        session_id: sid,
        scope: 'LINK_RISK',
        generated_at: nowIso(),
        model: 'mock-gemini-4-hydrogen',
        cached: false,
        consent_granted: true,
        disclaimer,
        scan_insights: null,
        link_risk_insights: {
          linkage_summary:
            linkRes.join_keys.length > 0
              ? `The deterministic engine discovered ${linkRes.join_keys.length} cross-file join key(s) linking datasets around base file ${linkRes.base_file_id}. Even if direct identifiers are dropped from one file, retained join keys allow records to be re-linked.`
              : 'No cross-file join keys were found (single-file session); risk is assessed strictly on quasi-identifiers within this file.',
          k_anonymity_explanation: `The lowest observed deterministic k-anonymity is k = ${minK}. A group size of k means each record shares its quasi-identifier combination with at least k - 1 other records; low k values indicate higher uniqueness.`,
          small_groups_and_unique_rows_explanation: `Across analyzed scopes, ${totalUnique} unique row(s) (k = 1) were detected. Small equivalence classes are vulnerable to singling out when an external observer knows those attributes.`,
          replay_explanation: req.replay
            ? `Revealing ${req.replay.facts.length} quasi-identifier fact(s) sequentially narrows the candidate pool down to the deterministic replay final pool size, illustrating how non-ID attributes combine to isolate a record.`
            : null,
        },
        purpose_insights: null,
      }
      existing.link_risk = res
      aiCache.set(sid, existing)
      return res
    }

    const fileId = req.file_id || s.files[0]?.file_id || 'f1'
    const file = s.files.find((f) => f.file_id === fileId) || s.files[0]
    const recs: AiTransformRecommendation[] = (file?.columns || []).slice(0, 6).map((c) => {
      const name = c.name.toLowerCase()
      const isDirectOrKey = ['usn', 'pan_no', 'mobile', 'aadhaar_no', 'contact_no', 'email'].includes(name)
      const op: TransformOp = isDirectOrKey
        ? 'drop'
        : name.includes('amount')
          ? 'generalize_number'
          : name.includes('date') || name === 'dob'
            ? 'generalize_date'
            : name === 'department' || name === 'category'
              ? 'merge_rare'
              : 'keep'
      const params: Record<string, string | number> =
        op === 'generalize_number'
          ? { band: 20000 }
          : op === 'generalize_date'
            ? { to: 'year' }
            : op === 'merge_rare'
              ? { min_count: 5, label: 'Other' }
              : {}
      return {
        file_id: fileId,
        column_ref: `${fileId}:c_${c.ordinal}`,
        column: c.name,
        recommended_transform: op,
        suggested_params: params,
        priority: isDirectOrKey ? 'HIGH' : op === 'keep' ? 'LOW' : 'MEDIUM',
        reason: isDirectOrKey
          ? 'Confirmed identifier or cross-file join key must not be released unmasked.'
          : op === 'keep'
            ? 'Low-risk attribute aligned with the declared recipient purpose.'
            : 'Quasi-identifier can create small equivalence groups when combined with other fields.',
        privacy_improvement:
          op === 'drop'
            ? 'Eliminates direct identification and cross-file linkage exposure.'
            : op === 'keep'
              ? 'Preserves full detail where risk is already minimal.'
              : 'Increases equivalence-class sizes (k) and reduces unique records.',
        utility_tradeoff:
          op === 'drop'
            ? 'Removes column from downstream analysis.'
            : op === 'keep'
              ? 'No analytical utility lost.'
              : 'Reduces fine-grained precision in exchange for stronger group privacy.',
        advisory_only: true,
      }
    })
    const res: AiAnalysisResponse = {
      session_id: sid,
      scope: 'PURPOSE_RECOMMENDATIONS',
      generated_at: nowIso(),
      model: 'mock-gemini-4-hydrogen',
      cached: false,
      consent_granted: true,
      disclaimer,
      scan_insights: null,
      link_risk_insights: null,
      purpose_insights: {
        summary: `Advisory recommendations prepared for recipient "${req.recipient_type || 'external_research'}" using deterministic minimization operations. Review and adjust before running Purpose Lock.`,
        recommendations: recs,
      },
    }
    existing.purpose_recommendations = res
    aiCache.set(sid, existing)
    return res
  },
}
