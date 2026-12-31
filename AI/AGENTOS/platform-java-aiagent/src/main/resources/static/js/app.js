// Dashboard for the Autonomous Transaction Intelligence Platform.
// Every value that comes from the server is untrusted (transaction descriptions, model output), so the DOM is
// built with createElement + text nodes only. Nothing in this file assigns innerHTML.
import { parseJson, fmtMoney, fmtTime, fmtCount, show } from './format.js';

const API = '/api/v1';
const TERMINAL = new Set(['COMPLETED', 'FAILED', 'REFUSED', 'CANCELLED', 'REJECTED']);
const STAGES = ['AUTHORIZATION', 'CAPTURE', 'CLEARING', 'SETTLEMENT'];
const SSE_TYPES = ['status', 'playbook_selected', 'specialist_started', 'specialist_completed', 'llm_call', 'assistant_text',
  'tool_call', 'tool_result', 'budget_exhausted', 'approval_requested', 'approved', 'refused', 'completed'];
const SUGGESTIONS = [
  'Investigate TXN-2026-000004 and explain its complete lifecycle.',
  'Investigate a transaction where authorization and capture succeeded but clearing is missing.',
  'Compare clearing exceptions by acquirer and identify the largest affected cohort.',
  'Find all successful authorizations above INR 50,000 without capture in the last 24 hours, group by acquirer and identify the most important exceptions.',
];

let me = { userId: '', tenantId: '', scopes: [] };
let cleanups = []; // run when the route changes: close streams, stop polling
const can = scope => me.scopes.includes(scope);

// ---------- DOM helpers ----------

const PROPS = new Set(['value', 'checked', 'disabled', 'selected', 'open', 'hidden', 'required']);

/** h('a', {href, class, onclick}, ...children). Strings become text nodes, never markup. */
function h(tag, attrs, ...kids) {
  const el = document.createElement(tag);
  for (const [k, v] of Object.entries(attrs || {})) {
    if (v === null || v === undefined || v === false) continue;
    if (k === 'class') el.className = v;
    else if (k.startsWith('on')) el.addEventListener(k.slice(2), v);
    else if (PROPS.has(k)) el[k] = v;
    else el.setAttribute(k, v === true ? '' : String(v));
  }
  for (const kid of kids.flat(Infinity)) {
    if (kid === null || kid === undefined || kid === false) continue;
    el.append(kid instanceof Node ? kid : String(kid));
  }
  return el;
}

const GOOD = /^(PRESENT|SUCCESS|APPROVED|COMPLETED|UP|OK|SETTLED|CLEARED|CAPTURED|AUTHORIZED|IMPORTED|PASSED|STARTED|ENABLED|OFF)$/;
const BAD = /^(FAILED|MISSING|DECLINED|REFUSED|DOWN|REJECTED|HIGH|CRITICAL|DENIED|INVALID|ERROR|ENGAGED|DISABLED|DELETED)$|_MISSING$|_FAILED$|MISMATCH|UNVERIFIED|MALFORMED|EXCEEDS|OVER_/;
const WARN = /^(PENDING|RUNNING|QUEUED|AWAITING_APPROVAL|PARTIAL|MEDIUM|TIMEOUT|CANCELLED|DUPLICATE|IGNORED|PENDING_REVIEW|NOT_EXPECTED)$|^PARTIAL_|_PENDING$|LATE_/;

/** Status is always written out as text; the colour only reinforces it. */
function chip(text, tone) {
  const t = show(text);
  const cls = tone || (GOOD.test(t) ? 'good' : BAD.test(t) ? 'bad' : WARN.test(t) ? 'warn' : 'plain');
  return h('span', { class: 'chip ' + cls }, t);
}
const chips = list => (list && list.length ? h('span', { class: 'chips' }, list.map(x => chip(x))) : '—');
const mono = text => h('span', { class: 'mono' }, show(text));
const time = iso => h('time', { datetime: iso || '', title: iso || '' }, fmtTime(iso));
const money = (v, ccy) => h('span', { class: 'num' }, fmtMoney(v), ccy ? ' ' + ccy : '');
const txnLink = id => h('a', { href: '#/transactions/' + encodeURIComponent(id), class: 'mono' }, id);
const invLink = (id, label) => h('a', { href: '#/investigate/' + encodeURIComponent(id), class: 'mono', title: id }, label || String(id).slice(0, 8));
const muted = (...kids) => h('p', { class: 'muted' }, kids);
const field = (label, input) => h('label', { class: 'field' }, h('span', {}, label), input);

function kv(pairs) {
  return h('dl', { class: 'kv' }, pairs.filter(Boolean).map(([k, v]) => [h('dt', {}, k), h('dd', {}, v instanceof Node ? v : show(v))]));
}

/** cols: [header, row => Node|string]. */
function table(cols, rows, { empty = 'Nothing to show.', onRow } = {}) {
  if (!rows || !rows.length) return h('p', { class: 'empty' }, empty);
  return h('div', { class: 'scroll' }, h('table', {},
    h('thead', {}, h('tr', {}, cols.map(c => h('th', { scope: 'col' }, c[0])))),
    h('tbody', {}, rows.map(r => h('tr', {
      class: onRow ? 'clickable' : null,
      onclick: onRow ? e => { if (!e.target.closest('a,button,input,summary')) onRow(r); } : null,
    }, cols.map(c => h('td', {}, c[1](r))))))));
}

function bars(rows, { empty }) { // rows: [label, count, extra]
  if (!rows.length) return h('p', { class: 'empty' }, empty);
  const max = Math.max(...rows.map(r => r[1]), 1);
  return h('ul', { class: 'bars' }, rows.map(([label, count, extra]) => h('li', {},
    h('span', { class: 'bar-label' }, label),
    h('span', { class: 'bar-track', 'aria-hidden': 'true' }, h('span', { class: 'bar-fill', style: `width:${Math.round(count / max * 100)}%` })),
    h('span', { class: 'bar-value num' }, fmtCount(count), extra ? [' ', extra] : null))));
}

function errorBox(err, retry) {
  return h('div', { class: 'error', role: 'alert' }, h('strong', {}, 'Request failed. '), err && err.message ? err.message : String(err),
    retry ? [' ', h('button', { type: 'button', class: 'ghost', onclick: () => retry() }, 'Retry')] : null);
}

/** A card whose body is produced by an async loader: shows loading, then content or the error with a retry. */
function panel(title, loader, headExtra) {
  const body = h('div', { class: 'card-body' });
  const sec = h('section', { class: 'card' }, h('div', { class: 'card-head' }, h('h2', {}, title), headExtra), body);
  sec.reload = async (quiet) => {
    if (!quiet) body.replaceChildren(h('p', { class: 'muted loading' }, 'Loading…'));
    try {
      const out = await loader(sec);
      body.replaceChildren(...[out].flat(Infinity).filter(x => x !== null && x !== undefined && x !== false));
    } catch (e) {
      body.replaceChildren(errorBox(e, sec.reload));
    }
  };
  sec.reload();
  return sec;
}

/** Runs a mutating action from a button: disables it, reports failure next to it. */
async function act(btn, msgEl, fn) {
  btn.disabled = true;
  if (msgEl) msgEl.replaceChildren();
  try {
    await fn();
  } catch (e) {
    if (msgEl) msgEl.replaceChildren(errorBox(e));
  } finally {
    btn.disabled = false;
  }
}

// ---------- API ----------

