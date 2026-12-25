// Pulls Meta campaign cost, installs and in-app ad revenue into data.json for index.html.
//   node collect.mjs [config.json] [data.json]      no dependencies, Node 18+
import { readFile, writeFile, rename } from 'node:fs/promises'
import { dirname, resolve } from 'node:path'
import { pathToFileURL } from 'node:url'

const INSTALLS = ['mobile_app_install', 'omni_app_install', 'app_install'] // same installs under several names: use the first present
const AD_REVENUE = ['ad_impression_mobile_app']
const WINDOW = '1d_click'

const pick = (list, types, key) => {
  for (const type of types) {
    const hit = (list || []).find(a => a.action_type === type)
    if (hit) return Number(hit[key] ?? 0)
  }
  return 0
}

export const toRow = (r, { app, status, ua }) => ({
  date: r.date_start, country: r.country, account: r.account_name, app, ua,
  campaignId: r.campaign_id, campaign: r.campaign_name, status: status || 'UNKNOWN',
  cost: Number(r.spend || 0),
  installs: pick(r.actions, INSTALLS, 'value'),
  rev: pick(r.action_values, AD_REVENUE, WINDOW),
})

const base = process.env.META_GRAPH_URL || 'https://graph.facebook.com'

async function pages(path, params, token) {
  const out = []
  let url = `${base}/${path}?${new URLSearchParams({ limit: '500', ...params })}`
  while (url) {
    // The token goes in a header so it never shows up in URLs or logs.
    const next = new URL(url)
    next.searchParams.delete('access_token')
    const res = await fetch(next, { headers: { Authorization: `Bearer ${token}` } })
    const body = await res.json()
    if (body.error) throw new Error(`Meta ${body.error.code}: ${body.error.message}`)
    out.push(...body.data)
    url = body.paging?.next
  }
  return out
}

export async function collect(cfg, token) {
  const day = n => new Date(Date.now() - n * 864e5).toISOString().slice(0, 10)
  const time_range = JSON.stringify({ since: day(cfg.daysBack), until: day(0) })
  const uaRe = cfg.uaPattern && new RegExp(cfg.uaPattern)
  const rows = []
  const currencies = new Set()
  for (const { id, app } of cfg.accounts) {
    const campaigns = await pages(`${cfg.apiVersion}/${id}/campaigns`, { fields: 'id,effective_status' }, token)
    const status = new Map(campaigns.map(c => [c.id, c.effective_status]))
    const insights = await pages(`${cfg.apiVersion}/${id}/insights`, {
      level: 'campaign', time_increment: '1', breakdowns: 'country', time_range,
      fields: 'account_name,account_currency,campaign_id,campaign_name,spend,actions,action_values',
      action_attribution_windows: JSON.stringify([WINDOW]),
    }, token)
    for (const r of insights) {
      currencies.add(r.account_currency)
      rows.push(toRow(r, { app, status: status.get(r.campaign_id), ua: uaRe?.exec(r.campaign_name)?.[1] || '(none)' }))
    }
  }
  if (currencies.size > 1) throw new Error(`Accounts use different currencies: ${[...currencies].join(', ')}`)
  return { updated: new Date().toISOString(), currency: [...currencies][0] || 'USD', rows }
}

if (import.meta.url === pathToFileURL(process.argv[1]).href) {
  try {
    const cfgPath = resolve(process.argv[2] || 'config.json')
    const out = resolve(process.argv[3] || 'data.json')
    const cfg = JSON.parse(await readFile(cfgPath, 'utf8'))
    const token = (await readFile(resolve(dirname(cfgPath), cfg.tokenFile), 'utf8')).trim()
    const data = await collect(cfg, token)
    await writeFile(out + '.tmp', JSON.stringify(data))
    await rename(out + '.tmp', out) // readers never see half a file; a failed run keeps the last good one
    console.log(`${data.rows.length} rows, ${data.currency}`)
  } catch (e) { console.error(e.message); process.exitCode = 1 }
}
