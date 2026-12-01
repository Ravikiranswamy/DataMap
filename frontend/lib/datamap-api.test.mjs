import assert from 'node:assert/strict'
import test from 'node:test'

process.env.NEXT_PUBLIC_USE_MOCK_API = 'true'

const { api } = await import('./datamap-api.ts')

test('mock mode exposes AI status without API secrets', async () => {
  const status = await api.getAiStatus()
  assert.equal(status.enabled, true)
  assert.equal(status.configured, true)
  assert.equal(status.store_disabled, true)
  assert.ok(status.metadata_never_shared.includes('raw_spreadsheet_rows_or_cell_values'))
  assert.equal(JSON.stringify(status).includes('GEMINI_API_KEY'), false)
})

test('mock mode enforces explicit consent, runs SCAN/LINK_RISK/PURPOSE AI flows, and resets on session delete', async () => {
  const session = await api.createSession()
  const sid = session.session_id
  assert.equal(api.mode, 'MOCK')

  await api.loadDemo(sid)
  await api.scan(sid)

  // Calling AI without consent must fail with AI_CONSENT_REQUIRED
  await assert.rejects(
    () => api.analyzeWithAi(sid, { scope: 'SCAN', consent_granted: false }),
    (err) => err.code === 'AI_CONSENT_REQUIRED',
  )

  // Grant consent and run SCAN AI
  const scanAi = await api.analyzeWithAi(sid, { scope: 'SCAN', consent_granted: true })
  assert.equal(scanAi.scope, 'SCAN')
  assert.equal(scanAi.consent_granted, true)
  assert.ok(scanAi.scan_insights)
  assert.ok(scanAi.scan_insights.semantic_suggestions.every((s) => s.source === 'AI_SUGGESTION' && s.verified === false))

  // Link & run LINK_RISK AI with replay context
  await api.link(sid)
  const linkAi = await api.analyzeWithAi(sid, {
    scope: 'LINK_RISK',
    replay: { target: { file_id: 'f1', row_ref: 'r_0' }, facts: ['department', 'batch'] },
  })
  assert.ok(linkAi.link_risk_insights)
  assert.ok(linkAi.link_risk_insights.replay_explanation)

  // Purpose recommendations map strictly to allowed engine transforms and are advisory only
  const purposeAi = await api.analyzeWithAi(sid, {
    scope: 'PURPOSE_RECOMMENDATIONS',
    file_id: 'f2',
    recipient_type: 'external_research',
    needed_fields: ['department', 'scheme', 'amount_inr'],
    threshold_preset: 'research_body',
  })
  assert.ok(purposeAi.purpose_insights)
  const allowedOps = new Set(['keep', 'drop', 'mask', 'generalize_number', 'generalize_date', 'merge_rare'])
  for (const rec of purposeAi.purpose_insights.recommendations) {
    assert.equal(rec.advisory_only, true)
    assert.ok(allowedOps.has(rec.recommended_transform))
  }

  // Rehydrate cached AI insights
  const cached = await api.getSessionAi(sid)
  assert.equal(cached.consent_granted, true)
  assert.ok(cached.scan)
  assert.ok(cached.link_risk)
  assert.ok(cached.purpose_recommendations)

  // Delete session clears AI state
  await api.deleteSession(sid)
  await assert.rejects(
    () => api.getSessionAi(sid),
    (err) => err.code === 'SESSION_GONE',
  )
})