/** Which scope an endpoint needs, so a 403 can say what is missing. Mirrors the @PreAuthorize annotations. */
function requiredScope(method, path) {
  const p = path.split('?')[0];
  if (method === 'GET') {
    if (/^\/(transactions|workbook|imports)/.test(p)) return 'txn:read';
    if (p.startsWith('/analytics')) return 'analytics:read';
    if (p.startsWith('/knowledge')) return 'knowledge:read';
    return null;
  }
  if (p === '/imports') return 'import:write';
  if (p === '/evaluations/runs') return 'eval:run';
  if (p === '/investigations') return 'investigate';
  if (/\/(cancel|feedback)$/.test(p)) return null;
  return 'admin';
}

function httpError(status, statusText, body, method, path) {
  let detail = '';
  if (body && typeof body === 'object') detail = body.detail || body.message || body.title || body.error || '';
  else if (typeof body === 'string') detail = body.slice(0, 300);
  let msg = `HTTP ${status}${statusText ? ' ' + statusText : ''}`;
  if (detail) msg += ` — ${detail}`;
  if (status === 403) {
    const scope = requiredScope(method, path);
    msg += scope ? ` — missing permission: ${scope}` : ' — you do not have permission for this action';
  }
  if (status === 401) msg += ' — sign in again (reload the page)';
  const err = new Error(msg);
  err.status = status;
  err.body = body;
  return err;
}

function parseBody(text) {
  if (!text) return null;
  try { return parseJson(text); } catch { return text; }
}

async function api(path, { method = 'GET', json, headers } = {}) {
  const opts = { method, headers: { Accept: 'application/json', ...headers } };
  if (method !== 'GET') opts.headers['X-Requested-With'] = 'txn-dashboard'; // required by the server's CSRF filter
  if (json !== undefined) {
    opts.headers['Content-Type'] = 'application/json';
    opts.body = JSON.stringify(json);
  }
  let res;
  try {
    res = await fetch(API + path, opts);
  } catch (e) {
    throw new Error('Network error — the server is unreachable (' + e.message + ')');
  }
  const body = parseBody(await res.text());
  if (!res.ok) throw httpError(res.status, res.statusText, body, method, path);
  return body;
}

function qs(params) {
  const u = new URLSearchParams();
  for (const [k, v] of Object.entries(params)) if (v !== null && v !== undefined && String(v).trim() !== '') u.set(k, String(v).trim());
  const s = u.toString();
  return s ? '?' + s : '';
}

// ---------- Overview ----------

function viewOverview(root) {
  root.append(h('h1', {}, 'Overview'));
  const kpis = panel('Operations summary', async () => {
    const o = await api('/overview');
    const m = o.metrics || {};
    const model = o.model || {};
    const tile = (label, value, sub) => h('div', { class: 'tile' }, h('div', { class: 'tile-label' }, label), h('div', { class: 'tile-value' }, value), sub ? h('div', { class: 'tile-sub' }, sub) : null);
    const values = Object.entries(m.totalValueByCurrency || {});
    return [
      h('div', { class: 'tiles' },
        tile('Total transactions', fmtCount(m.totalTransactions)),
        tile('Total financial value', values.length
          ? h('ul', { class: 'plain' }, values.map(([ccy, v]) => h('li', {}, money(v, ccy))))
          : '—', 'Per currency — never summed across currencies'),
        tile('Total events', fmtCount(m.totalEvents), m.orphanEvents ? `${fmtCount(m.orphanEvents)} orphan events` : null),
        tile('Lifecycle exceptions', fmtCount(m.transactionsWithExceptions), 'Transactions with at least one exception'),
        tile('Successful', fmtCount(m.successfulTransactions)),
        tile('Failed', fmtCount(m.failedTransactions)),
        tile('Agent investigations', fmtCount(o.investigations)),
        o.spend ? tile('Model spend (estimate)', h('span', {}, `USD ${Number(o.spend.spentUsd).toFixed(2)} `, o.spend.exhausted ? chip('EXHAUSTED') : null),
          Number(o.spend.budgetUsd) > 0
            ? `of USD ${Number(o.spend.budgetUsd).toFixed(2)} budget · ${fmtCount(o.spend.llmCalls)} model calls · list price × tokens`
            : `no budget set · ${fmtCount(o.spend.llmCalls)} model calls · list price × tokens`) : null,
        tile('Model / provider', h('span', {}, 'Gateway ', chip(model.gatewayStatus)), kv([
          ['Gateway', model.gateway], ['Alias', model.alias], ['Configured model', model.configuredModel],
          ['Kill switch', chip(model.killSwitch ? 'ENGAGED' : 'OFF')],
        ]))),
      muted('Gateway status is a liveness check of the proxy only; a completed investigation is the proof that the model answers.'),
      h('h3', {}, 'Transactions by status'),
      bars(Object.entries(m.transactionsByStatus || {}).sort((a, b) => b[1] - a[1]), { empty: 'No transactions imported yet.' }),
      h('h3', {}, 'Exceptions by code'),
      bars(Object.entries(m.exceptionsByCode || {}).sort((a, b) => b[1] - a[1]), { empty: 'No lifecycle exceptions.' }),
    ];
  });

  const byAcquirer = panel('Exceptions by acquirer', async () => {
    const c = await api('/analytics/compare' + qs({ dimension: 'acquirer' }));
    const cohorts = (c.cohorts || []).slice().sort((a, b) => b.affected - a.affected);
    return [
      c.largestCohort ? h('p', {}, 'Largest affected cohort: ', h('strong', {}, c.largestCohort)) : null,
      bars(cohorts.map(x => [x.key, x.affected, `of ${fmtCount(x.transactions)} (${show(x.affectedRatePct)}%)`]), { empty: 'No cohorts — import a workbook first.' }),
      table([
        ['Acquirer', x => x.key],
        ['Transactions', x => fmtCount(x.transactions)],
        ['Affected', x => fmtCount(x.affected)],
        ['Affected rate', x => show(x.affectedRatePct) + '%'],
        ['Affected value', x => money(x.affectedValue, x.currency)],
        ['Samples', x => (x.sampleTransactionIds || []).length ? h('span', { class: 'chips' }, x.sampleTransactionIds.map(txnLink)) : '—'],
      ], cohorts, { empty: '' }),
    ];
  });

  // Excel
  const history = panel('Import history', async () => {
    const rows = await api('/imports');
    return table([
      ['File', r => r.fileName],
      ['Status', r => chip(r.status)],
      ['Txns inserted / updated', r => `${fmtCount(r.transactionsInserted)} / ${fmtCount(r.transactionsUpdated)}`],
      ['Events inserted / updated', r => `${fmtCount(r.eventsInserted)} / ${fmtCount(r.eventsUpdated)}`],
      ['Unchanged', r => fmtCount(r.unchangedRows)],
      ['Invalid', r => fmtCount(r.invalidRows)],
      ['Orphan events', r => fmtCount(r.orphanEvents)],
      ['Imported by', r => r.importedBy],
      ['At', r => time(r.createdAt)],
    ], rows, { empty: 'No imports yet.' });
  });

  const file = h('input', { type: 'file', accept: '.xlsx,application/vnd.openxmlformats-officedocument.spreadsheetml.sheet', disabled: !can('import:write') });
  const uploadBtn = h('button', { type: 'submit', class: 'primary', disabled: !can('import:write') }, 'Upload Excel');
  const progress = h('progress', { max: 100, value: 0, hidden: true, 'aria-label': 'Upload progress' });
  const state = h('div', { role: 'status', 'aria-live': 'polite' });
  const result = h('div', {});
  const excel = h('section', { class: 'card' },
    h('div', { class: 'card-head' }, h('h2', {}, 'Excel workbook')),
    h('div', { class: 'card-body' },
      h('p', {}, h('a', { class: 'button', href: API + '/workbook/sample', download: 'transactions.xlsx' }, 'Download sample workbook')),
      h('form', {
        class: 'row', onsubmit: e => {
          e.preventDefault();
          if (!file.files.length) { state.replaceChildren(errorBox(new Error('Choose an .xlsx file first.'))); return; }
          uploadWorkbook(file.files[0], { uploadBtn, progress, state, result, done: () => { history.reload(); kpis.reload(); byAcquirer.reload(); } });
        },
      }, field('Workbook (.xlsx)', file), uploadBtn),
      can('import:write') ? null : muted('Uploading needs the import:write permission, which your account does not have.'),
      progress, state, result));

  root.append(kpis, byAcquirer, excel, history);

  if (can('admin')) root.append(adminStrip(() => kpis.reload()));
}

