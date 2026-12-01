'use client'

import { useCallback, useEffect, useRef, useState } from 'react'
import {
  Activity,
  AlertTriangle,
  ArrowRight,
  BadgeCheck,
  Check,
  CheckCircle2,
  ChevronRight,
  CircleHelp,
  Clock3,
  CloudUpload,
  Database,
  Download,
  Eye,
  FileSpreadsheet,
  FileText,
  Fingerprint,
  GitBranch,
  KeyRound,
  Layers3,
  LoaderCircle,
  LockKeyhole,
  MoreHorizontal,
  Network,
  Play,
  RefreshCw,
  ScanSearch,
  Shield,
  ShieldAlert,
  ShieldCheck,
  SlidersHorizontal,
  Trash2,
  Upload,
  X,
} from 'lucide-react'
import {
  api,
  type AiAnalysisResponse,
  type AiAnalyzeRequest,
  type AiScope,
  type AiStatusResponse,
  type AppConfig,
  type ExportResult,
  type FileSummary,
  type Finding,
  type LinkResult,
  type PreviewResponse,
  type PurposeResult,
  type Receipt,
  type ReplayResult,
  type RiskRows,
  type ScanResult,
  type Transform,
  type TransformOp,
} from '@/lib/datamap-api'
import { AiConsentModal, AiLinkRiskPanel, AiPurposePanel, AiScanPanel } from '@/components/ai-insights-panels'

type Stage = 0 | 1 | 2 | 3 | 4 | 5
const stageNames = ['Upload data', 'Privacy scan', 'Link & risk', 'Purpose & plan', 'Apply & verify', 'Release receipt']
const icons = [CloudUpload, ScanSearch, GitBranch, SlidersHorizontal, ShieldCheck, BadgeCheck]
const cx = (...v: (string | false | undefined | null)[]) => v.filter(Boolean).join(' ')
const humanize = (s: string) =>
  s
    .toLowerCase()
    .split(/[_\s]+/)
    .map((x) => x.charAt(0).toUpperCase() + x.slice(1))
    .join(' ')
const bytes = (n: number) => (n < 1024 * 1024 ? `${Math.max(1, Math.round(n / 1024))} KB` : `${(n / 1024 / 1024).toFixed(1)} MB`)

const defaultParamsForOp = (op: TransformOp): Record<string, string | number> => {
  if (op === 'generalize_number') return { band: 20000 }
  if (op === 'generalize_date') return { to: 'year' }
  if (op === 'merge_rare') return { min_count: 5, label: 'Other' }
  return {}
}

const isBlockingColumn = (col: string, scan: ScanResult | null, link: LinkResult | null, fileId: string) => {
  const f = scan?.findings.find((item) => item.file_id === fileId && item.column === col)
  const blockingScan = Boolean(f && f.flagged && !(f.label === 'name' && f.confidence === 'low'))
  const joinKey = Boolean(
    link?.join_keys.some(
      (jk) =>
        (jk.file_a === fileId && jk.col_a.toLowerCase() === col.toLowerCase()) ||
        (jk.file_b === fileId && jk.col_b.toLowerCase() === col.toLowerCase()),
    ),
  )
  return blockingScan || joinKey
}

