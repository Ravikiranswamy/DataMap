'use client'

import { AlertTriangle, CheckCircle2, Info, LoaderCircle, LockKeyhole, Shield, Sparkles, X } from 'lucide-react'
import type {
  AiAnalysisResponse,
  AiStatusResponse,
} from '@/lib/datamap-api'

const humanize = (s: string) =>
  s
    .toLowerCase()
    .split(/[_\s]+/)
    .map((x) => x.charAt(0).toUpperCase() + x.slice(1))
    .join(' ')

const cx = (...v: (string | false | undefined | null)[]) => v.filter(Boolean).join(' ')

export function AiConsentModal({
  aiStatus,
  busy,
  onConfirm,
  onCancel,
}: {
  aiStatus: AiStatusResponse | null
  busy: boolean
  onConfirm: () => void
  onCancel: () => void
}) {
  return (
    <div className="modal-backdrop" onClick={onCancel}>
      <section
        className="confirm-modal ai-consent-modal"
        role="dialog"
        aria-modal="true"
        aria-labelledby="ai-consent-title"
        onClick={(e) => e.stopPropagation()}
      >
        <div className="drawer-top">
          <span className="ai-badge-icon">
            <Sparkles size={19} />
          </span>
          <button className="icon-button" onClick={onCancel} aria-label="Close AI consent dialog">
            <X size={18} />
          </button>
        </div>
        <h2 id="ai-consent-title">External AI metadata consent</h2>
        <p>
          This optional feature sends <strong>only sanitized metadata and aggregated findings</strong> to{' '}
          <strong>Google Gemini</strong> ({aiStatus?.model || 'configured model'}). Complete files, raw spreadsheet rows,
          cell values, personal identifiers, and release receipts are <strong>never sent</strong>.
        </p>
        <div className="ai-consent-lists">
          <div className="ai-consent-box">
            <strong>Shared (sanitized metadata only)</strong>
            <ul>
              {(aiStatus?.metadata_shared || [
                'Sanitized column labels',
                'Coarse data types and bucketed ratios',
                'Deterministic findings and confidence levels',
                'Aggregated linkage and k-anonymity counts',
              ]).map((item) => (
                <li key={item}>{humanize(item)}</li>
              ))}
            </ul>
          </div>
          <div className="ai-consent-box never">
            <strong>Never shared</strong>
            <ul>
              {(aiStatus?.metadata_never_shared || [
                'Complete CSV/XLSX files',
                'Raw spreadsheet rows or cell values',
                'Aadhaar, PAN, phone, email, or USN values',
                'Session IDs and API keys',
              ]).map((item) => (
                <li key={item}>{humanize(item)}</li>
              ))}
            </ul>
          </div>
        </div>
        <div className="warning-inline" style={{ marginTop: 12 }}>
          <Info size={15} />
          <span>
            Requests are processed externally by Google. Provider retention and data-use policies may vary depending on
            the Gemini API tier. Deterministic DataMap checks remain authoritative.
          </span>
        </div>
        <div className="modal-actions">
          <button className="button button-secondary" onClick={onCancel} disabled={busy}>
            Keep deterministic only
          </button>
          <button className="button button-primary" onClick={onConfirm} disabled={busy}>
            {busy ? <LoaderCircle className="spin" size={14} /> : <Sparkles size={14} />}
            I consent — Analyze with Gemini
          </button>
        </div>
      </section>
    </div>
  )
}