function uploadWorkbook(f, ui) {
  const xhr = new XMLHttpRequest();
  const form = new FormData();
  form.append('file', f);
  ui.uploadBtn.disabled = true;
  ui.progress.hidden = false;
  ui.progress.value = 0;
  ui.result.replaceChildren();
  ui.state.replaceChildren('Uploading ' + f.name + '…');
  xhr.upload.addEventListener('progress', e => {
    if (e.lengthComputable) ui.progress.value = Math.round(e.loaded / e.total * 100);
  });
  xhr.upload.addEventListener('load', () => {
    ui.progress.removeAttribute('value'); // indeterminate while the server validates and imports
    ui.state.replaceChildren('Uploaded. Validating and importing…');
  });
  const finish = () => { ui.uploadBtn.disabled = false; ui.progress.hidden = true; };
  xhr.addEventListener('error', () => { finish(); ui.state.replaceChildren(errorBox(new Error('Network error during upload.'))); });
  xhr.addEventListener('load', () => {
    finish();
    const body = parseBody(xhr.responseText);
    const isResult = body && typeof body === 'object' && 'batchId' in body;
    if (!isResult) { // 200 and 422 both carry an ImportResult; anything else is a plain failure
      ui.state.replaceChildren(errorBox(httpError(xhr.status, xhr.statusText, body, 'POST', '/imports')));
      return;
    }
    ui.state.replaceChildren('Import finished: ', chip(body.status), body.message ? ' ' + body.message : '');
    ui.result.replaceChildren(
      kv([
        ['File', body.fileName], ['Batch', mono(body.batchId)],
        ['Transactions inserted', fmtCount(body.transactionsInserted)], ['Transactions updated', fmtCount(body.transactionsUpdated)],
        ['Events inserted', fmtCount(body.eventsInserted)], ['Events updated', fmtCount(body.eventsUpdated)],
        ['Unchanged rows', fmtCount(body.unchangedRows)], ['Invalid rows', fmtCount(body.invalidRows)],
        ['Orphan events', fmtCount(body.orphanEvents)],
      ]),
      h('h3', {}, 'Validation failures'),
      table([['Sheet', e => e.sheet], ['Row', e => e.row], ['Column', e => e.column], ['Message', e => e.message]],
        body.errors, { empty: 'No validation failures.' }));
    ui.done();
  });
  xhr.open('POST', API + '/imports');
  xhr.setRequestHeader('X-Requested-With', 'txn-dashboard');
  xhr.setRequestHeader('Accept', 'application/json');
  xhr.send(form);
}

function adminStrip(onChange) {
  const msg = h('div', {});
  const killStatus = h('span', {}, 'loading…');
  let engaged = null;
  const killBtn = h('button', { type: 'button', disabled: true }, 'Kill switch');
  const paint = () => {
    killStatus.replaceChildren(chip(engaged ? 'ENGAGED' : 'OFF'));
    killBtn.textContent = engaged ? 'Disengage kill switch' : 'Engage kill switch';
    killBtn.className = engaged ? '' : 'danger';
    killBtn.setAttribute('aria-pressed', String(!!engaged));
    killBtn.disabled = false;
  };
  api('/admin/kill-switch').then(r => { engaged = !!r.engaged; paint(); }, e => msg.replaceChildren(errorBox(e)));
  killBtn.addEventListener('click', () => act(killBtn, msg, async () => {
    const r = await api('/admin/kill-switch' + qs({ engaged: !engaged }), { method: 'POST' });
    engaged = !!r.engaged;
    paint();
    onChange();
  }));

  const signal = h('div', { role: 'status', 'aria-live': 'polite' });
  const synth = h('button', { type: 'button' }, 'Generate synthetic clearing-delay event');
  synth.addEventListener('click', () => act(synth, signal, async () => {
    const s = await api('/events/synthetic' + qs({ type: 'CLEARING_DELAY' }), { method: 'POST' });
    signal.replaceChildren(kv([
      ['Signal', chip(s.status)], ['Message', s.message], ['Cohort', s.cohort], ['Affected', fmtCount(s.affected)],
      ['Signal key', mono(s.signalKey)],
      ['Investigation', s.investigationId ? invLink(s.investigationId, 'Open investigation ' + String(s.investigationId).slice(0, 8)) : '—'],
    ]));
  }));

  return h('section', { class: 'card admin' },
    h('div', { class: 'card-head' }, h('h2', {}, 'Administration')),
    h('div', { class: 'card-body' },
      h('div', { class: 'row' }, h('span', {}, 'Agent kill switch: ', killStatus), killBtn, synth),
      muted('While the kill switch is engaged, no model call is made and running investigations fail with KILL_SWITCH.'),
      msg, signal));
}

// ---------- Transactions ----------

let txnFilter = {};
let txnOffset = 0;
const TXN_LIMIT = 25;

function viewTransactions(root) {
  root.append(h('h1', {}, 'Transactions'));
  const input = (name, attrs = {}) => h('input', { name, type: 'text', value: txnFilter[name] || '', ...attrs });
  const eventType = h('select', { name: 'eventType' }, ['', 'AUTHORIZATION', 'CAPTURE', 'CLEARING', 'SETTLEMENT', 'REVERSAL', 'REFUND']
    .map(v => h('option', { value: v, selected: (txnFilter.eventType || '') === v }, v || 'Any')));
  const form = h('form', { class: 'card filters' },
    field('Transaction id', input('transactionId', { placeholder: 'TXN-…' })),
    field('Merchant', input('merchant')),
    field('Acquirer', input('acquirerId')),
    field('Payment rail', input('paymentRail')),
    field('Event type', eventType),
    field('Status', input('status', { placeholder: 'e.g. SETTLED' })),
    field('Amount min', input('minAmount', { type: 'number', step: '0.01', min: '0', inputmode: 'decimal' })),
    field('Amount max', input('maxAmount', { type: 'number', step: '0.01', min: '0', inputmode: 'decimal' })),
    field('Date from', input('from', { type: 'datetime-local' })),
    field('Date to', input('to', { type: 'datetime-local' })),
    field('Exception code', input('exceptionCode', { placeholder: 'e.g. CLEARING_MISSING or ANY' })),
    h('div', { class: 'row end' },
      h('button', { type: 'submit', class: 'primary' }, 'Search'),
      h('button', { type: 'button', onclick: () => { txnFilter = {}; txnOffset = 0; route(); } }, 'Reset')));

  const list = panel('Results', async () => {
    const iso = v => (v ? new Date(v).toISOString() : '');
    const page = await api('/transactions' + qs({ ...txnFilter, from: iso(txnFilter.from), to: iso(txnFilter.to), limit: TXN_LIMIT, offset: txnOffset }));
    const items = page.items || [];
    const first = items.length ? page.offset + 1 : 0;
    const pager = h('div', { class: 'row pager' },
      h('span', { class: 'muted' }, `${fmtCount(first)}–${fmtCount(page.offset + items.length)} of ${fmtCount(page.total)}`),
      h('button', { type: 'button', disabled: page.offset <= 0, onclick: () => { txnOffset = Math.max(0, page.offset - page.limit); list.reload(); } }, 'Previous'),
      h('button', { type: 'button', disabled: page.offset + items.length >= page.total, onclick: () => { txnOffset = page.offset + page.limit; list.reload(); } }, 'Next'));
    return [
      table([
        ['Transaction', s => txnLink(s.transaction.transactionId)],
        ['Merchant', s => s.transaction.merchantName || s.transaction.merchantId],
        ['Acquirer', s => s.transaction.acquirerId],
        ['Rail', s => s.transaction.paymentRail],
        ['Amount', s => money(s.transaction.amount, s.transaction.currency)],
        ['Status', s => chip(s.transaction.transactionStatus)],
        ['Exceptions', s => chips(s.exceptionCodes)],
        ['Created', s => time(s.transaction.createdAt)],
      ], items, { empty: 'No transactions match these filters.', onRow: s => { location.hash = '#/transactions/' + encodeURIComponent(s.transaction.transactionId); } }),
      pager,
    ];
  });

  form.addEventListener('submit', e => {
    e.preventDefault();
    txnFilter = Object.fromEntries(new FormData(form));
    txnOffset = 0;
    list.reload();
  });
  root.append(form, list);
}

