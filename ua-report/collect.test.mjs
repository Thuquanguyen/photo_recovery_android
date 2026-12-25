import { test } from 'node:test'
import assert from 'node:assert/strict'
import { createServer } from 'node:http'

test('collects paged insights, D0 revenue and status without leaking the token', async () => {
  const seen = []
  const srv = createServer((q, s) => {
    seen.push([q.url, q.headers.authorization])
    const u = new URL(q.url, 'http://x'), port = srv.address().port
    const row = (id, extra) => ({ date_start: '2026-12-25', country: 'VN', account_name: 'A', account_currency: 'USD', campaign_id: id, campaign_name: `PR_nam_${id}`, spend: '2.5', ...extra })
    const body = u.pathname.endsWith('/campaigns') ? { data: [{ id: '1', effective_status: 'ACTIVE' }] }
      : u.searchParams.get('after') ? { data: [row('2', {})] }
      : { data: [row('1', {
          actions: [{ action_type: 'omni_app_install', value: '10' }, { action_type: 'mobile_app_install', value: '10' }],
          action_values: [{ action_type: 'ad_impression_mobile_app', value: '9', '1d_click': '3' }] })],
          paging: { next: `http://localhost:${port}${q.url}&after=x&access_token=SECRET` } }
    s.end(JSON.stringify(body))
  })
  await new Promise(r => srv.listen(0, r))
  process.env.META_GRAPH_URL = `http://localhost:${srv.address().port}`
  const { collect } = await import('./collect.mjs')
  const d = await collect({ apiVersion: 'v27.0', daysBack: 1, uaPattern: '^[^_]+_([^_]+)_', accounts: [{ id: 'act_1', app: 'PR' }] }, 'SECRET')
  srv.close()
  assert.equal(d.rows.length, 2)
  assert.deepEqual([d.rows[0].installs, d.rows[0].rev, d.rows[0].cost, d.rows[0].ua, d.rows[0].status], [10, 3, 2.5, 'nam', 'ACTIVE'])
  assert.deepEqual([d.rows[1].installs, d.rows[1].rev, d.rows[1].status], [0, 0, 'UNKNOWN'])
  assert.ok(seen.every(([u, a]) => !u.includes('SECRET') && a === 'Bearer SECRET'))
})