export default function DataMapApp() {
  const [config, setConfig] = useState<AppConfig | null>(null)
  const [backendStatus, setBackendStatus] = useState('Checking API…')
  const [sid, setSid] = useState('')
  const [files, setFiles] = useState<FileSummary[]>([])
  const [stage, setStage] = useState<Stage>(0)
  const [busy, setBusy] = useState(false)
  const [errorMsg, setErrorMsg] = useState('')
  const [scan, setScan] = useState<ScanResult | null>(null)
  const [link, setLink] = useState<LinkResult | null>(null)
  const [purpose, setPurpose] = useState<PurposeResult | null>(null)
  const [exp, setExp] = useState<ExportResult | null>(null)
  const [receipt, setReceipt] = useState<Receipt | null>(null)
  const [expires, setExpires] = useState(Date.now() + 30 * 60_000)
  const [confirmDelete, setConfirmDelete] = useState(false)
  const [showHelp, setShowHelp] = useState(false)
  const [showVerifyReceipt, setShowVerifyReceipt] = useState(false)
  const [lookupReceiptId, setLookupReceiptId] = useState('')
  const [lookedUpReceipt, setLookedUpReceipt] = useState<Receipt | null>(null)
  const [lookupError, setLookupError] = useState('')
  const [lookupBusy, setLookupBusy] = useState(false)
  const [query, setQuery] = useState('')
  const [filter, setFilter] = useState('All findings')
  const [selectedFinding, setSelectedFinding] = useState<Finding | null>(null)
  const [previewData, setPreviewData] = useState<{ title: string; data: PreviewResponse } | null>(null)
  const [activeFile, setActiveFile] = useState('f1')
  const [recipient, setRecipient] = useState('external_research')
  const [preset, setPreset] = useState('research_body')
  const [purposeText, setPurposeText] = useState('Scholarship amount distribution by department for research review.')
  const [needed, setNeeded] = useState<string[]>(['department', 'scheme', 'amount_inr'])
  const [scopeDept, setScopeDept] = useState('')
  const [deptOptions, setDeptOptions] = useState<string[]>([])
  const [transforms, setTransforms] = useState<Transform[]>([])
  const [edited, setEdited] = useState(false)
  const [notice, setNotice] = useState('')
  const [seconds, setSeconds] = useState(1800)
  const [aiStatus, setAiStatus] = useState<AiStatusResponse | null>(null)
  const [aiConsentGranted, setAiConsentGranted] = useState(false)
  const [pendingAiRequest, setPendingAiRequest] = useState<AiAnalyzeRequest | null>(null)
  const [aiBusyScope, setAiBusyScope] = useState<AiScope | null>(null)
  const [aiErrors, setAiErrors] = useState<Partial<Record<AiScope, string>>>({})
  const [aiScanResult, setAiScanResult] = useState<AiAnalysisResponse | null>(null)
  const [aiLinkRiskResult, setAiLinkRiskResult] = useState<AiAnalysisResponse | null>(null)
  const [aiPurposeResult, setAiPurposeResult] = useState<AiAnalysisResponse | null>(null)
  const [lastReplayContext, setLastReplayContext] = useState<{ target: { file_id: string; row_ref: string }; facts: string[] } | null>(null)
  const inputRef = useRef<HTMLInputElement>(null)

  const syncDefaultNeededFields = useCallback(
    (fileId: string, fileList: FileSummary[], scanData: ScanResult | null, linkData: LinkResult | null) => {
      const f = fileList.find((x) => x.file_id === fileId) || fileList[0]
      if (!f) return
      const qi = linkData?.quasi_identifier_sets.find((q) => q.file_id === f.file_id)?.columns
      if (qi && qi.length > 0) {
        setNeeded(qi)
        return
      }
      const safeCols = f.columns
        .map((c) => c.name)
        .filter((col) => !isBlockingColumn(col, scanData, linkData, f.file_id))
      setNeeded(safeCols.length ? safeCols : f.columns.slice(0, 1).map((c) => c.name))
    },
    [],
  )

  const run = useCallback(async <T,>(fn: () => Promise<T>) => {
    setBusy(true)
    setErrorMsg('')
    try {
      return await fn()
    } catch (e) {
      const err = e as Error & { code?: string; request_id?: string }
      if (err.code === 'SESSION_GONE') {
        sessionStorage.removeItem('datamap_session_id')
        setSid('')
        setFiles([])
        setScan(null)
        setLink(null)
        setPurpose(null)
        setExp(null)
        setReceipt(null)
        setAiConsentGranted(false)
        setAiScanResult(null)
        setAiLinkRiskResult(null)
        setAiPurposeResult(null)
        setAiErrors({})
        setLastReplayContext(null)
        setStage(0)
      }
      setErrorMsg(`${err.message}${err.request_id ? ` (Request ${err.request_id})` : ''}`)
      return undefined
    } finally {
      setBusy(false)
    }
  }, [])

  const refreshSession = useCallback(
    async (id: string) => {
      const s = await api.getSession(id)
      setFiles(s.files)
      setExpires(new Date(s.expires_at).getTime())
      let loadedScan: ScanResult | null = null
      let loadedLink: LinkResult | null = null

      if (s.progress.scanned) {
        loadedScan = await api.getScan(id)
        setScan(loadedScan)
      }
      if (s.progress.linked) {
        loadedLink = await api.getLink(id)
        setLink(loadedLink)
        const preferred = s.files.find((f) => f.name.includes('scholarships'))?.file_id || s.files[0]?.file_id || 'f1'
        setActiveFile(preferred)
        syncDefaultNeededFields(preferred, s.files, loadedScan, loadedLink)
      }
      if (s.progress.purpose_set) {
        const result = await api.getPurpose(id)
        setPurpose(result)
        setActiveFile(result.file_id)
        setPreset(result.preset)
        setTransforms(result.proposed_transforms.map((t) => ({ ...t, params: { ...t.params } })))
      }
      if (s.progress.export_count) {
        const list = await api.listExports(id)
        if (list.length) {
          const result = await api.getExport(id, list[0].export_id)
          setExp(result)
          setReceipt((await api.getReceipt(id, result.export_id, 'json')) as Receipt)
        }
        setStage(5)
      } else if (s.progress.purpose_set) setStage(4)
      else if (s.progress.linked) setStage(2)
      else if (s.progress.scanned) setStage(1)
      else setStage(0)

      try {
        const ai = await api.getSessionAi(id)
        setAiConsentGranted(ai.consent_granted)
        setAiScanResult(ai.scan)
        setAiLinkRiskResult(ai.link_risk)
        setAiPurposeResult(ai.purpose_recommendations)
      } catch {
        // AI hydration failure must never block core DataMap session loading
      }

      return s
    },
    [syncDefaultNeededFields],
  )

  useEffect(() => {
    let alive = true
    ;(async () => {
      try {
        const { health, config: c } = await api.initialize()
        if (!alive) return
        setBackendStatus(health.status === 'UP' ? (api.mode === 'MOCK' ? 'Demo API ready' : 'Backend connected') : 'Backend unavailable')
        setConfig(c)
        api
          .getAiStatus()
          .then((status) => {
            if (alive) setAiStatus(status)
          })
          .catch(() => {})
        let stored = sessionStorage.getItem('datamap_session_id')
        if (stored) {
          try {
            await refreshSession(stored)
            if (alive) setSid(stored)
          } catch {
            sessionStorage.removeItem('datamap_session_id')
            stored = null
          }
        }
        if (!stored) {
          const s = await api.createSession()
          if (!alive) return
          sessionStorage.setItem('datamap_session_id', s.session_id)
          setSid(s.session_id)
          setExpires(new Date(s.expires_at).getTime())
        }
      } catch (e) {
        if (alive) {
          setBackendStatus('Backend unavailable')
          setErrorMsg((e as Error).message)
        }
      }
    })()
    return () => {
      alive = false
    }
  }, [refreshSession])

  useEffect(() => {
    const timer = setInterval(() => {
      const remaining = Math.max(0, Math.ceil((expires - Date.now()) / 1000))
      setSeconds(remaining)
    }, 1000)
    return () => clearInterval(timer)
  }, [expires])

  useEffect(() => {
    const update = (event: Event) => {
      const value = (event as CustomEvent<string>).detail
      if (value) setExpires(new Date(value).getTime())
    }
    window.addEventListener('datamap-session-expiry', update)
    return () => window.removeEventListener('datamap-session-expiry', update)
  }, [])

  const updateExpiry = () => setExpires(Date.now() + (config?.limits.session_ttl_minutes || 30) * 60_000)

  const refreshDeptOptions = useCallback(
    async (sessionId: string, fileId: string, curFiles: FileSummary[], cfg: AppConfig | null) => {
      if (!sessionId || cfg?.show_quasi_identifier_values === false) {
        setDeptOptions([])
        return
      }
      const f = curFiles.find((item) => item.file_id === fileId) || curFiles[0]
      if (!f) {
        setDeptOptions([])
        return
      }
      const deptIdx = f.columns.findIndex((c) => {
        const norm = c.name.trim().toLowerCase()
        return norm === 'department' || norm === 'dept'
      })
      if (deptIdx < 0) {
        setDeptOptions([])
        return
      }
      try {
        const pv = await api.previewFile(sessionId, f.file_id, 30)
        if (pv.columns[deptIdx]?.display !== 'plain') {
          setDeptOptions([])
          return
        }
        const vals = Array.from(
          new Set(
            pv.rows
              .map((row) => (row.cells[deptIdx] || '').trim())
              .filter(Boolean),
          ),
        ).sort()
        setDeptOptions(vals)
      } catch {
        setDeptOptions([])
      }
    },
    [],
  )

  const handleSelectActiveFile = (fileId: string) => {
    setActiveFile(fileId)
    setScopeDept('')
    syncDefaultNeededFields(fileId, files, scan, link)
    if (link) void refreshDeptOptions(sid, fileId, files, config)
  }

  const loadDemo = async (domain: 'college' | 'hr' = 'college') => {
    if (!sid) return
    if ((scan || link || purpose || exp || files.length > 0) && !window.confirm('Load the 3 synthetic benchmark datasets into this session (clearing existing files/analysis)?')) {
      return
    }
    const r = await run(async () => {
      if (files.length > 0 && api.mode === 'REAL') {
        await api.deleteSession(sid)
        const next = await api.createSession()
        sessionStorage.setItem('datamap_session_id', next.session_id)
        setSid(next.session_id)
        return api.loadDemo(next.session_id, domain)
      }
      return api.loadDemo(sid, domain)
    })
    if (r) {
      setFiles(r.files)
      setScan(null)
      setLink(null)
      setPurpose(null)
      setExp(null)
      setReceipt(null)
      setScopeDept('')
      setDeptOptions([])
      setPurposeText(
        domain === 'hr'
          ? 'Departmental headcount and compensation bands for internal workforce planning.'
          : 'Scholarship amount distribution by department for research review.',
      )
      setAiScanResult(null)
      setAiLinkRiskResult(null)
      setAiPurposeResult(null)
      setAiErrors({})
      setLastReplayContext(null)
      setStage(1)
      updateExpiry()
      setNotice(
        domain === 'hr'
          ? 'Three synthetic Company HR datasets (employees, payroll, benefits) loaded. No real employee data used.'
          : 'Three synthetic benchmark datasets (admissions, scholarships, placements) loaded. No real personal data used.',
      )
    }
  }

  const handleFiles = async (list: FileList | null) => {
    if (!list || !list.length || !sid) return
    const selected = Array.from(list)
    if ((scan || link || purpose || exp) && !window.confirm('Adding a dataset clears scan findings, links, purpose declarations, and previous exports. Continue?')) {
      return
    }
    const r = await run(() => api.upload(sid, selected))
    if (r) {
      setFiles(r.files)
      setStage(1)
      updateExpiry()
      if (r.downstream_cleared) {
        setScan(null)
        setLink(null)
        setPurpose(null)
        setExp(null)
        setReceipt(null)
        setAiScanResult(null)
        setAiLinkRiskResult(null)
        setAiPurposeResult(null)
        setAiErrors({})
        setLastReplayContext(null)
      }
      setNotice(`${selected.length} dataset${selected.length > 1 ? 's' : ''} uploaded to this session.`)
    }
  }

  const scanNow = async () => {
    const r = await run(() => api.scan(sid))
    if (r) {
      setScan(r)
      setStage(1)
      updateExpiry()
    }
  }

  const removeFile = async (fileId: string) => {
    if ((scan || link || purpose || exp) && !window.confirm('Removing a dataset clears scan findings, links, purpose declarations, and previous exports. Continue?')) {
      return
    }
    const r = await run(() => api.deleteFile(sid, fileId))
    if (r) {
      setFiles(r.files)
      setScan(null)
      setLink(null)
      setPurpose(null)
      setExp(null)
      setReceipt(null)
      setAiScanResult(null)
      setAiLinkRiskResult(null)
      setAiPurposeResult(null)
      setAiErrors({})
      setLastReplayContext(null)
      setStage(0)
      setNotice('Dataset removed. Downstream analysis was cleared.')
    }
  }

  const linkNow = async () => {
    const r = await run(() => api.link(sid))
    if (r) {
      setLink(r)
      setStage(2)
      const preferred =
        files.find((f) => f.name.includes('scholarships') || f.name.includes('payroll'))?.file_id ||
        files[0]?.file_id ||
        'f1'
      setActiveFile(preferred)
      setScopeDept('')
      syncDefaultNeededFields(preferred, files, scan, r)
      void refreshDeptOptions(sid, preferred, files, config)
      updateExpiry()
    }
  }

  const purposeNow = async () => {
    if (!needed.length) {
      setErrorMsg('Choose at least one field to include.')
      return
    }
    const trimmedScope = recipient === 'internal' ? scopeDept.trim() : ''
    const r = await run(() =>
      api.setPurpose(sid, {
        file_id: activeFile,
        recipient_type: recipient,
        purpose_text: purposeText,
        needed_fields: needed,
        threshold_preset: preset,
        ...(trimmedScope ? { scope_department: trimmedScope } : {}),
      }),
    )
    if (r) {
      setPurpose(r)
      setTransforms(r.proposed_transforms.map((t) => ({ ...t, params: { ...t.params } })))
      setEdited(false)
      setExp(null)
      setStage(4)
      updateExpiry()
    }
  }

  const exportNow = async () => {
    const r = await run(() => api.createExport(sid, edited ? transforms : undefined))
    if (r) {
      setExp(r)
      setLookupReceiptId(r.export_id)
      const rec = (await run(() => api.getReceipt(sid, r.export_id, 'json') as Promise<Receipt>)) || null
      if (rec) setReceipt(rec)
      setStage(4)
      updateExpiry()
    }
  }

  const verifyPersistedReceiptNow = async () => {
    const id = lookupReceiptId.trim()
    if (!id) {
      setLookupError('Enter a release_id (for example x_a1b2c3d4).')
      return
    }
    setLookupBusy(true)
    setLookupError('')
    setLookedUpReceipt(null)
    try {
      const found = await api.getPersistedReceipt(id)
      setLookedUpReceipt(found)
    } catch (e) {
      setLookupError((e as Error).message || 'Persisted receipt not found.')
    } finally {
      setLookupBusy(false)
    }
  }

  const showReceipt = async () => {
    if (!exp) return
    const r = await run(() => api.getReceipt(sid, exp.export_id, 'json') as Promise<Receipt>)
    if (r) setReceipt(r)
  }

  const openFilePreview = async (fileId: string, label: string) => {
    const data = await run(() => api.previewFile(sid, fileId, 10))
    if (data) setPreviewData({ title: `Masked preview — ${label}`, data })
  }

  const openExportPreview = async (eid: string, label: string) => {
    const data = await run(() => api.previewExport(sid, eid, 10))
    if (data) setPreviewData({ title: `Exported preview — ${label}`, data })
  }

  const removeSession = async () => {
    setConfirmDelete(false)
    await run(() => api.deleteSession(sid))
    sessionStorage.removeItem('datamap_session_id')
    const next = await run(() => api.createSession())
    if (next) {
      sessionStorage.setItem('datamap_session_id', next.session_id)
      setSid(next.session_id)
      setExpires(new Date(next.expires_at).getTime())
    }
    setFiles([])
    setScan(null)
    setLink(null)
    setPurpose(null)
    setExp(null)
    setReceipt(null)
    setPreviewData(null)
    setAiConsentGranted(false)
    setPendingAiRequest(null)
    setAiScanResult(null)
    setAiLinkRiskResult(null)
    setAiPurposeResult(null)
    setAiErrors({})
    setLastReplayContext(null)
    setStage(0)
    setNotice('Session deleted. Your uploaded data and exports were purged from server memory.')
  }

  const executeAiAnalysis = async (req: AiAnalyzeRequest, explicitConsent: boolean) => {
    if (!sid) return
    setAiBusyScope(req.scope)
    setAiErrors((prev) => ({ ...prev, [req.scope]: '' }))
    try {
      const res = await api.analyzeWithAi(sid, { ...req, consent_granted: explicitConsent || aiConsentGranted })
      if (explicitConsent || res.consent_granted) {
        setAiConsentGranted(true)
      }
      if (req.scope === 'SCAN') setAiScanResult(res)
      else if (req.scope === 'LINK_RISK') setAiLinkRiskResult(res)
      else if (req.scope === 'PURPOSE_RECOMMENDATIONS') setAiPurposeResult(res)
      updateExpiry()
    } catch (e) {
      const err = e as Error & { code?: string; request_id?: string }
      if (err.code === 'AI_CONSENT_REQUIRED') {
        setPendingAiRequest(req)
      } else {
        const suffix = [err.code, err.request_id ? `Request ${err.request_id}` : ''].filter(Boolean).join(' · ')
        setAiErrors((prev) => ({
          ...prev,
          [req.scope]: suffix ? `${err.message || 'AI analysis failed.'} [${suffix}]` : err.message || 'AI analysis failed.',
        }))
      }
    } finally {
      setAiBusyScope(null)
    }
  }

  const requestAiAnalysis = (req: AiAnalyzeRequest) => {
    if (!aiConsentGranted) {
      setPendingAiRequest(req)
      return
    }
    void executeAiAnalysis(req, false)
  }

  const startFresh = async () => {
    const n = await run(() => api.createSession())
    if (n) {
      sessionStorage.setItem('datamap_session_id', n.session_id)
      setSid(n.session_id)
      setExpires(new Date(n.expires_at).getTime())
      setErrorMsg('')
    }
  }

  const loadStage = async (index: Stage) => {
    if (index === 1 && sid && !scan) {
      const r = await run(() => api.getScan(sid))
      if (r) setScan(r)
    }
    if (index === 2 && sid && !link) {
      const r = await run(() => api.link(sid))
      if (r) {
        setLink(r)
        const preferred =
          files.find((f) => f.name.includes('scholarships') || f.name.includes('payroll'))?.file_id ||
          files[0]?.file_id ||
          'f1'
        setActiveFile(preferred)
        setScopeDept('')
        syncDefaultNeededFields(preferred, files, scan, r)
        void refreshDeptOptions(sid, preferred, files, config)
      }
    }
    if (index === 3 && sid && link) {
      void refreshDeptOptions(sid, activeFile, files, config)
    }
    if (index === 5 && sid && !exp) {
      const list = await run(() => api.listExports(sid))
      if (list?.length) {
        const r = await run(() => api.getExport(sid, list[0].export_id))
        if (r) {
          setExp(r)
          const rec = (await run(() => api.getReceipt(sid, r.export_id, 'json') as Promise<Receipt>)) || null
          if (rec) setReceipt(rec)
        }
      }
    }
    setStage(index)
  }

  const formatTime = `${Math.floor(seconds / 60).toString().padStart(2, '0')}:${(seconds % 60).toString().padStart(2, '0')}`
  const progress = files.length ? (scan ? (link ? (purpose ? (exp ? 100 : 80) : 60) : 40) : 20) : 0
  const disabled = (index: Stage) =>
    index > 0 && (index === 1 ? !files.length : index === 2 ? !scan : index === 3 ? !link : index === 4 ? !purpose : index === 5 ? !exp : false)

  return (
    <div className="app-shell">
      <header className="topbar">
        <a className="brand" href="#" aria-label="DataMap home">
          <span className="brand-mark">
            <Network size={20} />
          </span>
          <span>
            <strong>datamap</strong>
            <small>PRIVACY WORKSPACE</small>
          </span>
        </a>
        <div className="top-meta">
          <span className="mode-pill">
            <span className="pulse-dot" /> {api.mode === 'MOCK' ? 'MOCK MODE' : 'LIVE API'}
          </span>
          <span className={cx('connection', backendStatus === 'Backend unavailable' && 'offline')}>
            <span className="online-dot" />
            {backendStatus}
          </span>
          <span className={cx('session-time', seconds < 300 && 'urgent')}>
            <Clock3 size={14} />
            {formatTime}
          </span>
          <button
            className="button button-secondary small"
            aria-label="Verify persisted receipt"
            onClick={() => {
              setLookupError('')
              setLookedUpReceipt(null)
              setShowVerifyReceipt(true)
            }}
          >
            <BadgeCheck size={14} />
            <span>Verify receipt</span>
          </button>
          <button className="icon-button" aria-label="Help" onClick={() => setShowHelp(!showHelp)}>
            <CircleHelp size={18} />
          </button>
          <button className="delete-button" onClick={() => setConfirmDelete(true)}>
            <Trash2 size={15} />
            <span>Delete my data</span>
          </button>
        </div>
      </header>

      {showHelp && (
        <div className="help-pop">
          <strong>Private by design</strong>
          <p>Your session is temporary. Uploaded files are processed in RAM only and are never written to disk, logs, or PostgreSQL.</p>
          <button onClick={() => setShowHelp(false)}>Got it</button>
        </div>
      )}

      <div className="workspace">
        <aside className="sidebar">
          <div className="workspace-label">WORKSPACE</div>
          <div className="session-card">
            <div className="session-icon">
              <LockKeyhole size={16} />
            </div>
            <div>
              <span>Temporary session</span>
              <small>{sid ? `${sid.slice(0, 8)}••••${sid.slice(-4)}` : 'Starting…'}</small>
            </div>
            <span className="live-indicator" />
          </div>
          <nav aria-label="Data privacy workflow" className="step-nav">
            {stageNames.map((name, i) => {
              const Icon = icons[i]
              const complete = i === 0 ? files.length > 0 : i === 1 ? !!scan : i === 2 ? !!link : i === 3 ? !!purpose : i === 4 ? !!exp : !!receipt
              const blocked = disabled(i as Stage)
              return (
                <button
                  key={name}
                  className={cx('step-link', stage === i && 'active', complete && stage !== i && 'complete', blocked && 'blocked')}
                  onClick={() => !blocked && loadStage(i as Stage)}
                  disabled={blocked}
                >
                  <span className="step-icon">{complete && stage !== i ? <Check size={15} /> : <Icon size={16} />}</span>
                  <span className="step-copy">
                    <span>{name}</span>
                    <small>{complete ? 'Completed' : stage === i ? 'In progress' : blocked ? 'Not started' : 'Ready to review'}</small>
                  </span>
                  {stage === i && <ChevronRight size={15} className="step-chevron" />}
                </button>
              )
            })}
          </nav>
          <div className="sidebar-bottom">
            <div className="privacy-card">
              <span className="privacy-icon">
                <Shield size={17} />
              </span>
              <div>
                <strong>Your data stays yours</strong>
                <p>Session data is cleared when you delete it or when your session expires.</p>
              </div>
            </div>
            <div className="build-label">
              DATAMAP <span>·</span> API CONTRACT V1.0
            </div>
          </div>
        </aside>

        <main className="main-area">
          <div className="content-wrap">
            <div className="breadcrumb">
              <span>Workspace</span>
              <ChevronRight size={13} />
              <strong>{stageNames[stage]}</strong>
              <span className="crumb-right">
                Session expires in <b>{formatTime}</b>
              </span>
            </div>

            {errorMsg && (
              <div className="error-banner" role="alert">
                <AlertTriangle size={17} />
                <span>{errorMsg}</span>
                <button aria-label="Dismiss error" onClick={() => setErrorMsg('')}>
                  <X size={16} />
                </button>
                {errorMsg.includes('expired') && (
                  <button className="text-link" onClick={startFresh}>
                    Start a new session
                  </button>
                )}
              </div>
            )}

            {notice && (
              <div className="notice-banner">
                <CheckCircle2 size={16} />
                <span>{notice}</span>
                <button aria-label="Dismiss notice" onClick={() => setNotice('')}>
                  <X size={15} />
                </button>
              </div>
            )}

            <div className="page-heading">
              <div>
                <div className="eyebrow">{stage === 0 ? 'DATA INTAKE' : `STAGE 0${stage + 1} / 06`}</div>
                <h1>
                  {
                    [
                      'Start with your data',
                      'Discover hidden privacy risks',
                      'Understand how datasets connect',
                      'Define how your data will be shared',
                      'Protect your dataset',
                      'Your release receipt',
                    ][stage]
                  }
                </h1>
                <p>
                  {
                    [
                      'Upload datasets to discover hidden identifiers, privacy risks, and safer ways to share.',
                      'See identifiers, sensitive clues, and confidence levels across every uploaded file.',
                      'Map the connections between datasets and see how combined fields can expose records.',
                      'Declare a sharing purpose and tailor a privacy plan to the recipient.',
                      'Apply transformations and measure the outcome against tested privacy checks.',
                      'A clear record of what changed, what was tested, and what remains out of scope.',
                    ][stage]
                  }
                </p>
              </div>
              <div className="heading-side">
                <span className="dataset-count">
                  <Database size={15} />
                  {files.length} dataset{files.length === 1 ? '' : 's'}
                </span>
              </div>
            </div>

            <div className="progress-track">
              <div className="progress-fill" style={{ width: `${progress}%` }} />
            </div>

            {stage === 0 && (
              <section className="screen-grid">
                <div className="main-column">
                  <div
                    className="upload-card"
                    onDragOver={(e) => e.preventDefault()}
                    onDrop={(e) => {
                      e.preventDefault()
                      void handleFiles(e.dataTransfer.files)
                    }}
                  >
                    <input
                      ref={inputRef}
                      type="file"
                      accept=".csv,.xlsx"
                      multiple
                      hidden
                      onChange={(e) => {
                        void handleFiles(e.target.files)
                        e.currentTarget.value = ''
                      }}
                    />
                    <div className="upload-art">
                      <CloudUpload size={24} />
                    </div>
                    <h2>Drop your files here</h2>
                    <p>or choose files from your device. Your contents stay in volatile memory during this session.</p>
                    <button className="button button-primary" onClick={() => inputRef.current?.click()} disabled={busy}>
                      <Upload size={16} />
                      Browse files
                    </button>
                    <div className="upload-limits">
                      CSV or XLSX <span /> Up to {config?.limits.max_files || 3} files <span /> Max{' '}
                      {bytes(config?.limits.max_file_bytes || 10485760)} each
                    </div>
                  </div>

                  {files.length > 0 && (
                    <div className="card file-list-card">
                      <div className="card-heading">
                        <div>
                          <h3>Session datasets</h3>
                          <p>Files are held only in server RAM for this temporary session.</p>
                        </div>
                        <span className="soft-count">
                          {files.length} / {config?.limits.max_files || 3}
                        </span>
                      </div>
                      {files.map((file) => (
                        <div className="file-row" key={file.file_id}>
                          <span className="file-type-icon">
                            <FileSpreadsheet size={18} />
                          </span>
                          <div className="file-info">
                            <strong>{file.name}</strong>
                            <small>
                              {file.type.toUpperCase()} · {bytes(file.size_bytes)} · {file.row_count.toLocaleString()} rows ·{' '}
                              {file.column_count} cols
                            </small>
                          </div>
                          <span className="file-success">
                            <CheckCircle2 size={15} />
                            Ready
                          </span>
                          <button className="icon-button" aria-label={`Remove ${file.name}`} onClick={() => void removeFile(file.file_id)}>
                            <X size={15} />
                          </button>
                        </div>
                      ))}
                      <div className="file-actions">
                        <button className="button button-primary" onClick={scanNow} disabled={busy}>
                          {busy ? <LoaderCircle className="spin" size={16} /> : <ScanSearch size={16} />}
                          Run privacy scan
                          <ArrowRight size={15} />
                        </button>
                        <span>Next: identify columns and hidden clues</span>
                      </div>
                    </div>
                  )}
                </div>

                <aside className="right-column">
                  <div className="card demo-card">
                    <div className="demo-icon">
                      <Activity size={18} />
                    </div>
                    <div className="eyebrow">QUICK START</div>
                    <h3>Explore with benchmark data</h3>
                    <p>Upload three synthetic datasets directly into the session — university or Company HR. Zero real personal information.</p>
                    <button className="button button-secondary full" onClick={() => loadDemo('college')} disabled={busy || !sid}>
                      <Play size={15} />
                      Load College benchmark
                    </button>
                    <div className="demo-contents">
                      <span>
                        <Check size={13} />
                        Admissions (400)
                      </span>
                      <span>
                        <Check size={13} />
                        Scholarships (240)
                      </span>
                      <span>
                        <Check size={13} />
                        Placements (120)
                      </span>
                    </div>
                    <button
                      className="button button-secondary full"
                      style={{ marginTop: '0.65rem' }}
                      onClick={() => loadDemo('hr')}
                      disabled={busy || !sid}
                    >
                      <Play size={15} />
                      Load Company HR demo
                    </button>
                    <div className="demo-contents">
                      <span>
                        <Check size={13} />
                        Employees (360)
                      </span>
                      <span>
                        <Check size={13} />
                        Payroll (220)
                      </span>
                      <span>
                        <Check size={13} />
                        Benefits (150)
                      </span>
                    </div>
                  </div>
                  <div className="mini-note">
                    <LockKeyhole size={15} />
                    <p>
                      <strong>Privacy first</strong>
                      <br />
                      File contents are never persisted in browser storage, server temp files, logs, or PostgreSQL.
                    </p>
                  </div>
                </aside>
              </section>
            )}

            {stage === 1 && (
              <ScanScreen
                scan={scan}
                files={files}
                busy={busy}
                onScan={scanNow}
                onNext={() => loadStage(2)}
                filter={filter}
                setFilter={setFilter}
                query={query}
                setQuery={setQuery}
                onSelect={setSelectedFinding}
                persistence={config?.persistence}
                aiStatus={aiStatus}
                aiResult={aiScanResult}
                aiBusy={aiBusyScope === 'SCAN'}
                aiError={aiErrors.SCAN || ''}
                onAnalyzeAi={() => requestAiAnalysis({ scope: 'SCAN' })}
                onDismissAiError={() => setAiErrors((p) => ({ ...p, SCAN: '' }))}
              />
            )}

            {stage === 2 && (
              <LinkScreen
                sid={sid}
                link={link}
                files={files}
                busy={busy}
                maxReplayFacts={config?.limits.max_replay_facts || 10}
                onLink={linkNow}
                onPreviewFile={openFilePreview}
                onNext={() => loadStage(3)}
                aiStatus={aiStatus}
                aiResult={aiLinkRiskResult}
                aiBusy={aiBusyScope === 'LINK_RISK'}
                aiError={aiErrors.LINK_RISK || ''}
                lastReplayContext={lastReplayContext}
                onReplayRun={setLastReplayContext}
                onAnalyzeAi={() =>
                  requestAiAnalysis({
                    scope: 'LINK_RISK',
                    replay: lastReplayContext || undefined,
                  })
                }
                onDismissAiError={() => setAiErrors((p) => ({ ...p, LINK_RISK: '' }))}
              />
            )}

            {stage === 3 && (
              <PurposeScreen
                config={config}
                files={files}
                activeFile={activeFile}
                setActiveFile={handleSelectActiveFile}
                recipient={recipient}
                setRecipient={setRecipient}
                preset={preset}
                setPreset={setPreset}
                purposeText={purposeText}
                setPurposeText={setPurposeText}
                needed={needed}
                setNeeded={setNeeded}
                scopeDept={scopeDept}
                setScopeDept={setScopeDept}
                deptOptions={deptOptions}
                busy={busy}
                onSubmit={purposeNow}
                aiStatus={aiStatus}
                aiResult={aiPurposeResult}
                aiBusy={aiBusyScope === 'PURPOSE_RECOMMENDATIONS'}
                aiError={aiErrors.PURPOSE_RECOMMENDATIONS || ''}
                onAnalyzeAi={() =>
                  requestAiAnalysis({
                    scope: 'PURPOSE_RECOMMENDATIONS',
                    file_id: activeFile,
                    recipient_type: recipient,
                    needed_fields: needed,
                    threshold_preset: preset,
                  })
                }
                onDismissAiError={() => setAiErrors((p) => ({ ...p, PURPOSE_RECOMMENDATIONS: '' }))}
              />
            )}

            {stage === 4 && (
              <ApplyScreen
                purpose={purpose}
                scan={scan}
                link={link}
                exp={exp}
                transforms={transforms}
                setTransforms={setTransforms}
                setEdited={setEdited}
                edited={edited}
                busy={busy}
                onApply={exportNow}
                onResetExport={() => setExp(null)}
                onPreviewExport={openExportPreview}
                onReceipt={() => setStage(5)}
                aiStatus={aiStatus}
                aiResult={aiPurposeResult}
                aiBusy={aiBusyScope === 'PURPOSE_RECOMMENDATIONS'}
                aiError={aiErrors.PURPOSE_RECOMMENDATIONS || ''}
                onAnalyzeAi={() =>
                  requestAiAnalysis({
                    scope: 'PURPOSE_RECOMMENDATIONS',
                    file_id: purpose?.file_id || activeFile,
                    recipient_type: recipient,
                    needed_fields: needed,
                    threshold_preset: purpose?.preset || preset,
                  })
                }
                onDismissAiError={() => setAiErrors((p) => ({ ...p, PURPOSE_RECOMMENDATIONS: '' }))}
              />
            )}

            {stage === 5 && (
              <ReceiptScreen
                exp={exp}
                receipt={receipt}
                busy={busy}
                onRefresh={showReceipt}
                onPreviewExport={openExportPreview}
                onOpenReceipt={async (format) => {
                  if (!exp) return
                  const r = await run(() => api.getReceipt(sid, exp.export_id, format))
                  if (!r) return
                  if (format === 'html') {
                    const blob = new Blob([r as string], { type: 'text/html' })
                    window.open(URL.createObjectURL(blob), '_blank', 'noopener,noreferrer')
                  } else {
                    const blob = new Blob([JSON.stringify(r, null, 2)], { type: 'application/json' })
                    downloadBlob(blob, `receipt-${exp.export_id}.json`)
                  }
                }}
                onDownload={async () => {
                  if (!exp) return
                  if (exp.verdict === 'NEEDS_CHANGES' && !window.confirm('This export needs changes. Download it anyway?')) return
                  const result = await run(() => api.download(sid, exp.export_id))
                  if (result) downloadBlob(result.blob, result.filename)
                }}
              />
            )}
          </div>

          <footer className="footer">
            <span>Understand your data. Control your privacy. Share with confidence.</span>
            <span>Results are tested estimates, not proof of anonymity.</span>
          </footer>
        </main>
      </div>

      {selectedFinding && (
        <div className="drawer-backdrop" onClick={() => setSelectedFinding(null)}>
          <aside className="detail-drawer" onClick={(e) => e.stopPropagation()}>
            <div className="drawer-top">
              <div>
                <div className="eyebrow">FINDING DETAIL</div>
                <h2>{selectedFinding.column}</h2>
              </div>
              <button className="icon-button" onClick={() => setSelectedFinding(null)} aria-label="Close details">
                <X size={18} />
              </button>
            </div>
            <div className="drawer-tags">
              <span className={cx('tag', selectedFinding.flagged ? 'tag-risk' : 'tag-neutral')}>
                {selectedFinding.flagged ? 'Flagged' : 'Not flagged'}
              </span>
              <span className="tag tag-neutral">{selectedFinding.confidence ? humanize(selectedFinding.confidence) : 'No confidence'}</span>
            </div>
            <h4>Detection label</h4>
            <p>{humanize(selectedFinding.label)}</p>
            <h4>Explanation</h4>
            <p>{selectedFinding.explanation}</p>
            <h4>Detection reasons</h4>
            <div className="reason-list">
              {selectedFinding.reasons.map((r) => (
                <span key={r}>{humanize(r)}</span>
              ))}
            </div>
            {selectedFinding.clues.length > 0 && (
              <>
                <h4>Hidden clues</h4>
                {selectedFinding.clues.map((c, i) => (
                  <div className="clue-box" key={i}>
                    <strong>{humanize(c.type)}</strong>
                    <p>{c.detail}</p>
                    <small>May reveal: {c.reveals.map(humanize).join(', ')}</small>
                  </div>
                ))}
              </>
            )}
            {selectedFinding.hit_counts && (
              <>
                <h4>Matched categories</h4>
                <p>
                  {Object.entries(selectedFinding.hit_counts)
                    .map(([k, v]) => `${v} ${k}`)
                    .join(' · ')}
                </p>
              </>
            )}
            {selectedFinding.masked_sample && (
              <>
                <h4>Masked sample</h4>
                <code className="masked-code">{selectedFinding.masked_sample}</code>
              </>
            )}
          </aside>
        </div>
      )}

      {previewData && (
        <div className="modal-backdrop" onClick={() => setPreviewData(null)}>
          <section className="confirm-modal" style={{ width: 'min(900px, calc(100% - 32px))' }} onClick={(e) => e.stopPropagation()}>
            <div className="drawer-top">
              <div>
                <div className="eyebrow">DATA PREVIEW</div>
                <h2 style={{ margin: '6px 0 0', fontSize: 17 }}>{previewData.title}</h2>
              </div>
              <button className="icon-button" onClick={() => setPreviewData(null)} aria-label="Close preview">
                <X size={18} />
              </button>
            </div>
            <div className="table-scroll" style={{ marginTop: 14, maxHeight: 380 }}>
              <table>
                <thead>
                  <tr>
                    <th>ROW REF</th>
                    {previewData.data.columns.map((c) => (
                      <th key={c.name}>
                        {c.name} <small style={{ display: 'inline', fontWeight: 500 }}>({c.display})</small>
                      </th>
                    ))}
                  </tr>
                </thead>
                <tbody>
                  {previewData.data.rows.map((r) => (
                    <tr key={r.row_ref}>
                      <td>
                        <code>{r.row_ref}</code>
                      </td>
                      {r.cells.map((cell, idx) => (
                        <td key={idx}>{cell ?? '—'}</td>
                      ))}
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          </section>
        </div>
      )}

      {confirmDelete && (
        <div className="modal-backdrop">
          <section className="confirm-modal" role="dialog" aria-modal="true" aria-labelledby="delete-title">
            <span className="modal-icon">
              <Trash2 size={19} />
            </span>
            <h2 id="delete-title">Delete this session?</h2>
            <p>Uploaded files, parsed tables, findings, and exports will be purged from session memory. This cannot be undone.</p>
            <div className="modal-actions">
              <button className="button button-secondary" onClick={() => setConfirmDelete(false)}>
                Keep session
              </button>
              <button className="button button-danger" onClick={removeSession} disabled={busy}>
                Delete my data
              </button>
            </div>
          </section>
        </div>
      )}

      {showVerifyReceipt && (
        <div className="modal-backdrop" onClick={() => setShowVerifyReceipt(false)}>
          <section
            className="confirm-modal"
            style={{ maxWidth: 560, textAlign: 'left' }}
            role="dialog"
            aria-modal="true"
            aria-labelledby="verify-receipt-title"
            onClick={(e) => e.stopPropagation()}
          >
            <div className="drawer-top">
              <span className="modal-icon" style={{ background: '#e7f5ef', color: '#0f766e' }}>
                <BadgeCheck size={19} />
              </span>
              <button className="icon-button" onClick={() => setShowVerifyReceipt(false)} aria-label="Close verify receipt dialog">
                <X size={18} />
              </button>
            </div>
            <h2 id="verify-receipt-title">Verify persisted release receipt</h2>
            <p>
              Look up a metadata-only release receipt directly from PostgreSQL — even after your session and uploaded files have been deleted from memory.
            </p>
            <div style={{ display: 'flex', gap: 8, marginTop: 12 }}>
              <input
                aria-label="Release ID"
                value={lookupReceiptId}
                onChange={(e) => setLookupReceiptId(e.target.value)}
                onKeyDown={(e) => {
                  if (e.key === 'Enter') void verifyPersistedReceiptNow()
                }}
                placeholder="Enter release_id (e.g. x_a1b2c3d4)"
                style={{ flex: 1, padding: '8px 10px', borderRadius: 8, border: '1px solid #d4d8dd' }}
              />
              <button className="button button-primary" onClick={verifyPersistedReceiptNow} disabled={lookupBusy}>
                {lookupBusy ? <LoaderCircle className="spin" size={14} /> : <Database size={14} />}
                Check PostgreSQL
              </button>
            </div>
            {lookupError && (
              <div className="error-banner" role="alert" style={{ marginTop: 12, marginBottom: 0 }}>
                <AlertTriangle size={15} />
                <span>{lookupError}</span>
              </div>
            )}
            {lookedUpReceipt && (
              <div style={{ marginTop: 14, padding: 12, borderRadius: 10, border: '1px solid #d7e3df', background: '#f7faf9', fontSize: 13 }}>
                <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 8 }}>
                  <strong>{lookedUpReceipt.release_id}</strong>
                  <span className={cx('tag', lookedUpReceipt.verdict === 'PASSED_TESTED_SCENARIOS' ? 'tag-pass' : 'tag-warn')}>
                    {lookedUpReceipt.verdict}
                  </span>
                </div>
                <div style={{ display: 'grid', gap: 4 }}>
                  <div><strong>Exported file:</strong> {lookedUpReceipt.export.filename} ({lookedUpReceipt.export.row_count} rows)</div>
                  <div><strong>Source file:</strong> {lookedUpReceipt.source.name}</div>
                  <div><strong>Created:</strong> {lookedUpReceipt.created_at}</div>
                  <div style={{ wordBreak: 'break-all' }}><strong>Output SHA-256:</strong> <code>{lookedUpReceipt.export.sha256}</code></div>
                  <div>
                    <strong>Checks:</strong>{' '}
                    {lookedUpReceipt.tests_run.map((t) => `${t.id}: ${t.result}`).join(' · ')}
                  </div>
                </div>
              </div>
            )}
          </section>
        </div>
      )}

      {pendingAiRequest && (
        <AiConsentModal
          aiStatus={aiStatus}
          busy={aiBusyScope !== null}
          onCancel={() => setPendingAiRequest(null)}
          onConfirm={() => {
            const req = pendingAiRequest
            setPendingAiRequest(null)
            void executeAiAnalysis(req, true)
          }}
        />
      )}

      {busy && (
        <div className="busy-indicator">
          <LoaderCircle className="spin" size={15} />
          Processing securely…
        </div>
      )}
    </div>
  )
}

function ScanScreen({
  scan,
  files,
  busy,
  onScan,
  onNext,
  filter,
  setFilter,
  query,
  setQuery,
  onSelect,
  persistence,
  aiStatus,
  aiResult,
  aiBusy,
  aiError,
  onAnalyzeAi,
  onDismissAiError,
}: {
  scan: ScanResult | null
  files: FileSummary[]
  busy: boolean
  onScan: () => void
  onNext: () => void
  filter: string
  setFilter: (v: string) => void
  query: string
  setQuery: (v: string) => void
  onSelect: (f: Finding) => void
  persistence?: AppConfig['persistence']
  aiStatus: AiStatusResponse | null
  aiResult: AiAnalysisResponse | null
  aiBusy: boolean
  aiError: string
  onAnalyzeAi: () => void
  onDismissAiError: () => void
}) {
  const [fileFilter, setFileFilter] = useState('all')
  const findings = scan?.findings || []
  const visible = findings.filter(
    (f) =>
      (filter === 'All findings' ||
        (filter === 'Flagged' ? f.flagged : filter === 'Unflagged' ? !f.flagged : f.confidence === filter.toLowerCase())) &&
      (fileFilter === 'all' || f.file_id === fileFilter) &&
      f.column.toLowerCase().includes(query.toLowerCase()),
  )
  const labelFor = (id: string) => files.find((f) => f.file_id === id)?.name || id
  if (!scan) {
    return (
      <div className="empty-state card">
        <span className="empty-icon">
          <ScanSearch size={24} />
        </span>
        <h2>Ready to scan your datasets</h2>
        <p>DataMap checks every column for direct identifiers and indirect clues.</p>
        <button className="button button-primary" onClick={onScan} disabled={busy}>
          <ScanSearch size={16} />
          Run privacy scan
        </button>
      </div>
    )
  }
  return (
    <>
      <div className="metrics-grid">
        {[
          { label: 'Files scanned', value: scan.summary.files, sub: 'Datasets processed', icon: Database },
          { label: 'Columns scanned', value: scan.summary.columns_scanned, sub: 'Across all datasets', icon: Layers3 },
          { label: 'Flagged columns', value: scan.summary.identifier_columns, sub: 'Review recommended', icon: Fingerprint },
          {
            label: 'Hidden clues',
            value: scan.summary.hidden_clues,
            sub: `${scan.summary.low_confidence_columns} low confidence`,
            icon: KeyRound,
          },
        ].map((m) => (
          <Metric key={m.label} {...m} />
        ))}
      </div>
      {persistence?.enabled && (
        <div className="info-banner">
          <LockKeyhole size={15} />
          <span>
            <strong>Metadata persistence:</strong> {persistence.stores.map(humanize).join(', ')}. Raw cell values are never stored.
          </span>
        </div>
      )}
      <div className="card table-card">
        <div className="card-heading">
          <div>
            <h3>Column findings</h3>
            <p>Every column is assessed. Select a row to inspect the rationale.</p>
          </div>
          <button className="button button-secondary small" onClick={onScan} disabled={busy}>
            <RefreshCw size={14} />
            Re-run scan
          </button>
        </div>
        <div className="table-tools">
          <div className="search-box">
            <ScanSearch size={15} />
            <input aria-label="Search columns" placeholder="Search columns…" value={query} onChange={(e) => setQuery(e.target.value)} />
          </div>
          <select aria-label="Filter findings" value={filter} onChange={(e) => setFilter(e.target.value)}>
            {['All findings', 'Flagged', 'Unflagged', 'High', 'Medium', 'Low'].map((x) => (
              <option key={x}>{x}</option>
            ))}
          </select>
          <select aria-label="Filter file" value={fileFilter} onChange={(e) => setFileFilter(e.target.value)}>
            <option value="all">All datasets</option>
            {files.map((f) => (
              <option key={f.file_id} value={f.file_id}>
                {f.name}
              </option>
            ))}
          </select>
        </div>
        <div className="table-scroll">
          <table>
            <thead>
              <tr>
                <th>DATASET / COLUMN</th>
                <th>DETECTION</th>
                <th>CONFIDENCE</th>
                <th>STATUS</th>
                <th>REASONS</th>
                <th>MASKED SAMPLE</th>
              </tr>
            </thead>
            <tbody>
              {visible.map((f) => (
                <tr key={`${f.file_id}-${f.column}`} onClick={() => onSelect(f)} tabIndex={0} onKeyDown={(e) => e.key === 'Enter' && onSelect(f)}>
                  <td>
                    <strong>{f.column}</strong>
                    <small>{labelFor(f.file_id)}</small>
                  </td>
                  <td>{humanize(f.label)}</td>
                  <td>{f.confidence ? <span className={cx('confidence', `confidence-${f.confidence}`)}>{f.confidence.toUpperCase()}</span> : '—'}</td>
                  <td>
                    <span className={cx('status-dot', f.flagged ? 'status-flag' : 'status-clear')} />
                    {f.flagged ? 'Flagged' : 'Clear'}
                  </td>
                  <td>{f.reasons.slice(0, 2).map(humanize).join(' · ')}</td>
                  <td>
                    <code>
                      {f.masked_sample ||
                        (f.hit_counts
                          ? Object.entries(f.hit_counts)
                              .map(([k, v]) => `${v} ${k}`)
                              .join(', ')
                          : '—')}
                    </code>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
          {visible.length === 0 && <div className="table-empty">No findings match these filters.</div>}
        </div>
        <div className="table-foot">
          Showing {visible.length} of {findings.length} columns <span>Scan completed in {(scan.duration_ms / 1000).toFixed(2)} seconds</span>
        </div>
      </div>
      <AiScanPanel
        aiStatus={aiStatus}
        result={aiResult}
        busy={aiBusy}
        error={aiError}
        onAnalyze={onAnalyzeAi}
        onDismissError={onDismissAiError}
      />
      <div className="screen-bottom">
        <p>
          <Shield size={15} />
          Unmasked identifier values are never shown.
        </p>
        <button className="button button-primary" onClick={onNext}>
          Continue to link analysis
          <ArrowRight size={15} />
        </button>
      </div>
    </>
  )
}

function Metric({ label, value, sub, icon: Icon }: { label: string; value: string | number; sub: string; icon: typeof Database }) {
  return (
    <div className="metric-card">
      <span className="metric-icon">
        <Icon size={17} />
      </span>
      <span className="metric-label">{label}</span>
      <strong>{value}</strong>
      <small>{sub}</small>
    </div>
  )
}

function LinkScreen({
  sid,
  link,
  files,
  busy,
  maxReplayFacts,
  onLink,
  onPreviewFile,
  onNext,
  aiStatus,
  aiResult,
  aiBusy,
  aiError,
  lastReplayContext,
  onReplayRun,
  onAnalyzeAi,
  onDismissAiError,
}: {
  sid: string
  link: LinkResult | null
  files: FileSummary[]
  busy: boolean
  maxReplayFacts: number
  onLink: () => void
  onPreviewFile: (fid: string, name: string) => void
  onNext: () => void
  aiStatus: AiStatusResponse | null
  aiResult: AiAnalysisResponse | null
  aiBusy: boolean
  aiError: string
  lastReplayContext: { target: { file_id: string; row_ref: string }; facts: string[] } | null
  onReplayRun: (ctx: { target: { file_id: string; row_ref: string }; facts: string[] }) => void
  onAnalyzeAi: () => void
  onDismissAiError: () => void
}) {
  if (!link) {
    return (
      <div className="empty-state card">
        <span className="empty-icon">
          <GitBranch size={24} />
        </span>
        <h2>Map connections across files</h2>
        <p>Link analysis uses the scan findings to identify shared keys and quasi-identifiers.</p>
        <button className="button button-primary" onClick={onLink} disabled={busy}>
          <GitBranch size={16} />
          Run link analysis
        </button>
      </div>
    )
  }
  const names = (id: string) => files.find((f) => f.file_id === id)?.name || id
  return (
    <>
      <div className="link-summary">
        <div className="summary-copy">
          <div className="eyebrow">RELATIONSHIP MAP</div>
          <h2>{link.join_keys.length} connections found</h2>
          <p>Coverage is shown in both directions. A key qualifies when at least one direction meets the contract threshold.</p>
        </div>
        <div className="file-nodes">
          {files.map((f, i) => (
            <div className="file-node" key={f.file_id}>
              <span className="node-number">0{i + 1}</span>
              <FileSpreadsheet size={18} />
              <strong>{f.name}</strong>
              <small>{f.row_count.toLocaleString()} rows</small>
            </div>
          ))}
        </div>
      </div>

      <div className="card table-card">
        <div className="card-heading">
          <div>
            <h3>Discovered join keys</h3>
            <p>Only relationships discovered from column headers and normalised value overlap are shown.</p>
          </div>
          <div style={{ display: 'flex', gap: 8 }}>
            {files[0] && (
              <button className="button button-secondary small" onClick={() => onPreviewFile(files[0].file_id, files[0].name)} disabled={busy}>
                <Eye size={14} />
                Masked preview
              </button>
            )}
            <button className="button button-secondary small" onClick={onLink} disabled={busy}>
              <RefreshCw size={14} />
              Refresh
            </button>
          </div>
        </div>
        {link.join_keys.length === 0 ? (
          <div className="single-file-note">
            <span className="info-icon">
              <InfoIcon />
            </span>
            <div>
              <strong>Single-file session</strong>
              <p>Link analysis can still assess per-file risk, but there are no cross-file join keys. Replay becomes available after adding a second dataset.</p>
            </div>
          </div>
        ) : (
          <div className="join-list">
            {link.join_keys.map((k) => (
              <div className="join-row" key={k.join_key_id}>
                <span className="join-mark">
                  <GitBranch size={16} />
                </span>
                <div className="join-path">
                  <strong>
                    {names(k.file_a)} <span>{k.col_a}</span>
                  </strong>
                  <ArrowRight size={15} />
                  <strong>
                    {names(k.file_b)} <span>{k.col_b}</span>
                  </strong>
                </div>
                <div className="coverage-pair">
                  <div>
                    <small>A → B</small>
                    <strong>{(k.coverage_a_in_b * 100).toFixed(0)}%</strong>
                  </div>
                  <div>
                    <small>B → A</small>
                    <strong>{(k.coverage_b_in_a * 100).toFixed(0)}%</strong>
                  </div>
                </div>
                <span className={cx('tag', k.needs_review ? 'tag-warn' : 'tag-good')}>{k.needs_review ? 'Needs review' : 'Key confirmed'}</span>
                <div className="method-cell">
                  <small>{humanize(k.method)}</small>
                  <span>
                    {k.counts.a_in_b}/{k.counts.a_values} · {k.counts.b_in_a}/{k.counts.b_values}
                  </span>
                </div>
                {k.needs_review && <div className="review-note">{k.review_reasons.map(humanize).join(' · ')}</div>}
              </div>
            ))}
          </div>
        )}
      </div>

      <div className="risk-grid">
        <div className="card risk-card">
          <div className="card-heading">
            <div>
              <h3>Re-identification risk</h3>
              <p>Uniqueness within each quasi-identifier set</p>
            </div>
            <span className="eyebrow">PER DATASET</span>
          </div>
          {link.risk.results.map((r) => (
            <div className="risk-file" key={r.file_id || r.scope}>
              <div className="risk-file-title">
                <strong>{r.file_id ? names(r.file_id) : 'Joined view'}</strong>
                <span className={cx('k-pill', r.k < 5 ? 'k-risk' : 'k-ok')}>k = {r.k}</span>
              </div>
              <div className="risk-stats">
                <div>
                  <small>Rows</small>
                  <strong>{r.row_count}</strong>
                </div>
                <div>
                  <small>Groups</small>
                  <strong>{r.group_count}</strong>
                </div>
                <div>
                  <small>Unique</small>
                  <strong>{r.unique_rows}</strong>
                </div>
                <div>
                  <small>Unique ratio</small>
                  <strong>{(r.unique_ratio * 100).toFixed(1)}%</strong>
                </div>
              </div>
              <div className="qi-tags">
                {r.qi_columns.map((c) => (
                  <span key={c}>{c}</span>
                ))}
              </div>
              {r.small_groups.slice(0, 4).map((g, i) => {
                const labelText = g.values
                  ? Object.entries(g.values)
                      .filter(([, val]) => val !== null)
                      .map(([k, val]) => `${k}: ${val}`)
                      .join(', ')
                  : 'Values hidden by privacy settings'
                return (
                  <div className="small-group" key={i}>
                    <AlertTriangle size={13} />
                    <span>
                      Small group · {labelText} · {g.size} rows
                    </span>
                  </div>
                )
              })}
            </div>
          ))}
        </div>
        <ReplayCard sid={sid} link={link} files={files} maxFacts={maxReplayFacts} onReplayRun={onReplayRun} />
      </div>

      <AiLinkRiskPanel
        aiStatus={aiStatus}
        result={aiResult}
        busy={aiBusy}
        error={aiError}
        hasReplay={Boolean(lastReplayContext)}
        onAnalyze={onAnalyzeAi}
        onDismissError={onDismissAiError}
      />

      <div className="screen-bottom">
        <p>
          <Shield size={15} />
          Quasi-identifier values are controlled by server privacy settings.
        </p>
        <button className="button button-primary" onClick={onNext}>
          Continue to purpose plan
          <ArrowRight size={15} />
        </button>
      </div>
    </>
  )
}

function InfoIcon() {
  return <CircleHelp size={17} />
}

function ReplayCard({
  sid,
  link,
  files,
  maxFacts,
  onReplayRun,
}: {
  sid: string
  link: LinkResult
  files: FileSummary[]
  maxFacts: number
  onReplayRun: (ctx: { target: { file_id: string; row_ref: string }; facts: string[] }) => void
}) {
  const [targetFileId, setTargetFileId] = useState(link.base_file_id || files[0]?.file_id || 'f1')
  const [selected, setSelected] = useState('')
  const [result, setResult] = useState<ReplayResult | null>(null)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const [facts, setFacts] = useState<string[]>([])
  const [rows, setRows] = useState<RiskRows['rows']>([])

  const colsForFile = link.quasi_identifier_sets.find((q) => q.file_id === targetFileId)?.columns || []
  const otherFileCols = link.quasi_identifier_sets
    .filter((q) => q.file_id !== targetFileId)
    .flatMap((q) => q.columns.map((c) => `${q.file_id}.${c}`))
  const allFactOptions = [...colsForFile, ...otherFileCols]

  useEffect(() => {
    if (colsForFile.length) {
      setFacts(colsForFile.slice(0, Math.min(4, maxFacts)))
    }
    setResult(null)
  }, [targetFileId, colsForFile.join(','), maxFacts])

  useEffect(() => {
    if (!sid || !targetFileId) return
    let active = true
    api
      .riskRows(sid, targetFileId, 20)
      .then((r) => {
        if (!active) return
        setRows(r.rows)
        if (r.rows[0]) setSelected(r.rows[0].row_ref)
      })
      .catch(() => {})
    return () => {
      active = false
    }
  }, [sid, targetFileId])

  const runReplay = async () => {
    if (!sid || !selected || !facts.length) return
    setBusy(true)
    setError('')
    try {
      setResult(await api.replay(sid, { file_id: targetFileId, row_ref: selected }, facts))
      onReplayRun({ target: { file_id: targetFileId, row_ref: selected }, facts })
    } catch (e) {
      setResult(null)
      setError((e as Error).message)
    } finally {
      setBusy(false)
    }
  }

  const chosenRow = rows.find((row) => row.row_ref === selected)
  const rowPreview = chosenRow?.values
    ? Object.entries(chosenRow.values)
        .filter(([, value]) => value !== null)
        .map(([key, value]) => `${key}: ${value}`)
        .join(' · ') || 'Values hidden by privacy settings'
    : 'Values hidden by privacy settings'

  const basePool = Math.max(1, result?.steps[0]?.pool_size || 1)

  return (
    <div className="card replay-card">
      <div className="card-heading">
        <div>
          <h3>Replay simulation</h3>
          <p>See how a candidate pool narrows as quasi-identifier facts are combined.</p>
        </div>
        <span className="replay-icon">
          <Activity size={16} />
        </span>
      </div>
      {files.length < 2 ? (
        <div className="single-file-note compact">
          <p>Replay requires at least two datasets. Add another file to enable cross-dataset simulation.</p>
        </div>
      ) : (
        <>
          <div className="replay-controls">
            <label>
              Target dataset
              <select value={targetFileId} onChange={(e) => setTargetFileId(e.target.value)}>
                {files.map((f) => (
                  <option key={f.file_id} value={f.file_id}>
                    {f.name} ({f.file_id})
                  </option>
                ))}
              </select>
            </label>
            <label>
              Target row
              <select value={selected} onChange={(e) => setSelected(e.target.value)}>
                {rows.map((row) => (
                  <option key={row.row_ref} value={row.row_ref}>
                    {row.row_ref} · group size {row.group_size}
                  </option>
                ))}
              </select>
              <small>{rowPreview}</small>
            </label>
            <label>
              Facts ({facts.length} selected)
              <select
                multiple
                value={facts}
                onChange={(e) => setFacts(Array.from(e.target.selectedOptions, (x) => x.value).slice(0, maxFacts))}
              >
                {allFactOptions.map((c) => (
                  <option key={c} value={c}>
                    {c}
                  </option>
                ))}
              </select>
              <small>Choose 1–{maxFacts} quasi-identifiers (supports file.column cross-file facts). Names only sent.</small>
            </label>
            {error && <small style={{ color: '#a44f45' }}>{error}</small>}
            <button className="button button-secondary small" onClick={runReplay} disabled={busy || !facts.length || !selected}>
              {busy ? <LoaderCircle className="spin" size={14} /> : <Play size={14} />}
              Run Replay
            </button>
          </div>
          {result && (
            <div className="funnel">
              {result.steps.map((s, i) => (
                <div className="funnel-row" key={`${s.fact}-${i}`}>
                  <span className="funnel-index">{String(i).padStart(2, '0')}</span>
                  <span title={s.label || s.fact}>{s.label || humanize(s.fact)}</span>
                  <div className="funnel-bar-wrap">
                    <div className="funnel-bar" style={{ width: `${Math.max(3, Math.round((s.pool_size / basePool) * 100))}%` }} />
                  </div>
                  <strong>{s.pool_size}</strong>
                </div>
              ))}
              <p className="replay-disclaimer">{result.disclaimer}</p>
            </div>
          )}
        </>
      )}
    </div>
  )
}

function PurposeScreen({
  config,
  files,
  activeFile,
  setActiveFile,
  recipient,
  setRecipient,
  preset,
  setPreset,
  purposeText,
  setPurposeText,
  needed,
  setNeeded,
  scopeDept,
  setScopeDept,
  deptOptions,
  busy,
  onSubmit,
  aiStatus,
  aiResult,
  aiBusy,
  aiError,
  onAnalyzeAi,
  onDismissAiError,
}: {
  config: AppConfig | null
  files: FileSummary[]
  activeFile: string
  setActiveFile: (v: string) => void
  recipient: string
  setRecipient: (v: string) => void
  preset: string
  setPreset: (v: string) => void
  purposeText: string
  setPurposeText: (v: string) => void
  needed: string[]
  setNeeded: (v: string[]) => void
  scopeDept: string
  setScopeDept: (v: string) => void
  deptOptions: string[]
  busy: boolean
  onSubmit: () => void
  aiStatus: AiStatusResponse | null
  aiResult: AiAnalysisResponse | null
  aiBusy: boolean
  aiError: string
  onAnalyzeAi: () => void
  onDismissAiError: () => void
}) {
  const active = files.find((f) => f.file_id === activeFile) || files[0]
  const hasDeptCol = Boolean(
    active?.columns.some((c) => {
      const n = c.name.trim().toLowerCase()
      return n === 'department' || n === 'dept'
    }),
  )
  return (
    <>
      <div className="purpose-layout">
      <div className="card form-card">
        <div className="card-heading">
          <div>
            <h3>Sharing declaration</h3>
            <p>Describe the intended use, not a person or individual record.</p>
          </div>
          <span className="form-step">01</span>
        </div>
        <label className="field-label">
          Dataset
          <select value={active?.file_id || ''} onChange={(e) => setActiveFile(e.target.value)}>
            {files.map((f) => (
              <option key={f.file_id} value={f.file_id}>
                {f.name} ({f.file_id})
              </option>
            ))}
          </select>
        </label>
        <label className="field-label">
          Recipient type
          <select
            value={recipient}
            onChange={(e) => {
              const nextRec = e.target.value
              setRecipient(nextRec)
              if (nextRec !== 'internal') setScopeDept('')
              const next = config?.recipient_types.find((r) => r.id === nextRec)
              if (next) setPreset(next.preset)
            }}
          >
            {config?.recipient_types.map((r) => (
              <option key={r.id} value={r.id}>
                {humanize(r.id)}
              </option>
            ))}
          </select>
        </label>
        {recipient === 'internal' && hasDeptCol && (
          <label className="field-label">
            Scope to department (optional isolation)
            {deptOptions.length > 0 ? (
              <select value={scopeDept} onChange={(e) => setScopeDept(e.target.value)}>
                <option value="">All departments (unscoped — warns on cross-department exposure)</option>
                {deptOptions.map((d) => (
                  <option key={d} value={d}>
                    {d}
                  </option>
                ))}
              </select>
            ) : (
              <input
                value={scopeDept}
                onChange={(e) => setScopeDept(e.target.value)}
                placeholder="Leave blank for all departments, or enter e.g. Engineering"
              />
            )}
            <span className="field-hint">
              Excludes records belonging to other departments&apos; staff before verification and export.
            </span>
          </label>
        )}
        <label className="field-label">
          Purpose description
          <textarea
            rows={4}
            maxLength={config?.limits.max_purpose_chars || 500}
            value={purposeText}
            onChange={(e) => setPurposeText(e.target.value)}
            placeholder="Describe the research or operational purpose…"
          />
          <span className="field-hint">
            {purposeText.length} / {config?.limits.max_purpose_chars || 500} characters
          </span>
        </label>
        <div className="warning-inline">
          <AlertTriangle size={15} />
          <span>Do not include names, phone numbers, emails, Aadhaar numbers, or PAN numbers in the purpose description.</span>
        </div>
        <div className="field-label">
          Fields needed by recipient
          <p className="field-description">Select the fields required to fulfill the declared purpose.</p>
          <div className="field-checks">
            {active?.columns.map((c) => (
              <label key={c.name} className="check-row">
                <input
                  type="checkbox"
                  checked={needed.includes(c.name)}
                  onChange={(e) => setNeeded(e.target.checked ? [...needed, c.name] : needed.filter((x) => x !== c.name))}
                />
                <span>{c.name}</span>
              </label>
            ))}
          </div>
        </div>
        <div className="field-label">Privacy threshold</div>
        <div className="preset-grid">
          {config?.presets.map((p) => (
            <button key={p.id} className={cx('preset-option', preset === p.id && 'selected')} onClick={() => setPreset(p.id)}>
              <span>{humanize(p.id)}</span>
              <strong>k ≥ {p.k}</strong>
              {preset === p.id && <Check size={14} />}
            </button>
          ))}
        </div>
        <button className="button button-primary full submit-purpose" onClick={onSubmit} disabled={busy || !needed.length}>
          {busy ? <LoaderCircle className="spin" size={15} /> : <Shield size={15} />}
          Assess purpose and create plan
          <ArrowRight size={15} />
        </button>
      </div>

      <aside className="purpose-aside">
        <div className="purpose-aside-top">
          <span className="shield-illustration">
            <ShieldCheck size={24} />
          </span>
          <div className="eyebrow">PURPOSE LOCK</div>
          <h2>Privacy follows the purpose.</h2>
          <p>The same dataset can have different risks depending on who receives it and which fields they need.</p>
        </div>
        <div className="aside-rule">
          <span>01</span>
          <div>
            <strong>Declare the recipient</strong>
            <small>Who will receive the release?</small>
          </div>
        </div>
        <div className="aside-rule">
          <span>02</span>
          <div>
            <strong>Choose necessary fields</strong>
            <small>Only request what the purpose requires.</small>
          </div>
        </div>
        <div className="aside-rule">
          <span>03</span>
          <div>
            <strong>Set a protection threshold</strong>
            <small>Higher k values reduce uniqueness.</small>
          </div>
        </div>
        <div className="aside-private">
          <LockKeyhole size={15} />
          <span>Purpose metadata may be included in the release receipt.</span>
        </div>
      </aside>
      </div>
      <AiPurposePanel
        aiStatus={aiStatus}
        result={aiResult}
        busy={aiBusy}
        error={aiError}
        onAnalyze={onAnalyzeAi}
        onDismissError={onDismissAiError}
      />
    </>
  )
}

function ApplyScreen({
  purpose,
  scan,
  link,
  exp,
  transforms,
  setTransforms,
  setEdited,
  edited,
  busy,
  onApply,
  onResetExport,
  onPreviewExport,
  onReceipt,
  aiStatus,
  aiResult,
  aiBusy,
  aiError,
  onAnalyzeAi,
  onDismissAiError,
}: {
  purpose: PurposeResult | null
  scan: ScanResult | null
  link: LinkResult | null
  exp: ExportResult | null
  transforms: Transform[]
  setTransforms: (v: Transform[]) => void
  setEdited: (v: boolean) => void
  edited: boolean
  busy: boolean
  onApply: () => void
  onResetExport: () => void
  onPreviewExport: (eid: string, label: string) => void
  onReceipt: () => void
  aiStatus: AiStatusResponse | null
  aiResult: AiAnalysisResponse | null
  aiBusy: boolean
  aiError: string
  onAnalyzeAi: () => void
  onDismissAiError: () => void
}) {
  if (!purpose) {
    return (
      <div className="empty-state card">
        <h2>No privacy plan found</h2>
        <p>Complete Purpose &amp; Privacy Plan first.</p>
      </div>
    )
  }
  if (exp) {
    const pass = exp.verdict === 'PASSED_TESTED_SCENARIOS'
    const passedCount = exp.tests_run.filter((t) => t.result === 'PASS').length
    return (
      <>
        <div className={cx('verdict-banner', pass ? 'verdict-success' : 'verdict-warning')}>
          <span className="verdict-icon">{pass ? <ShieldCheck size={19} /> : <ShieldAlert size={19} />}</span>
          <div>
            <strong>{pass ? 'Passed tested scenarios' : 'Verification needs changes'}</strong>
            <p>HTTP success is separate from privacy verification. Review each re-test below.</p>
          </div>
          <span className={cx('tag', pass ? 'tag-good' : 'tag-warn')}>{humanize(exp.verdict)}</span>
        </div>

        <div className="card tests-card">
          <div className="card-heading">
            <div>
              <h3>Before and after verification</h3>
              <p>Post-release re-scan and linkage checks run directly on the exported CSV</p>
            </div>
            <div style={{ display: 'flex', gap: 8, alignItems: 'center' }}>
              <button className="button button-secondary small" onClick={() => onPreviewExport(exp.export_id, exp.filename)} disabled={busy}>
                <Eye size={14} />
                Preview output
              </button>
              <span className="tag tag-neutral">
                {passedCount}/{exp.tests_run.length} passed
              </span>
            </div>
          </div>
          <div className="compare-head">
            <span>METRIC</span>
            <span>BEFORE</span>
            <span>AFTER</span>
          </div>
          {[
            ['Direct identifier columns', 'direct_identifier_columns'],
            ['Retained join keys', 'retained_join_keys'],
            ['Rows unique on declared set', 'rows_unique_on_declared_set'],
            ['Minimum group size (k)', 'k'],
          ].map(([label, key]) => (
            <div className="compare-row" key={key}>
              <span>{label}</span>
              <span>{String(exp.before_metrics[key as keyof typeof exp.before_metrics])}</span>
              <strong className={key === 'k' ? 'good-value' : ''}>{String(exp.after_metrics[key as keyof typeof exp.after_metrics])}</strong>
            </div>
          ))}
          {exp.tests_run.map((t) => {
            const passed = t.result === 'PASS'
            return (
              <div className="test-row" key={t.id}>
                <span className={cx('test-mark', passed ? 'passed' : 'failed')}>{passed ? <Check size={13} /> : <X size={13} />}</span>
                <div>
                  <strong>{t.name}</strong>
                  <small>{t.detail}</small>
                </div>
              </div>
            )
          })}
          {exp.failing_checks.length > 0 && (
            <div style={{ marginTop: 10 }}>
              {exp.failing_checks.map((fc, i) => (
                <div className="issue-row" key={i}>
                  <span className={cx('issue-icon', fc.severity)}>
                    <AlertTriangle size={14} />
                  </span>
                  <div>
                    <strong>{humanize(fc.check)}</strong>
                    <p>{fc.detail}</p>
                  </div>
                </div>
              ))}
            </div>
          )}
          <p className="replay-disclaimer">Results are tested estimates, not proof of anonymity.</p>
        </div>

        <div className="screen-bottom">
          <p>
            <Shield size={15} />
            The source file remains unchanged.
          </p>
          <div style={{ display: 'flex', gap: 8 }}>
            <button className="button button-secondary" onClick={onResetExport} disabled={busy}>
              <SlidersHorizontal size={15} />
              Adjust plan &amp; re-export
            </button>
            <button className="button button-primary" onClick={onReceipt}>
              View release receipt
              <ArrowRight size={15} />
            </button>
          </div>
        </div>
      </>
    )
  }

  const update = (i: number, patch: Partial<Transform>) => {
    setTransforms(transforms.map((t, n) => (n === i ? { ...t, ...patch } : t)))
    setEdited(true)
  }
  const ops: TransformOp[] = ['keep', 'drop', 'mask', 'generalize_number', 'generalize_date', 'merge_rare']

  return (
    <>
      <div className={cx('verdict-banner', purpose.verdict === 'NEEDS_CHANGES' ? 'verdict-warning' : 'verdict-success')}>
        <span className="verdict-icon">{purpose.verdict === 'NEEDS_CHANGES' ? <ShieldAlert size={19} /> : <ShieldCheck size={19} />}</span>
        <div>
          <strong>{purpose.verdict === 'NEEDS_CHANGES' ? 'Changes required on original dataset' : 'Plan ready to apply'}</strong>
          <p>
            {purpose.issues.filter((i) => i.severity === 'blocking').length} blocking checks · Target k ≥ {purpose.k_threshold}. Review the recommended plan below.
          </p>
        </div>
        <span className="tag tag-warn">{humanize(purpose.verdict)}</span>
      </div>

      <div className="apply-grid">
        <section className="card transform-card">
          <div className="card-heading">
            <div>
              <h3>Transformation plan</h3>
              <p>Adjust recommendations before verification. Unlisted columns are automatically dropped.</p>
            </div>
            <span className={cx('edit-state', edited && 'edited')}>{edited ? 'Edited' : 'Recommended'}</span>
          </div>
          <div className="transform-list">
            {transforms.map((t, i) => {
              const colFinding = scan?.findings.find((item) => item.file_id === purpose.file_id && item.column === t.column)
              const isOutlierPii = colFinding?.label === 'outlier_pii'
              const restricted = isBlockingColumn(t.column, scan, link, purpose.file_id)
              const allowedOps = restricted ? (['drop', 'mask'] as TransformOp[]) : ops
              return (
                <div className="transform-row" key={t.column}>
                  <div className="transform-col">
                    <span className="transform-glyph">
                      {t.op === 'drop' ? <X size={15} /> : t.op === 'mask' ? <Fingerprint size={15} /> : <SlidersHorizontal size={15} />}
                    </span>
                    <div>
                      <strong>{t.column}</strong>
                      <small>
                        {isOutlierPii
                          ? 'Outlier personal data — mask hides leaked rows and keeps clean values'
                          : restricted
                            ? 'Identifier / linking field (drop or mask)'
                            : humanize(t.reason || 'recommended')}
                      </small>
                    </div>
                  </div>
                  <span className="recommend-tag">{edited ? 'Plan' : 'Suggested'}</span>
                  <select
                    value={t.op}
                    aria-label={`Transformation for ${t.column}`}
                    onChange={(e) => {
                      const nextOp = e.target.value as TransformOp
                      update(i, { op: nextOp, params: defaultParamsForOp(nextOp) })
                    }}
                  >
                    {allowedOps.map((op) => (
                      <option value={op} key={op}>
                        {isOutlierPii && op === 'mask' ? 'Mask leaked rows (keep clean values)' : humanize(op)}
                      </option>
                    ))}
                  </select>
                  {t.op === 'generalize_number' && (
                    <input
                      aria-label={`Band for ${t.column}`}
                      type="number"
                      min="1"
                      value={String(t.params.band || 20000)}
                      onChange={(e) => update(i, { params: { ...t.params, band: Math.max(1, Number(e.target.value)) } })}
                    />
                  )}
                  {t.op === 'generalize_date' && (
                    <select
                      aria-label={`Date generalization for ${t.column}`}
                      value={String(t.params.to || 'year')}
                      onChange={(e) => update(i, { params: { ...t.params, to: e.target.value } })}
                    >
                      <option value="year">Year</option>
                      <option value="month">Month</option>
                    </select>
                  )}
                  {t.op === 'merge_rare' && (
                    <div style={{ display: 'flex', gap: 6 }}>
                      <input
                        aria-label={`Minimum count for ${t.column}`}
                        type="number"
                        min="2"
                        value={String(t.params.min_count || 5)}
                        onChange={(e) => update(i, { params: { ...t.params, min_count: Math.max(2, Number(e.target.value)) } })}
                      />
                      <input
                        aria-label={`Rare category label for ${t.column}`}
                        maxLength={32}
                        value={String(t.params.label || 'Other')}
                        onChange={(e) => update(i, { params: { ...t.params, label: e.target.value } })}
                      />
                    </div>
                  )}
                </div>
              )
            })}
          </div>
          <div className="transform-foot">
            <LockKeyhole size={14} />
            Direct identifiers and join keys may only be dropped or masked.
          </div>
        </section>

        <aside className="plan-aside">
          <div className="card issue-card">
            <div className="card-heading">
              <div>
                <h3>Assessment findings</h3>
                <p>Original dataset before protection</p>
              </div>
            </div>
            {purpose.issues.map((issue, i) => (
              <div className="issue-row" key={i}>
                <span className={cx('issue-icon', issue.severity)}>{issue.severity === 'blocking' ? <X size={14} /> : <AlertTriangle size={14} />}</span>
                <div>
                  <strong>{humanize(issue.check)}</strong>
                  <p>{issue.detail}</p>
                </div>
              </div>
            ))}
          </div>
          <div className="card before-card">
            <span className="eyebrow">CURRENT RISK PROFILE</span>
            <div className="before-stats">
              <span>
                Direct identifiers<strong>{purpose.before_metrics.direct_identifier_columns}</strong>
              </span>
              <span>
                Join keys<strong>{purpose.before_metrics.retained_join_keys}</strong>
              </span>
              <span>
                Unique rows<strong>{purpose.before_metrics.rows_unique_on_declared_set}</strong>
              </span>
              <span>
                Minimum group<strong>k = {purpose.before_metrics.k}</strong>
              </span>
            </div>
          </div>
        </aside>
      </div>

      <div className="screen-bottom">
        <p>
          <Shield size={15} />
          Export results will be verified independently of HTTP success.
        </p>
        <button className="button button-primary" onClick={onApply} disabled={busy}>
          {busy ? <LoaderCircle className="spin" size={15} /> : <ShieldCheck size={15} />}
          Apply &amp; verify
          <ArrowRight size={15} />
        </button>
      </div>
      <AiPurposePanel
        aiStatus={aiStatus}
        result={aiResult}
        busy={aiBusy}
        error={aiError}
        onAnalyze={onAnalyzeAi}
        onDismissError={onDismissAiError}
      />
    </>
  )
}

function ReceiptScreen({
  exp,
  receipt,
  busy,
  onRefresh,
  onPreviewExport,
  onOpenReceipt,
  onDownload,
}: {
  exp: ExportResult | null
  receipt: Receipt | null
  busy: boolean
  onRefresh: () => void
  onPreviewExport: (eid: string, label: string) => void
  onOpenReceipt: (f: 'json' | 'html') => void
  onDownload: () => void
}) {
  if (!exp) {
    return (
      <div className="empty-state card">
        <span className="empty-icon">
          <BadgeCheck size={24} />
        </span>
        <h2>No release yet</h2>
        <p>Apply a privacy plan to create an export and release receipt.</p>
      </div>
    )
  }
  const pass = exp.verdict === 'PASSED_TESTED_SCENARIOS'
  const passedCount = exp.tests_run.filter((t) => t.result === 'PASS').length
  const keptFields = receipt?.fields_kept || []
  const removedFields = receipt?.fields_removed || []

  return (
    <>
      <div className={cx('receipt-hero', pass ? 'receipt-pass' : 'receipt-fail')}>
        <span className="receipt-seal">{pass ? <ShieldCheck size={26} /> : <ShieldAlert size={26} />}</span>
        <div>
          <div className="eyebrow">RELEASE STATUS</div>
          <h2>{pass ? 'Passed tested scenarios' : 'Needs changes'}</h2>
          <p>
            {pass ? 'This release passed the configured test scenarios.' : 'This release did not pass every configured privacy check.'} This is not proof
            of anonymity.
          </p>
        </div>
        <button className="button button-secondary small" onClick={onRefresh} disabled={busy}>
          <RefreshCw size={14} />
          Refresh receipt
        </button>
      </div>

      <div className="receipt-columns">
        <div className="card receipt-detail">
          <div className="receipt-title">
            <div>
              <div className="eyebrow">RELEASE RECEIPT</div>
              <h3>{exp.filename}</h3>
            </div>
            <span className={cx('tag', pass ? 'tag-good' : 'tag-warn')}>{pass ? 'Passed' : 'Needs changes'}</span>
          </div>
          <div className="receipt-id">
            <small>RELEASE ID</small>
            <code>{exp.export_id}</code>
            <button aria-label="Copy release ID" onClick={() => navigator.clipboard?.writeText(exp.export_id)}>
              <MoreHorizontal size={15} />
            </button>
          </div>
          <div className="receipt-kv">
            <span>
              Created<strong>{new Date(exp.created_at).toLocaleString()}</strong>
            </span>
            <span>
              Source file<strong>{receipt?.source.name || exp.source_file_id}</strong>
            </span>
            <span>
              Format<strong>CSV · {exp.row_count.toLocaleString()} rows</strong>
            </span>
            <span>
              Source unchanged<strong>{receipt?.source.unchanged_after_export ? 'Verified (SP-7)' : 'Pending'}</strong>
            </span>
          </div>
          <div className="hash-line">
            <small>EXPORT SHA-256</small>
            <code>{exp.sha256}</code>
          </div>
          <div className="receipt-context" style={{ marginTop: 12 }}>
            <div>
              <small>RECIPIENT</small>
              <strong>{humanize(receipt?.context.recipient_type || 'unknown')}</strong>
            </div>
            <div>
              <small>THRESHOLD</small>
              <strong>
                {humanize(receipt?.context.preset || 'unknown')} · k ≥ {receipt?.context.k_threshold ?? '—'}
              </strong>
            </div>
            <p>{receipt?.context.purpose_text || 'Purpose not loaded.'}</p>
          </div>
          <div className="receipt-fields">
            <div>
              <strong>Fields kept ({keptFields.length})</strong>
              <div className="qi-tags">
                {keptFields.map((f) => (
                  <span key={f.column}>
                    {f.column} · {humanize(f.op)}
                  </span>
                ))}
              </div>
            </div>
            <div>
              <strong>Fields removed ({removedFields.length})</strong>
              <div className="qi-tags">
                {removedFields.map((f) => (
                  <span key={f.column}>
                    {f.column} ({humanize(f.reason)})
                  </span>
                ))}
              </div>
            </div>
          </div>
          <div className="receipt-actions">
            <button className="button button-primary" onClick={onDownload} disabled={busy}>
              <Download size={15} />
              Download protected CSV
            </button>
            <button className="button button-secondary" onClick={() => onPreviewExport(exp.export_id, exp.filename)} disabled={busy}>
              <Eye size={15} />
              Preview output
            </button>
            <button className="button button-secondary" onClick={() => onOpenReceipt('json')}>
              <FileText size={15} />
              JSON receipt
            </button>
            <button className="button button-secondary" onClick={() => onOpenReceipt('html')}>
              <FileText size={15} />
              Print HTML
            </button>
          </div>
        </div>

        <div className="receipt-side">
          <div className="card compare-card">
            <div className="card-heading">
              <div>
                <h3>Before &amp; after</h3>
                <p>Verification metrics</p>
              </div>
            </div>
            <div className="compare-head">
              <span>METRIC</span>
              <span>BEFORE</span>
              <span>AFTER</span>
            </div>
            {[
              ['Direct identifiers', 'direct_identifier_columns'],
              ['Retained join keys', 'retained_join_keys'],
              ['Unique rows', 'rows_unique_on_declared_set'],
              ['Minimum k', 'k'],
            ].map(([label, key]) => (
              <div className="compare-row" key={key}>
                <span>{label}</span>
                <span>{String(exp.before_metrics[key as keyof typeof exp.before_metrics])}</span>
                <strong className={key === 'k' ? 'good-value' : ''}>{String(exp.after_metrics[key as keyof typeof exp.after_metrics])}</strong>
              </div>
            ))}
            <div className="replay-compare">
              <small>RISKIEST REPLAY POOLS (BEFORE → AFTER)</small>
              <div style={{ flexWrap: 'wrap', gap: 10 }}>
                {exp.before_metrics.replay_pools.map((bp, i) => {
                  const ap = exp.after_metrics.replay_pools[i]
                  return (
                    <span key={bp.row_ref}>
                      <code>{bp.row_ref}</code>: {bp.pool_size ?? '—'} <ArrowRight size={10} /> <b>{ap?.pool_size ?? '—'}</b>
                    </span>
                  )
                })}
              </div>
            </div>
          </div>

          <div className="card tests-card">
            <div className="card-heading">
              <div>
                <h3>Verification tests</h3>
                <p>
                  {passedCount} of {exp.tests_run.length} passed
                </p>
              </div>
            </div>
            {exp.tests_run.map((t) => {
              const passed = t.result === 'PASS'
              return (
                <div className="test-row" key={t.id}>
                  <span className={cx('test-mark', passed ? 'passed' : 'failed')}>{passed ? <Check size={13} /> : <X size={13} />}</span>
                  <div>
                    <strong>{t.name}</strong>
                    <small>{t.detail}</small>
                  </div>
                </div>
              )
            })}
            <details className="not-run" open>
              <summary>{exp.tests_not_run.length} tests not run</summary>
              {exp.tests_not_run.map((t) => (
                <p key={t.id}>
                  <strong>{t.name}:</strong> {t.reason}
                </p>
              ))}
            </details>
          </div>
        </div>
      </div>

      <div className="disclaimer-strip">
        <AlertTriangle size={15} />
        <span>
          <strong>Important:</strong> {receipt?.disclaimer || 'Results are tested estimates, not proof of anonymity.'}
        </span>
      </div>
    </>
  )
}

function downloadBlob(blob: Blob, name: string) {
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = name
  a.click()
  URL.revokeObjectURL(url)
}