function viewTransaction(root, id) {
  root.append(h('p', {}, h('a', { href: '#/transactions' }, '← Transactions')), h('h1', {}, 'Transaction ', mono(id)));
  root.append(panel('Detail', async () => {
    const d = await api('/transactions/' + encodeURIComponent(id));
    const t = d.transaction;
    const tl = d.timeline || {};
    const stages = tl.stages || {};
    const order = [...STAGES, ...Object.keys(stages).filter(s => !STAGES.includes(s))];
    const question = `Investigate ${t.transactionId} and explain its complete lifecycle.`;
    return [
      h('div', { class: 'row' },
        chip(t.transactionStatus),
        h('a', {
          class: 'button primary' + (can('investigate') ? '' : ' disabled'), 'aria-disabled': can('investigate') ? null : 'true',
          href: can('investigate') ? '#/investigate?q=' + encodeURIComponent(question) : null,
        }, 'Investigate this transaction'),
        can('investigate') ? null : h('span', { class: 'muted' }, 'Needs the investigate permission.')),
      kv([
        ['Transaction id', mono(t.transactionId)], ['Amount', money(t.amount, t.currency)],
        ['Merchant', `${show(t.merchantName)} (${show(t.merchantId)})`], ['Acquirer', t.acquirerId], ['Payment rail', t.paymentRail],
        ['Created', time(t.createdAt)], ['Source system', t.sourceSystem], ['Correlation id', mono(t.correlationId)],
        ['Original transaction', t.originalTransactionId ? txnLink(t.originalTransactionId) : '—'],
        ['Root transaction', t.rootTransactionId ? txnLink(t.rootTransactionId) : '—'],
        ['Customer reference (masked)', mono(t.customerReferenceMasked)],
      ]),
      h('h3', {}, 'Lifecycle'),
      h('ol', { class: 'lifecycle' }, order.map(s => {
        const state = stages[s] || 'UNKNOWN';
        return h('li', { class: 'stage', 'data-state': state }, h('span', { class: 'stage-name' }, s), chip(state));
      })),
      h('h3', {}, 'Findings'),
      (tl.findings || []).length
        ? h('ul', { class: 'findings' }, tl.findings.map(f => h('li', {},
          chip(f.severity, f.severity === 'INFO' ? 'plain' : null), ' ', h('strong', {}, f.code), ' — ', f.message,
          (f.eventIds || []).length ? h('span', { class: 'muted' }, ' Evidence: ', f.eventIds.join(', ')) : null)))
        : h('p', { class: 'empty' }, 'No lifecycle findings.'),
      h('h3', {}, 'Related transactions'),
      table([
        ['Relation', r => r.relationType],
        ['Transaction', r => txnLink(r.transaction.transactionId)],
        ['Amount', r => money(r.transaction.amount, r.transaction.currency)],
        ['Status', r => chip(r.transaction.transactionStatus)],
        ['Created', r => time(r.transaction.createdAt)],
      ], d.related, { empty: 'No related transactions.' }),
      h('h3', {}, 'Event timeline'),
      table([
        ['Event id', e => mono(e.eventId)],
        ['Type', e => e.eventType],
        ['Status', e => chip(e.eventStatus)],
        ['Event time', e => time(e.eventTimestamp)],
        ['Ingested', e => time(e.ingestionTimestamp)],
        ['Amount', e => money(e.amount, e.currency)],
        ['Response code', e => show(e.responseCode)],
        ['Description (untrusted source text)', e => h('span', { class: 'pre' }, show(e.description))],
      ], tl.events, { empty: 'No events recorded for this transaction.' }),
    ];
  }));
}

// ---------- AI Investigator ----------

function sessionId() {
  let id = sessionStorage.getItem('sessionId');
  if (!id) {
    id = crypto.randomUUID();
    sessionStorage.setItem('sessionId', id);
  }
  return id;
}

function viewInvestigate(root, id, params) {
  root.append(h('h1', {}, 'AI Investigator'));
  const allowed = can('investigate');
  const q = h('textarea', { rows: 3, maxlength: 4000, required: true, value: params.get('q') || '', placeholder: 'Ask about a transaction, a cohort or an exception pattern…' });
  const approval = h('input', { type: 'checkbox' });
  const msg = h('div', {});
  const submit = h('button', { type: 'submit', class: 'primary', disabled: !allowed }, 'Investigate');
  const form = h('form', { class: 'card ask' },
    field('Question for the Transaction Investigation Agent', q),
    h('div', { class: 'chips suggestions', role: 'group', 'aria-label': 'Suggested questions' },
      SUGGESTIONS.map(s => h('button', { type: 'button', class: 'suggest', onclick: () => { q.value = s; q.focus(); } }, s))),
    h('div', { class: 'row' },
      submit,
      h('label', { class: 'check' }, approval, ' Require human approval before the agent runs'),
      h('button', {
        type: 'button', class: 'ghost', title: 'Follow-up questions share context within a session',
        onclick: () => {
          sessionStorage.removeItem('sessionId');
          if (location.hash === '#/investigate') route(); else location.hash = '#/investigate';
        },
      }, 'New session')),
    allowed ? null : muted('Starting an investigation needs the investigate permission, which your account does not have.'),
    msg);
  form.addEventListener('submit', e => {
    e.preventDefault();
    const question = q.value.trim();
    if (!question) return;
    act(submit, msg, async () => {
      const r = await api('/investigations', { method: 'POST', json: { question, sessionId: sessionId(), requireApproval: approval.checked } });
      location.hash = '#/investigate/' + encodeURIComponent(r.investigationId);
    });
  });

  // The conversation is the server's own record of this tab's session, not a client-side copy.
  const turns = panel('Conversation in this session', async () => {
    const mine = (await api('/investigations' + qs({ limit: 200 }))).filter(i => i.sessionId === sessionId())
      .sort((a, b) => String(a.createdAt).localeCompare(String(b.createdAt)));
    if (!mine.length) return h('p', { class: 'empty' }, 'No questions asked in this session yet. Follow-up questions share context with earlier ones.');
    return h('ol', { class: 'turns' }, mine.map(i => h('li', { class: i.investigationId === id ? 'current' : null },
      h('div', { class: 'turn-q' }, h('span', { class: 'muted' }, 'You: '), i.question),
      h('div', { class: 'turn-a' }, chip(i.status), ' ',
        i.report && i.report.summary ? h('span', { class: 'pre' }, i.report.summary) : h('span', { class: 'muted' }, TERMINAL.has(i.status) ? 'No report.' : 'In progress…'),
        ' ', i.investigationId === id ? h('span', { class: 'muted' }, '(shown below)') : invLink(i.investigationId, 'Open')))));
  });

  root.append(form, turns);
  if (id) root.append(investigationPanel(id, () => turns.reload(true)));
}