function AiStatusHeader({
  title,
  subtitle,
  actionLabel,
  aiStatus,
  result,
  busy,
  error,
  onTrigger,
  onDismissError,
}: {
  title: string
  subtitle: string
  actionLabel: string
  aiStatus: AiStatusResponse | null
  result: AiAnalysisResponse | null
  busy: boolean
  error: string
  onTrigger: () => void
  onDismissError: () => void
}) {
  const available = aiStatus ? aiStatus.enabled && aiStatus.configured : true
  return (
    <>
      <div className="card-heading">
        <div className="ai-title-wrap">
          <span className="ai-chip-icon">
            <Sparkles size={15} />
          </span>
          <div>
            <div className="ai-title-row">
              <h3>{title}</h3>
              <span className="tag tag-ai">AI ADVISORY · OPTIONAL</span>
              {result?.cached && <span className="tag tag-neutral">Session cached</span>}
            </div>
            <p>{subtitle}</p>
          </div>
        </div>
        {available ? (
          <button className="button button-secondary small" onClick={onTrigger} disabled={busy}>
            {busy ? <LoaderCircle className="spin" size={14} /> : <Sparkles size={14} />}
            {busy ? 'Analyzing metadata…' : result ? 'Refresh AI' : actionLabel}
          </button>
        ) : (
          <span className="tag tag-neutral">
            {!aiStatus?.enabled ? 'AI disabled on server' : 'Gemini key not configured'}
          </span>
        )}
      </div>

      {!available && (
        <div className="ai-disabled-note">
          <LockKeyhole size={14} />
          <span>
            Optional Gemini insights are currently inactive ({!aiStatus?.enabled ? 'DATAMAP_AI_ENABLED=false' : 'missing GEMINI_API_KEY'}).
            All deterministic DataMap features continue working normally.
          </span>
        </div>
      )}

      {error && (
        <div className="error-banner" role="alert" style={{ marginTop: 12, marginBottom: 0 }}>
          <AlertTriangle size={16} />
          <span>{error} (Core deterministic workflow is unaffected.)</span>
          <button aria-label="Dismiss AI error" onClick={onDismissError}>
            <X size={15} />
          </button>
        </div>
      )}
    </>
  )
}

