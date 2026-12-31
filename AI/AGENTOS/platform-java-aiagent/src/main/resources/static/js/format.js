// Pure formatting helpers (no DOM), so they can be checked with plain node.

// Monetary fields keep their exact JSON source text ("1500.00") instead of becoming a JS double.
// Three capital letters covers the currency keys of totalValueByCurrency.
const MONEY_KEY = /^(amount|affectedValue|costUsd|totalCostUsd|[A-Z]{3})$/;

export function parseJson(text) {
  // The third reviver argument (JSON.parse source text access) is missing in older browsers; then the
  // value stays a number and fmtMoney falls back to toFixed(2), which is exact for 2-decimal amounts below 2^53/100.
  return JSON.parse(text, (key, value, ctx) =>
    typeof value === 'number' && ctx && typeof ctx.source === 'string' && MONEY_KEY.test(key) ? ctx.source : value);
}

/** Exactly two decimals and thousands separators, by string manipulation only. */
export function fmtMoney(v) {
  if (v === null || v === undefined || v === '') return '—';
  let s = typeof v === 'number' ? v.toFixed(2) : String(v).trim();
  if (!/^-?\d+(\.\d{1,2})?$/.test(s)) { // exponent form or more than 2 decimals: let the number formatter round it
    const n = Number(s);
    if (!Number.isFinite(n)) return s;
    s = n.toFixed(2);
  }
  const neg = s.startsWith('-');
  const [int, frac = ''] = (neg ? s.slice(1) : s).split('.');
  return (neg ? '-' : '') + int.replace(/\B(?=(\d{3})+(?!\d))/g, ',') + '.' + frac.padEnd(2, '0');
}

export function fmtTime(iso) {
  if (!iso) return '—';
  const d = new Date(iso);
  return Number.isNaN(d.getTime()) ? String(iso) : d.toLocaleString(undefined, { dateStyle: 'medium', timeStyle: 'medium' });
}

export function fmtCount(n) {
  return typeof n === 'number' ? n.toLocaleString('en-US') : n === null || n === undefined ? '—' : String(n);
}

/** Display form of any value that is not known to be plain text. */
export function show(v) {
  if (v === null || v === undefined || v === '') return '—';
  return typeof v === 'object' ? JSON.stringify(v) : String(v);
}