function investigationPanel(id, onSettled) {
  const seen = new Set();
  let es = null, gone = false, terminal = false, status = null;
  cleanups.push(() => { gone = true; if (es) es.close(); });

  const statusEl = h('span', {}, chip('LOADING', 'plain'));
  const stageEl = h('span', { class: 'muted' });
  const head = h('div', {});
  const actions = h('div', { class: 'row' });
  const actionMsg = h('div', {});
  const feed = h('ol', { class: 'feed', 'aria-live': 'polite', 'aria-label': 'Live execution feed' });
  const feedEmpty = h('p', { class: 'empty' }, 'Waiting for the first event…');
  const reportBox = h('div', {});
  const auditBox = h('div', {});

  function setStatus(s) {
    if (!s || s === status) return;
    status = s;
    terminal = TERMINAL.has(s);
    statusEl.replaceChildren(chip(s));
    actions.replaceChildren();
    if (!terminal) {
      const cancel = h('button', { type: 'button', class: 'danger' }, 'Cancel investigation');
      cancel.addEventListener('click', () => act(cancel, actionMsg, async () => {
        await api(`/investigations/${id}/cancel`, { method: 'POST' });
        actionMsg.replaceChildren(muted('Cancellation requested.'));
      }));
      actions.append(cancel);
      api(`/investigations/${id}/workflow`).then(w => { if (!terminal) stageEl.textContent = 'Workflow stage: ' + show(w.stage); }, () => {});
    } else {
      stageEl.textContent = '';
    }
    if (s === 'AWAITING_APPROVAL') {
      if (can('admin')) {
        const decide = approved => async e => act(e.currentTarget, actionMsg, async () => {
          await api(`/investigations/${id}/decision` + qs({ approved }), { method: 'POST' });
          await refresh();
        });
        actions.append(h('button', { type: 'button', class: 'primary', onclick: decide(true) }, 'Approve'),
          h('button', { type: 'button', onclick: decide(false) }, 'Reject'));
      } else {
        actions.append(h('span', { class: 'muted' }, 'Waiting for an administrator to approve or reject.'));
      }
    }
  }

  /** @return false when this event id was already rendered (replay after reconnect) */
  function addEvent(seq, type, payload, at) {
    if (seen.has(seq)) return false;
    seen.add(seq);
    feedEmpty.remove();
    feed.append(feedItem(type, payload && typeof payload === 'object' ? payload : { value: payload }, at));
    return true;
  }

  async function refresh() {
    const d = await api('/investigations/' + encodeURIComponent(id));
    head.replaceChildren(
      h('p', { class: 'question' }, h('span', { class: 'muted' }, 'Question: '), d.question),
      kv([
        ['Investigation', mono(d.investigationId)], ['Asked by', d.userId], ['Mode', d.mode], ['Created', time(d.createdAt)],
        ['Started', time(d.startedAt)], ['Completed', time(d.completedAt)],
        (d.transactionRefs || []).length ? ['Transaction refs', h('span', { class: 'chips' }, d.transactionRefs.map(txnLink))] : null,
        d.playbookId ? ['Playbook', `${d.playbookId} v${show(d.playbookVersion)}`] : null,
        d.playbookReason ? ['Why this playbook', d.playbookReason] : null,
      ]));
    for (const e of d.events || []) addEvent(Number(e.seq), e.type, e.payload, e.at);
    setStatus(d.status);
    if (terminal) {
      if (es) { es.close(); es = null; }
      reportBox.replaceChildren(renderReport(d, refresh));
      auditBox.replaceChildren(h('h3', {}, 'Tool audit'), table([
        ['Tool', a => `${show(a.tool)} v${show(a.version)}`],
        ['Source', a => a.source],
        ['Arguments', a => h('code', { class: 'pre' }, show(a.arguments))],
        ['Outcome', a => chip(a.outcome)],
        ['Detail', a => h('span', { class: 'pre' }, show(a.detail))],
        ['Duration', a => (a.durationMs === null || a.durationMs === undefined ? '—' : a.durationMs + ' ms')],
        ['At', a => time(a.at)],
      ], d.toolAudit, { empty: 'No tool calls were audited for this investigation.' }));
      if ((d.events || []).length === 0) feedEmpty.textContent = 'No events were recorded.';
      onSettled();
    } else if (!es && !gone) {
      openStream();
    }
  }

  function openStream() {
    // The browser sends the Basic credentials and, on reconnect, Last-Event-ID; the server resumes from there.
    es = new EventSource(`${API}/investigations/${encodeURIComponent(id)}/stream`);
    const source = es;
    for (const type of SSE_TYPES) {
      source.addEventListener(type, ev => {
        let payload = parseBody(ev.data);
        if (typeof payload === 'string') payload = parseBody(payload); // tolerate a JSON-encoded string
        if (!addEvent(Number(ev.lastEventId), type, payload)) return;
        if (type === 'status' && payload) setStatus(payload.status);
        if (type === 'completed') {
          source.close();
          if (es === source) es = null;
          refresh().catch(e => reportBox.replaceChildren(errorBox(e, refresh)));
        }
      });
    }
    source.onerror = async () => {
      if (gone || es !== source) return;
      const dead = source.readyState === EventSource.CLOSED; // the browser gave up (HTTP error); otherwise it reconnects itself
      if (dead) es = null;
      try { await refresh(); } catch { /* the next reconnect retries */ }
      if (dead && !terminal && !gone && !es) setTimeout(() => { if (!gone && !terminal && !es) openStream(); }, 3000);
    };
  }

  const sec = h('section', { class: 'card' },
    h('div', { class: 'card-head' }, h('h2', {}, 'Investigation ', mono(String(id).slice(0, 8))), h('span', { class: 'row' }, stageEl, statusEl)),
    h('div', { class: 'card-body' }, head, actions, actionMsg,
      h('h3', {}, 'Execution feed'), feed, feedEmpty, reportBox, auditBox));
  refresh().catch(e => head.replaceChildren(errorBox(e, () => refresh().catch(() => {}))));
  return sec;
}

