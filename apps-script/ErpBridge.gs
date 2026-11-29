/**
 * Link between this sheet and the AVIP Solar ERP server (erp.avipsolar.in).
 * Paste as a third file in the Apps Script project (auto-deploy sends it with Code.gs).
 * Everything here needs the key in Script property ERP_SYNC_KEY (at least 24 characters);
 * without that property every request is refused, so the file is harmless until the key is added.
 *
 *  erpState   – is the server the master yet, and how far the copy back into this sheet has got
 *  erpDump    – exact copy of every tab, dates kept as dates (dashboard now, the move later)
 *  erpAuth    – passes a login question on to AVIP Auth (the server has no login key of its own)
 *  erpFile    – one file from Drive by id (PDFs, voice notes), for copying to the server
 *  erpCall    – two things that need this Google account: the field documents list and the push to Installation
 *  erpMirror  – after the move: the server's changes written into this sheet, in order, never twice
 *  erpCutover – after the move: phones asking this address are told to open the app again
 */
function erpKey_(d) {
  const want = String(PropertiesService.getScriptProperties().getProperty('ERP_SYNC_KEY') || '');
  const got = String(d.syncKey || '');
  if (want.length < 24 || got.length !== want.length) throw new Error('Not allowed');
  let diff = 0;
  for (let i = 0; i < want.length; i++) diff |= want.charCodeAt(i) ^ got.charCodeAt(i);
  if (diff !== 0) throw new Error('Not allowed');
}

/** True once the ERP server is the master: this address then only serves the server. */
function erpMoved_() {
  return PropertiesService.getScriptProperties().getProperty('ERP_MASTER') === '1';
}

function erpBridge_(d, authApp) {
  erpKey_(d);
  const props = PropertiesService.getScriptProperties();
  const book = SpreadsheetApp.getActiveSpreadsheet();
  if (d.kind === 'erpState') return { master: erpMoved_(), mirrorSeq: Number(props.getProperty('ERP_MIRROR_SEQ') || 0) };
  if (d.kind === 'erpAuth') {
    if (['login', 'setPin', 'verify', 'users'].indexOf(d.authKind) < 0) throw new Error('unknown kind');
    return { auth: authCall_(authApp, d.authKind, d.body || {}) };
  }
  if (d.kind === 'erpFile') {
    const f = DriveApp.getFileById(String(d.id));
    if (f.getSize() > 30 * 1024 * 1024) return { tooLarge: true, name: f.getName(), size: f.getSize() };
    const blob = f.getBlob();
    return { mime: blob.getContentType(), name: f.getName(), size: f.getSize(), data: Utilities.base64Encode(blob.getBytes()) };
  }
  if (d.kind === 'erpCall') {
    if (d.fn === 'listDocs') return { result: listDocs() };
    if (d.fn === 'pushToInstallCheck') { pushToInstallCheck.apply(null, d.args || []); return { result: true }; }
    throw new Error('unknown kind');
  }
  const lock = LockService.getScriptLock();
  lock.waitLock(25000);
  try {
    if (d.kind === 'erpCutover') {
      if (d.on) props.setProperty('ERP_MASTER', '1'); else props.deleteProperty('ERP_MASTER');
      if (d.on && d.resetMirror) props.setProperty('ERP_MIRROR_SEQ', '0');
      return { master: !!d.on };
    }
    if (d.kind === 'erpDump') {
      const only = d.tabs || null; // optional list of tab names
      return { at: Date.now(), sheets: book.getSheets().filter(function (sh) { return !only || only.indexOf(sh.getName()) >= 0; }).map(function (sh) {
        const nr = sh.getLastRow(), nc = sh.getLastColumn();
        const vals = nr && nc ? sh.getRange(1, 1, nr, nc).getValues() : [];
        const out = { name: sh.getName(), rows: vals.map(function (r) { return r.map(function (v) { return v instanceof Date ? { d: v.getTime() } : v; }); }) };
        if (d.display) out.display = nr && nc ? sh.getRange(1, 1, nr, nc).getDisplayValues() : []; // as a person sees the cells (practice run of the move)
        return out;
      }) };
    }
    if (d.kind === 'erpMirror') {
      let last = Number(props.getProperty('ERP_MIRROR_SEQ') || 0), done = 0;
      (d.batches || []).forEach(function (b) {
        if (!(b.seq > last)) return; // sent twice: already written
        (b.ops || []).forEach(function (op) { erpMirrorOp_(book, op); });
        last = b.seq; done++;
        props.setProperty('ERP_MIRROR_SEQ', String(last));
      });
      SpreadsheetApp.flush();
      return { mirrorSeq: last, applied: done };
    }
  } finally {
    lock.releaseLock();
  }
  throw new Error('unknown kind');
}

/** One change from the server: { s: tab, del: row } or { s: tab, set: [[row, col, value], …] }. */
function erpMirrorOp_(book, op) {
  const sh = book.getSheetByName(op.s) || book.insertSheet(op.s);
  if (op.del) { if (op.del <= sh.getMaxRows()) sh.deleteRow(op.del); return; }
  const val = function (v) { return v && typeof v === 'object' && 'd' in v ? new Date(v.d) : v; };
  const cells = (op.set || []).slice().sort(function (a, b) { return a[0] - b[0] || a[1] - b[1]; });
  let i = 0;
  while (i < cells.length) {
    // cells side by side in one row are written together
    let j = i;
    while (j + 1 < cells.length && cells[j + 1][0] === cells[i][0] && cells[j + 1][1] === cells[j][1] + 1) j++;
    const r = cells[i][0], c = cells[i][1], n = j - i + 1;
    if (r > sh.getMaxRows()) sh.insertRowsAfter(sh.getMaxRows(), r - sh.getMaxRows() + 200);
    if (c + n - 1 > sh.getMaxColumns()) sh.insertColumnsAfter(sh.getMaxColumns(), c + n - 1 - sh.getMaxColumns());
    sh.getRange(r, c, 1, n).setValues([cells.slice(i, j + 1).map(function (x) { return val(x[2]); })]);
    i = j + 1;
  }
}