export function AiScanPanel({
  aiStatus,
  result,
  busy,
  error,
  onAnalyze,
  onDismissError,
}: {
  aiStatus: AiStatusResponse | null
  result: AiAnalysisResponse | null
  busy: boolean
  error: string
  onAnalyze: () => void
  onDismissError: () => void
}) {
  const insights = result?.scan_insights
  return (
    <section className="card ai-card" aria-label="AI Semantic Insights">
      <AiStatusHeader
        title="AI semantic &amp; column insights"
        subtitle="Interprets sanitized column names and deterministic scan categories to spot ambiguous fields."
        actionLabel="Analyze with AI"
        aiStatus={aiStatus}
        result={result}
        busy={busy}
        error={error}
        onTrigger={onAnalyze}
        onDismissError={onDismissError}
      />

      {insights && (
        <div className="ai-body">
          <p className="ai-summary">{insights.summary}</p>

          {insights.semantic_suggestions.length > 0 && (
            <div className="ai-subsection">
              <div className="eyebrow">SEMANTIC SUGGESTIONS (UNVERIFIED · AI-GENERATED)</div>
              <div className="table-scroll" style={{ marginTop: 8 }}>
                <table>
                  <thead>
                    <tr>
                      <th>COLUMN</th>
                      <th>SOURCE</th>
                      <th>SUGGESTED CATEGORY</th>
                      <th>CONFIDENCE</th>
                      <th>DETERMINISTIC STATUS</th>
                      <th>ACTION</th>
                      <th>REASON</th>
                    </tr>
                  </thead>
                  <tbody>
                    {insights.semantic_suggestions.map((s) => (
                      <tr key={s.column_ref} style={{ cursor: 'default' }}>
                        <td>
                          <strong>{s.column}</strong>
                          <small>{s.column_ref}</small>
                        </td>
                        <td>
                          <span className="tag tag-ai">AI Suggestion</span>
                        </td>
                        <td>{humanize(s.suggested_category)}</td>
                        <td>
                          <span className={cx('confidence', `confidence-${s.confidence.toLowerCase()}`)}>{s.confidence}</span>
                        </td>
                        <td>
                          <span className="tag tag-neutral">{humanize(s.deterministic_status)}</span>
                        </td>
                        <td>
                          <span className="tag tag-warn">{humanize(s.recommended_action)}</span>
                        </td>
                        <td className="ai-wrap-cell">{s.reason}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            </div>
          )}

          {insights.column_explanations.length > 0 && (
            <div className="ai-subsection">
              <div className="eyebrow">DETERMINISTIC FINDING EXPLANATIONS</div>
              <div className="ai-note-grid">
                {insights.column_explanations.map((c) => (
                  <div className="ai-mini-card" key={c.column_ref}>
                    <strong>{c.column}</strong>
                    <p>{c.explanation}</p>
                  </div>
                ))}
              </div>
            </div>
          )}

          {insights.combination_risks.length > 0 && (
            <div className="ai-subsection">
              <div className="eyebrow">COMBINATION RISKS</div>
              <ul className="ai-bullet-list">
                {insights.combination_risks.map((risk, idx) => (
                  <li key={idx}>{risk}</li>
                ))}
              </ul>
            </div>
          )}

          <p className="ai-disclaimer">
            <Shield size={13} />
            <span>{result.disclaimer}</span>
          </p>
        </div>
      )}
    </section>
  )
}

export function AiLinkRiskPanel({
  aiStatus,
  result,
  busy,
  error,
  hasReplay,
  onAnalyze,
  onDismissError,
}: {
  aiStatus: AiStatusResponse | null
  result: AiAnalysisResponse | null
  busy: boolean
  error: string
  hasReplay: boolean
  onAnalyze: () => void
  onDismissError: () => void
}) {
  const insights = result?.link_risk_insights
  return (
    <section className="card ai-card" aria-label="AI Privacy Risk Explanations">
      <AiStatusHeader
        title="AI privacy risk explanation"
        subtitle={
          hasReplay
            ? 'Explains cross-file linkage, k-anonymity, small groups, and your latest replay funnel using deterministic metrics.'
            : 'Translates cross-file linkage, k-anonymity, and equivalence-group metrics into plain language.'
        }
        actionLabel="Explain risk with AI"
        aiStatus={aiStatus}
        result={result}
        busy={busy}
        error={error}
        onTrigger={onAnalyze}
        onDismissError={onDismissError}
      />

      {insights && (
        <div className="ai-body">
          <div className="ai-note-grid two-col">
            <div className="ai-mini-card">
              <strong>Cross-file linkage</strong>
              <p>{insights.linkage_summary}</p>
            </div>
            <div className="ai-mini-card">
              <strong>What k-anonymity means here</strong>
              <p>{insights.k_anonymity_explanation}</p>
            </div>
            <div className="ai-mini-card">
              <strong>Small groups &amp; unique rows</strong>
              <p>{insights.small_groups_and_unique_rows_explanation}</p>
            </div>
            {insights.replay_explanation && (
              <div className="ai-mini-card">
                <strong>Replay candidate narrowing</strong>
                <p>{insights.replay_explanation}</p>
              </div>
            )}
          </div>
          <p className="ai-disclaimer">
            <Shield size={13} />
            <span>{result.disclaimer}</span>
          </p>
        </div>
      )}
    </section>
  )
}

export function AiPurposePanel({
  aiStatus,
  result,
  busy,
  error,
  onAnalyze,
  onDismissError,
}: {
  aiStatus: AiStatusResponse | null
  result: AiAnalysisResponse | null
  busy: boolean
  error: string
  onAnalyze: () => void
  onDismissError: () => void
}) {
  const insights = result?.purpose_insights
  return (
    <section className="card ai-card" aria-label="AI Minimization Recommendations">
      <AiStatusHeader
        title="AI minimization recommendations"
        subtitle="Advisory suggestions mapped strictly to supported DataMap transforms. Review before applying."
        actionLabel="Get AI recommendations"
        aiStatus={aiStatus}
        result={result}
        busy={busy}
        error={error}
        onTrigger={onAnalyze}
        onDismissError={onDismissError}
      />

      {insights && (
        <div className="ai-body">
          <p className="ai-summary">{insights.summary}</p>
          <div className="ai-rec-list">
            {insights.recommendations.map((rec) => (
              <div className="ai-rec-row" key={rec.column_ref}>
                <div className="ai-rec-head">
                  <div>
                    <strong>{rec.column}</strong>
                    <small>{rec.column_ref}</small>
                  </div>
                  <div className="ai-rec-tags">
                    <span className="tag tag-ai">Advisory</span>
                    <span className={cx('tag', rec.priority === 'HIGH' ? 'tag-risk' : rec.priority === 'MEDIUM' ? 'tag-warn' : 'tag-good')}>
                      {rec.priority} priority
                    </span>
                    <span className="tag tag-good">
                      <CheckCircle2 size={11} style={{ marginRight: 4 }} />
                      {humanize(rec.recommended_transform)}
                    </span>
                  </div>
                </div>
                <div className="ai-rec-details">
                  <p>
                    <b>Why relevant:</b> {rec.reason}
                  </p>
                  <p>
                    <b>Privacy improvement:</b> {rec.privacy_improvement}
                  </p>
                  <p>
                    <b>Analytical utility trade-off:</b> {rec.utility_tradeoff}
                  </p>
                </div>
              </div>
            ))}
          </div>
          <p className="ai-disclaimer">
            <Shield size={13} />
            <span>{result.disclaimer}</span>
          </p>
        </div>
      )}
    </section>
  )
}