function feedItem(type, p, at) {
  const line = (label, ...body) => [h('span', { class: 'feed-type' }, label), ' ', body];
  const pre = text => h('pre', { class: 'pre block' }, show(text));
  let cls = '', body;
  switch (type) {
    case 'status': body = line('Status', chip(p.status)); break;
    case 'playbook_selected':
      cls = 'key';
      body = [line('Playbook selected', h('strong', {}, `${show(p.playbookId)} v${show(p.version)}`), ' ', chip('risk ' + show(p.riskLevel), 'plain')),
        h('div', {}, h('span', { class: 'muted' }, 'Why: '), show(p.reason)),
        h('div', {}, h('span', { class: 'muted' }, 'Tools available: '), chips(p.tools)),
        (p.specialists || []).length ? h('div', {}, h('span', { class: 'muted' }, 'Specialists: '), chips(p.specialists)) : null];
      break;
    case 'specialist_started':
      body = [line('Specialist started', h('strong', {}, show(p.specialist)), ' ', chip('STARTED', 'warn')),
        h('div', { class: 'muted' }, `Task ${show(p.taskId)} · up to ${show(p.maxToolCalls)} tool calls · deadline ${show(p.deadlineSeconds)}s · tools: ${(p.allowedTools || []).join(', ') || 'none'}`)];
      break;
    case 'specialist_completed':
      body = [line('Specialist completed', h('strong', {}, show(p.specialist)), ' ', chip(p.status)),
        h('div', { class: 'pre' }, show(p.summary)),
        h('div', { class: 'muted' }, `${show(p.findings)} findings · ${show(p.toolCalls)} tool calls`)];
      break;
    case 'llm_call': body = line('Model call', mono(p.model), h('span', { class: 'muted' }, ` · ${show(p.messages)} messages in context`)); break;
    case 'assistant_text': body = [line('Agent'), h('div', { class: 'pre' }, show(p.text))]; break;
    case 'tool_call': body = [line('Tool call', mono(p.tool)), pre(p.arguments)]; break;
    case 'tool_result':
      body = line('Tool result', mono(p.tool), ' ', chip(p.status), (p.flags || []).length ? [' flags: ', chips(p.flags)] : null,
        h('span', { class: 'muted' }, ` · ${show(p.bytes)} bytes`));
      break;
    case 'budget_exhausted': cls = 'warn'; body = line('Budget exhausted', chip(p.reason, 'warn'), ' The agent was told to report what is established so far.'); break;
    case 'approval_requested': cls = 'warn'; body = line('Approval requested', `Waiting up to ${show(p.timeoutMinutes)} minutes for an administrator.`); break;
    case 'approved': body = line('Approved', 'by ', show(p.by)); break;
    case 'refused': cls = 'bad'; body = [line('Refused', chip(p.code, 'bad')), h('div', { class: 'pre' }, show(p.message))]; break;
    case 'completed':
      cls = 'key';
      body = line('Completed', chip(p.status), ` outcome ${show(p.outcome)} · self-check score ${show(p.evalScore)} · ${show(p.toolCalls)} tool calls · ${show(p.llmCalls)} model calls · ${show(p.tokens)} tokens`);
      break;
    default: body = [line(type), pre(p)];
  }
  return h('li', { class: 'feed-item ' + cls }, at ? h('time', { class: 'feed-at muted', datetime: at, title: at }, new Date(at).toLocaleTimeString()) : null, h('div', { class: 'feed-body' }, body));
}

function renderReport(d, refresh) {
  const r = d.report && typeof d.report === 'object' ? d.report : null;
  const out = [h('h3', {}, 'Report')];
  const warnings = (r && r.warnings) || [];
  if (warnings.length || d.status !== 'COMPLETED') {
    out.push(h('div', { class: 'warning', role: 'alert' }, h('strong', {}, 'Read with care. '),
      d.status !== 'COMPLETED' ? ['This investigation ended as ', chip(d.status), d.outcome ? ` (${d.outcome}). ` : '. '] : null,
      warnings.length ? ['Warnings: ', chips(warnings)] : null));
  }
  if (!r) {
    out.push(h('p', { class: 'empty' }, 'No report was stored for this investigation.'));
  } else {
    const list = (title, items, render = x => h('span', { class: 'pre' }, show(x))) =>
      [h('h4', {}, title), (items || []).length ? h('ul', { class: 'report-list' }, items.map(x => h('li', {}, render(x)))) : h('p', { class: 'empty' }, 'None.')];
    out.push(
      h('h4', {}, 'Summary'), h('p', { class: 'pre summary' }, r.summary || '—'),
      list('Confirmed facts', r.confirmedFacts), list('Hypotheses', r.hypotheses), list('Unknowns', r.unknowns),
      list('Recommendations', r.recommendations),
      h('h4', {}, 'Evidence references'), (r.evidenceRefs || []).length ? h('p', { class: 'chips' }, r.evidenceRefs.map(e => mono(e))) : h('p', { class: 'empty' }, 'None.'),
      h('h4', {}, 'Transaction references'), (r.transactionRefs || []).length ? h('p', { class: 'chips' }, r.transactionRefs.map(t => txnLink(show(t)))) : h('p', { class: 'empty' }, 'None.'));
  }
  const detail = d.evalDetail && typeof d.evalDetail === 'object' ? d.evalDetail : {};
  out.push(h('h4', {}, 'Run statistics'), kv([
    ['Outcome', d.outcome], ['Tool calls', fmtCount(d.toolCalls)], ['Model calls', fmtCount(d.llmCalls)],
    ['Prompt tokens', fmtCount(d.promptTokens)], ['Completion tokens', fmtCount(d.completionTokens)],
    ['Cost', d.costUsd === null || d.costUsd === undefined ? '—' : 'USD ' + d.costUsd],
    ['Model alias', d.modelAlias], ['Model version', d.modelVersion], ['Prompt version', d.promptVersion],
    ['Self-check score', d.evalScore], ['Trace id', mono(d.traceId)],
    ...Object.entries(detail).map(([k, v]) => ['· ' + k, Array.isArray(v) ? (v.length ? v.map(show).join('; ') : 'none') : show(v)]),
  ]));

  // Feedback
  const comment = h('input', { type: 'text', maxlength: 1000, value: d.feedbackComment || '' });
  const msg = h('div', {});
  const rate = rating => e => act(e.currentTarget, msg, async () => {
    await api(`/investigations/${d.investigationId}/feedback`, { method: 'POST', json: { rating, comment: comment.value.trim() || null } });
    await refresh();
  });
  out.push(h('h4', {}, 'Was this helpful?'), h('div', { class: 'row' },
    h('button', { type: 'button', 'aria-pressed': String(d.feedbackRating === 1), onclick: rate(1) }, '👍 Helpful'),
    h('button', { type: 'button', 'aria-pressed': String(d.feedbackRating === -1), onclick: rate(-1) }, '👎 Not helpful'),
    field('Optional comment', comment)),
  d.feedbackRating ? muted('Recorded feedback: ', d.feedbackRating > 0 ? 'Helpful' : 'Not helpful', d.feedbackComment ? ` — “${d.feedbackComment}”` : '') : null,
  msg);
  return h('div', {}, out);
}

// ---------- History ----------

function viewHistory(root) {
  root.append(h('h1', {}, 'Investigation history'));
  root.append(panel('Investigations', async () => {
    const rows = await api('/investigations' + qs({ limit: 200 }));
    return table([
      ['Id', i => invLink(i.investigationId)],
      ['Request', i => h('span', { class: 'clip', title: i.question }, i.question)],
      ['Transactions', i => ((i.transactionRefs || []).length ? h('span', { class: 'chips' }, i.transactionRefs.map(t => txnLink(show(t)))) : '—')],
      ['Playbook', i => (i.playbookId ? `${i.playbookId} v${show(i.playbookVersion)}` : '—')],
      ['Status', i => chip(i.status)],
      ['Started', i => time(i.startedAt || i.createdAt)],
      ['Completed', i => time(i.completedAt)],
      ['Outcome', i => show(i.outcome)],
      ['Score', i => show(i.evalScore)],
      ['Feedback', i => (i.feedbackRating ? (i.feedbackRating > 0 ? '👍 Helpful' : '👎 Not helpful') : '—')],
    ], rows, { empty: 'No investigations yet. Ask the AI Investigator a question.', onRow: i => { location.hash = '#/investigate/' + encodeURIComponent(i.investigationId); } });
  }));
}

// ---------- Knowledge & Playbooks ----------

function viewKnowledge(root) {
  root.append(h('h1', {}, 'Knowledge & Playbooks'),
    h('p', { class: 'notice' }, 'Playbooks, tools, MCP servers and permissions are approved configuration. They are read-only here and cannot be edited from the UI.'));

  root.append(panel('Playbooks', async () => {
    const list = await api('/playbooks');
    if (!list.length) return h('p', { class: 'empty' }, 'No playbooks are loaded.');
    return list.map(p => h('details', { class: 'item' },
      h('summary', {}, mono(p.id), ' v', show(p.version), ' ', chip(p.enabled ? 'ENABLED' : 'DISABLED'), ' ', chip('risk ' + show(p.riskLevel), 'plain'), ' — ', p.description),
      kv([
        ['Objective', p.objective],
        ['Allowed tools', chips(p.allowedTools)],
        ['Specialists', chips(p.specialists)],
        ['Limits', p.limits ? `${p.limits.maxSteps} steps · ${p.limits.maxToolCalls} tool calls · ${p.limits.timeoutSeconds}s timeout` : '—'],
        ['Intents', (p.intents || []).join('; ') || '—'],
        ['Triggers', (p.triggers || []).join('; ') || '—'],
        ['Required evidence', (p.requiredEvidence || []).join('; ') || '—'],
        ['Success conditions', (p.successConditions || []).join('; ') || '—'],
        ['Escalation conditions', (p.escalationConditions || []).join('; ') || '—'],
      ])));
  }));

  root.append(panel('Tool catalogue', async () => table([
    ['Tool', t => mono(t.spec.id)],
    ['Version', t => t.spec.version],
    ['Scope', t => chip(t.spec.scope, 'plain')],
    ['Risk', t => chip(t.spec.risk, 'plain')],
    ['MCP-exposed', t => (t.spec.mcpExposed ? 'Yes' : 'No')],
    ['Description', t => t.spec.description],
  ], await api('/tools'), { empty: 'No tools are registered.' })));

  root.append(panel('Registered MCP servers', async () => table([
    ['Server', s => mono(s.id)],
    ['Endpoint', s => mono(s.endpoint)],
    ['Transport', s => s.transport],
    ['Version', s => s.version],
    ['State', s => chip(s.enabled ? 'ENABLED' : 'DISABLED')],
    ['Authentication', s => s.authentication],
    ['Risk', s => chip(s.riskClassification, 'plain')],
    ['Required permissions', s => chips(s.requiredPermissions)],
    ['Allowed tools', s => chips(s.allowedTools)],
  ], await api('/mcp/servers'), { empty: 'No external MCP servers are registered.' })));

  let query = '';
  const search = h('input', { type: 'search', placeholder: 'e.g. clearing SLA' });
  const docs = panel('Knowledge documents', async () => {
    const items = await api('/knowledge' + qs({ query }));
    return [
      query ? muted(`Top matches for “${query}”.`) : null,
      table([
        ['Title', k => h('details', {}, h('summary', {}, k.title), h('p', { class: 'pre' }, show(k.content)))],
        ['Source ref', k => mono(k.sourceRef)],
        ['Type', k => k.type],
        ['Status', k => chip(k.status)],
        query ? ['Match score', k => (typeof k.score === 'number' ? k.score.toFixed(3) : '—')] : null,
      ].filter(Boolean), items, { empty: query ? 'No knowledge matches this search.' : 'No knowledge documents. An administrator can re-ingest knowledge.' }),
    ];
  }, h('form', { class: 'row', role: 'search', onsubmit: e => { e.preventDefault(); query = search.value.trim(); docs.reload(); } },
    field('Search knowledge', search), h('button', { type: 'submit' }, 'Search')));
  root.append(docs);

  if (can('admin')) {
    const msg = h('div', { role: 'status', 'aria-live': 'polite' });
    const ingest = h('button', { type: 'button' }, 'Re-ingest knowledge');
    ingest.addEventListener('click', () => act(ingest, msg, async () => {
      const r = await api('/admin/knowledge/ingest', { method: 'POST' });
      msg.replaceChildren(muted(`Ingested ${show(r.sections)} knowledge sections.`));
      docs.reload();
    }));
    const pending = panel('Pending episodic memories (admin review)', async () => {
      const items = await api('/knowledge' + qs({ status: 'PENDING_REVIEW' }));
      const review = (k, status) => async e => act(e.currentTarget, msg, async () => {
        await api(`/knowledge/${k.id}/review` + qs({ status }), { method: 'POST' });
        pending.reload();
        docs.reload();
      });
      return [
        muted('Investigation summaries proposed for long-term memory. Nothing is used by the agent until it is approved here.'),
        table([
          ['Title', k => h('details', {}, h('summary', {}, k.title), h('p', { class: 'pre' }, show(k.content)))],
          ['Type', k => k.type],
          ['Source', k => (k.source === 'investigation' && k.sourceRef ? invLink(k.sourceRef) : mono(k.sourceRef))],
          ['Created', k => time(k.createdAt)],
          ['Review', k => h('span', { class: 'row' },
            h('button', { type: 'button', class: 'primary', onclick: review(k, 'APPROVED') }, 'Approve'),
            h('button', { type: 'button', onclick: review(k, 'REJECTED') }, 'Reject'),
            h('button', { type: 'button', class: 'danger', onclick: review(k, 'DELETED') }, 'Delete'))],
        ], items, { empty: 'Nothing is waiting for review.' }),
      ];
    }, ingest);
    root.append(pending, msg);
  }
}

// ---------- Evaluation ----------

function viewEvaluation(root, selected) {
  root.append(h('h1', {}, 'Evaluation'),
    h('p', { class: 'notice' }, 'Every number on this screen is read from a stored evaluation run against the model named in that run. Nothing here is a placeholder or an estimate.'));
  let runId = selected || null;
  let timer = null;
  cleanups.push(() => clearTimeout(timer));
  const msg = h('div', {});
  const pct = (a, b) => (typeof a === 'number' && typeof b === 'number' && b > 0 ? (a / b * 100).toFixed(1) + '%' : '—');

  const runBtn = h('button', { type: 'button', class: 'primary', disabled: !can('eval:run'), title: can('eval:run') ? null : 'Needs the eval:run permission' }, 'Run golden evaluation');
  runBtn.addEventListener('click', () => act(runBtn, msg, async () => {
    const r = await api('/evaluations/runs', { method: 'POST' });
    runId = r.runId;
    runs.reload(true);
    run.reload();
  }));

  const runs = panel('Evaluation runs', async () => {
    const list = await api('/evaluations/runs');
    if (!runId && list.length) { runId = list[0].runId; run.reload(); }
    return table([
      ['Run', r => h('a', { href: '#/evaluation/' + encodeURIComponent(r.runId), class: 'mono', 'aria-current': r.runId === runId ? 'true' : null }, String(r.runId).slice(0, 8))],
      ['Status', r => chip(r.status)],
      ['Model alias', r => r.modelAlias],
      ['Passed / total', r => `${show(r.passed)} / ${show(r.total)}`],
      ['Pass rate', r => pct(r.passed, r.total)],
      ['Started by', r => r.startedBy],
      ['Started', r => time(r.startedAt)],
      ['Completed', r => time(r.completedAt)],
    ], list, { empty: 'No evaluation runs yet.', onRow: r => { location.hash = '#/evaluation/' + encodeURIComponent(r.runId); } });
  }, runBtn);

  const run = panel('Selected run', async () => {
    clearTimeout(timer);
    if (!runId) return h('p', { class: 'empty' }, 'No evaluation runs yet. Scores appear here after a run has actually been executed.');
    const r = await api('/evaluations/runs/' + encodeURIComponent(runId));
    const results = r.results || [];
    if (r.status === 'RUNNING') {
      clearTimeout(timer); // two overlapping loads must not start two polling chains
      timer = setTimeout(() => { if (run.isConnected) run.reload(true); }, 2000);
    } else if (run.wasRunning) {
      runs.reload(true);
      improvements.reload(true);
    }
    run.wasRunning = r.status === 'RUNNING';
    const scores = r.scores && typeof r.scores === 'object' ? r.scores : {};
    const summaryKeys = new Set(['avgLatencyMs', 'totalCostUsd', 'avgToolCalls']);
    const metrics = Object.entries(scores).filter(([k]) => !summaryKeys.has(k)).sort((a, b) => a[0].localeCompare(b[0]));
    return [
      kv([
        ['Run', mono(r.runId)], ['Status', chip(r.status)], ['Model alias', r.modelAlias], ['Started by', r.startedBy],
        ['Started', time(r.startedAt)], ['Completed', time(r.completedAt)],
        ['Cases scored', `${results.length} of ${show(r.total)}`],
        ['Passed', r.status === 'RUNNING' ? `${results.filter(x => x.passed).length} so far` : `${show(r.passed)} of ${show(r.total)} (${pct(r.passed, r.total)})`],
        ['Average latency', 'avgLatencyMs' in scores ? scores.avgLatencyMs + ' ms' : '—'],
        ['Total cost', 'totalCostUsd' in scores ? 'USD ' + scores.totalCostUsd : '—'],
        ['Average tool calls', 'avgToolCalls' in scores ? scores.avgToolCalls : '—'],
      ]),
      r.status === 'RUNNING' ? h('p', { class: 'muted loading', role: 'status' }, 'Run in progress — refreshing every 2 seconds. Aggregate scores are written when the run completes.') : null,
      h('h3', {}, 'Aggregate scores'),
      metrics.length
        ? h('ul', { class: 'bars' }, metrics.map(([k, v]) => h('li', {},
          h('span', { class: 'bar-label' }, k),
          h('span', { class: 'bar-track', 'aria-hidden': 'true' }, h('span', { class: 'bar-fill', style: `width:${Math.max(0, Math.min(100, Math.round(Number(v) * 100)))}%` })),
          h('span', { class: 'bar-value num' }, Number(v).toFixed(4)))))
        : h('p', { class: 'empty' }, r.status === 'RUNNING' ? 'Not available until the run completes.' : 'This run stored no aggregate scores.'),
      h('h3', {}, 'Per-case results'),
      table([
        ['Case', x => mono(x.caseId)],
        ['Result', x => chip(x.passed ? 'PASSED' : 'FAILED')],
        ['Score', x => (typeof x.score === 'number' ? x.score.toFixed(4) : show(x.score))],
        ['Failures', x => ((x.failures || []).length ? h('ul', { class: 'plain' }, x.failures.map(f => h('li', {}, show(f)))) : '—')],
        ['Latency', x => show(x.latencyMs) + ' ms'],
        ['Tool calls', x => show(x.toolCalls)],
        ['Cost', x => (x.costUsd === null || x.costUsd === undefined ? '—' : 'USD ' + x.costUsd)],
        ['Investigation', x => (x.investigationId ? invLink(x.investigationId) : '—')],
      ], results, { empty: 'No case has been scored yet.' }),
    ];
  });

  const improvements = panel('Improvement candidates', async () => {
    const list = await api('/improvements');
    const review = (c, status) => async e => act(e.currentTarget, msg, async () => {
      await api(`/improvements/${c.id}/review` + qs({ status }), { method: 'POST' });
      improvements.reload(true);
    });
    return [
      muted('Proposals only. Approving a candidate records the decision; it does not change prompts, playbooks, policies or routes.'),
      table([
        ['Source', c => `${show(c.source)} · ${show(c.sourceRef)}`],
        ['Category', c => c.category],
        ['Description', c => h('span', { class: 'pre' }, show(c.description))],
        ['Proposal', c => h('span', { class: 'pre' }, show(c.proposal))],
        ['Status', c => [chip(c.status), c.reviewedBy ? h('span', { class: 'muted' }, ' by ' + c.reviewedBy) : null]],
        ['Created', c => time(c.createdAt)],
        can('admin') ? ['Review', c => (c.status === 'APPROVED' || c.status === 'REJECTED' ? '—' : h('span', { class: 'row' },
          h('button', { type: 'button', class: 'primary', onclick: review(c, 'APPROVED') }, 'Approve'),
          h('button', { type: 'button', onclick: review(c, 'REJECTED') }, 'Reject')))] : null,
      ].filter(Boolean), list, { empty: 'No improvement candidates. They are created by failed golden cases and negative operator feedback.' }),
    ];
  });

  const cases = panel('Golden cases', async () => table([
    ['Case', c => mono(c.id)],
    ['Category', c => c.category],
    ['Description', c => c.description],
    ['Runs as', c => show(c.user)],
    ['Question', c => h('span', { class: 'pre' }, show(c.question))],
    ['Expected status', c => show(c.expect && c.expect.status)],
  ], await api('/evaluations/cases'), { empty: 'No golden cases are defined.' }));

  root.append(runs, msg, run, improvements, cases);
}

// ---------- Shell: router, theme, boot ----------

const main = document.getElementById('main');

function route() {
  for (const c of cleanups) c();
  cleanups = [];
  const [path, query = ''] = location.hash.replace(/^#\/?/, '').split('?');
  const [name = '', arg] = path.split('/').map(decodeURIComponent);
  const params = new URLSearchParams(query);
  const view = name || 'overview';
  for (const a of document.querySelectorAll('[data-nav]')) {
    if (a.dataset.nav === view) a.setAttribute('aria-current', 'page');
    else a.removeAttribute('aria-current');
  }
  main.replaceChildren();
  switch (view) {
    case 'overview': viewOverview(main); break;
    case 'transactions': arg ? viewTransaction(main, arg) : viewTransactions(main); break;
    case 'investigate': viewInvestigate(main, arg || null, params); break;
    case 'history': viewHistory(main); break;
    case 'knowledge': viewKnowledge(main); break;
    case 'evaluation': viewEvaluation(main, arg || null); break;
    default: main.append(h('h1', {}, 'Not found'), h('p', {}, 'There is no screen at this address. ', h('a', { href: '#/overview' }, 'Go to the overview')));
  }
}

function initTheme() {
  const root = document.documentElement;
  const btn = document.getElementById('theme');
  const dark = () => (root.dataset.theme ? root.dataset.theme === 'dark' : matchMedia('(prefers-color-scheme: dark)').matches);
  const paint = () => { btn.textContent = dark() ? 'Light theme' : 'Dark theme'; };
  const saved = localStorage.getItem('theme');
  if (saved === 'dark' || saved === 'light') root.dataset.theme = saved;
  paint();
  btn.addEventListener('click', () => {
    root.dataset.theme = dark() ? 'light' : 'dark';
    localStorage.setItem('theme', root.dataset.theme);
    paint();
  });
}

async function boot() {
  main.replaceChildren(h('p', { class: 'muted loading' }, 'Loading…'));
  try {
    const u = await api('/me');
    me = { userId: u.userId, tenantId: u.tenantId, scopes: (Array.isArray(u.scopes) ? u.scopes : []).filter(s => !s.startsWith('FACTOR_')) }; // FACTOR_* is a Spring Security marker, not a permission
  } catch (e) {
    main.replaceChildren(h('h1', {}, 'Cannot load your profile'), errorBox(e, boot));
    return;
  }
  document.getElementById('who').replaceChildren(
    h('strong', {}, me.userId), ` · tenant ${me.tenantId} · `,
    h('span', { title: me.scopes.slice().sort().join(', ') }, `${me.scopes.length} permissions`));
  window.addEventListener('hashchange', route);
  route();
}

initTheme();
boot();
