/**
 * AVIP Quotation Maker – office log for the Sales Head.
 *
 * Receives from every sales executive's phone:
 *   • each submitted site visit (one row per visit, updated when it changes)
 *   • each follow-up call result
 *   • the Quotation PDF, Site Visit Report PDF and voice notes (saved to Google Drive,
 *     linked from the visit row)
 * and keeps a live "Dashboard" tab: visits per executive, today / this month,
 * lead status, follow-ups due and coming up.
 *
 * Setup (one time, from the Sales Head's / office Google account):
 * 1. Create a new Google Sheet, e.g. "AVIP Site Visits Log" (keep it private).
 *    Extensions > Apps Script, paste this file, Save.
 * 2. Run the function "setup" once (Run ▶) and allow the permissions it asks for
 *    (Sheets + Drive). It creates the tabs, the Dashboard and the Drive folder.
 * 3. Deploy > New deployment > type "Web app"
 *      Execute as: Me    Who has access: Anyone
 *    Copy the web app URL (ends in /exec).
 * 4. Paste it in the price sheet's "App Settings" tab, key "visit_log_url".
 *    Phones pick it up on their next launch — no app update needed.
 * When you change this code later: Deploy > Manage deployments > Edit > Version: New version.
 *
 * Login (common to all AVIP Solar apps): mobile + PIN from the AVIP Team Directory,
 * checked by AVIP Auth. AuthClient.gs and ErpBridge.gs must be in this project too,
 * and AUTH_URL and AUTH_KEY added in Project Settings → Script properties.
 * Everyone with a "Sales App Role" in the directory can use the app; role "Manager"
 * also sees every executive's visits (Team Visits screen); role "Founder" sees only the
 * team's work (no visits or leads of their own); role "Franchisee" works like an executive
 * but is seen by the founders only; role "Backend Team" enters leads and reads every
 * customer's quotation details. Every upload carries the
 * phone's login, so the executive's name and mobile always come from the directory.
 *
 * Converted visits with an installation date are also sent to AVIP Solar Installation
 * (INSTALL_CHECK_URL and INSTALL_CHECK_KEY in Script properties; see pushToInstallCheck).
 */
const SHARED_KEY = 'avip-quote-7Qm4'; // must match Remote.kt
const FOLDER_NAME = 'AVIP Site Visits';
// customer identity details: sent only in the team view (managers, founders, backend team), for loan applications
const PRIVATE_COLUMNS = ['PAN', 'Aadhaar (last 4)'];

const VISIT_HEADERS = [
  'Received', 'Visit No', 'Visit Date', 'Sales Executive', 'Exec Mobile', 'Customer', 'WhatsApp',
  'Address', 'District', 'PIN', 'CA No', 'DISCOM', 'Sanctioned Load (kW)', 'Monthly Bill',
  'Funding', 'PAN', 'Aadhaar (last 4)', 'Roof', 'Roof Size', 'Shading', 'Structure', 'Map',
  'System Type', 'System', 'kWp', 'List Price', 'Discount', 'Final Price',
  'Central Subsidy', 'Bihar Subsidy', 'Loan Amount', 'EMI', 'Loan Years',
  'Lead Status', 'Next Follow-up', 'Follow-up Note', 'Calls', 'Last Call',
  'Quotation PDF', 'Site Report PDF', 'Voice Notes', 'Site Notes', 'Photos', 'App Version',
];
// column numbers (1-based) used below and in the Dashboard formulas
const COL = {};
VISIT_HEADERS.forEach((h, i) => COL[h] = i + 1);

const FOLLOW_HEADERS = ['Received', 'Call Time', 'Visit No', 'Sales Executive', 'Customer', 'WhatsApp', 'Result', 'Note', 'Next Follow-up', 'Lead Status'];
const TEAM_HEADERS = ['Updated', 'Name', 'Mobile', 'Employee Code', 'Install ID', 'App Version'];

// Leads: every enquiry before (and after) the site visit
const LEAD_HEADERS = ['Lead ID', 'Created', 'Customer', 'Mobile', 'Area', 'Monthly Bill', 'Source', 'Referred By',
  'Type', 'Finance', 'Notes', 'Stage', 'Lost Reason', 'Executive', 'Exec Mobile', 'Next Action', 'Next Action At',
  'Visit At', 'Visit Address', 'Visit Location', 'Visit No', 'Updated', 'Created By', 'History'];
const STAGES = ['New', 'Called', 'Visit booked', 'Quoted', 'Negotiation', 'Booked', 'Lost'];

// Field route log (founders only in the report). Staff are told in writing that the app
// records location on working days; the report is visible only to the founders (Expense Admin).
const ROUTE_HEADERS = ['Date', 'Executive', 'Exec Mobile', 'First', 'Last', 'Points', 'Count', 'Updated'];
const ROUTE_MAX = 2000; // points kept per person per day
const TZ = 'Asia/Kolkata';

// Calls with the customers of assigned leads, read by the app from the phone's call history (staff and franchisees
// are told in writing; only calls with a lead's number leave the phone). The report is for the founders only.
const CALL_HEADERS = ['Date', 'Executive', 'Exec Mobile', 'Lead ID', 'Customer', 'Customer Mobile', 'Direction', 'Started', 'Duration (s)', 'Received', 'Key'];
const CALL_DIRS = { out: 'Outgoing', in: 'Incoming', missed: 'Missed', rejected: 'Rejected' };

function doPost(e) {
  const lock = LockService.getScriptLock();
  try {
    const d = JSON.parse(e.postData.contents);
    if (d.key !== SHARED_KEY) return reply({ ok: false, error: 'unauthorised' });
    // the ERP server (erp.avipsolar.in) has its own key and is not a phone: see ErpBridge.gs
    if (String(d.kind).indexOf('erp') === 0) return reply(Object.assign({ ok: true }, erpBridge_(d, 'sales')));
    // after the move to the ERP server this sheet is only a copy: phones are sent to the new address
    if (erpMoved_()) return reply({ ok: false, moved: true, error: 'The office server has moved. Close the app and open it again.' });
    // common AVIP login (AVIP Team Directory → AVIP Auth)
    if (d.kind === 'login') return reply(Object.assign({ ok: true }, authLogin_('sales', d)));
    if (d.kind === 'setPin') return reply(Object.assign({ ok: true }, authSetPin_('sales', d)));
    const u = authUser_('sales', d, d.kind === 'me');
    // "me" also carries the visits a founder removed, so each phone drops its own copy of them
    if (d.kind === 'me') return reply({ ok: true, user: u, deletedVisits: deletedVisitNumbers() });
    // the executive is the logged-in person, whatever the phone sent
    d.officer = u.name;
    d.officerMobile = u.mobile;
    d.user = u;
    if (d.kind === 'team') return reply(teamVisits(SpreadsheetApp.getActiveSpreadsheet(), d)); // read only: no lock
    if (d.kind === 'visitFile') return reply(visitFile(SpreadsheetApp.getActiveSpreadsheet(), u, d)); // a quotation or report PDF, read only
    if (d.kind === 'leads') {
      // the settings the founders changed on the web dashboard travel with the leads (the app asks for these often)
      const lb = SpreadsheetApp.getActiveSpreadsheet();
      return reply(Object.assign(leadsFor(lb, u), { settings: appSettings_(lb) }));
    }
    if (d.kind === 'leadCheck') return reply(leadCheck(SpreadsheetApp.getActiveSpreadsheet(), u, d));
    if (d.kind === 'routeReport') return reply(routeReport(SpreadsheetApp.getActiveSpreadsheet(), u, d)); // founders only, read only
    if (d.kind === 'callReport') return reply(callReport(SpreadsheetApp.getActiveSpreadsheet(), u, d)); // founders only, read only
    if (d.kind === 'docs') return reply(listDocs()); // field documents from the shared Drive folder, read only
    if (d.kind === 'receipts') return reply(receiptsFor(SpreadsheetApp.getActiveSpreadsheet(), u)); // cash receipts, read only
    if (d.kind === 'invoices') return reply(invoicesFor(SpreadsheetApp.getActiveSpreadsheet(), u)); // tax invoices, read only
    lock.waitLock(20000);
    const book = SpreadsheetApp.getActiveSpreadsheet();

    if (d.kind === 'visit') saveVisit(book, d);
    else if (d.kind === 'followup') saveFollowUp(book, d);
    else if (d.kind === 'file') saveFile(book, d);
    else if (d.kind === 'officer') saveOfficer(book, d);
    else if (d.kind === 'leadSave') return reply(Object.assign({ ok: true }, saveLead(book, u, d.lead || {})));
    else if (d.kind === 'routePing') return reply(Object.assign({ ok: true }, routePing(book, u, d)));
    else if (d.kind === 'callLog') return reply(Object.assign({ ok: true }, callLog(book, u, d)));
    else if (d.kind === 'receipt') saveReceipt(book, u, d);
    else if (d.kind === 'cibil') saveCibil(book, u, d);
    else if (d.kind === 'invoice') return reply({ ok: true, invoice: saveInvoice(book, u, d) });
    else if (d.kind === 'invoiceCancel') {
      if (!isFounder(u)) throw new Error('Only a founder can cancel a tax invoice.');
      return reply({ ok: true, invoice: cancelInvoice(book, d.number, u.name) });
    }
    else if (d.kind === 'receiptDelete') {
      if (!isFounder(u)) throw new Error('Only a founder can delete a receipt.');
      removeReceipt(book, d.number, u.name);
    }
    else return reply({ ok: false, error: 'unknown kind' });
    return reply({ ok: true });
  } catch (err) {
    return reply({ ok: false, error: String((err && err.message) || err) });
  } finally {
    try { lock.releaseLock(); } catch (_) {}
  }
}

/**
 * Run from the editor after adding AuthClient.gs and AUTH_URL / AUTH_KEY: allows the
 * script to reach the login service and shows how many people can use the app.
 * Safe to run any time (changes nothing in the sheet).
 */
function checkLogin() {
  const p = PropertiesService.getScriptProperties();
  if (!p.getProperty('AUTH_URL') || !p.getProperty('AUTH_KEY')) {
    Logger.log('Add AUTH_URL and AUTH_KEY in Project Settings → Script properties first.');
    return;
  }
  Logger.log('Common login OK: ' + authUsers_('sales').length + ' people can use AVIP Solar Sales.');
}

/** Run once from the editor: creates tabs, Dashboard and the Drive folder. */
function setup() {
  const book = SpreadsheetApp.getActiveSpreadsheet();
  tab(book, 'Site Visits', VISIT_HEADERS);
  tab(book, 'Follow-ups', FOLLOW_HEADERS);
  tab(book, 'Sales Team', TEAM_HEADERS);
  tab(book, 'Leads', LEAD_HEADERS);
  tab(book, 'Routes', ROUTE_HEADERS);
  dashboard(book, true);
  folder();
}

// ---------------------------------------------------------------- visits

function saveVisit(book, d) {
  const sheet = tab(book, 'Site Visits', VISIT_HEADERS);
  const row = sheet.getLastRow() > 1 ? findRow(sheet, d.number) : -1;
  const keep = row > 0 ? sheet.getRange(row, 1, 1, VISIT_HEADERS.length).getValues()[0] : null;
  const loc = clean(d.location);
  const values = [
    new Date(), clean(d.number), isoDate(d.visitDate), clean(d.officer), clean(d.officerMobile),
    clean(d.customer), clean(d.mobile), clean(d.address, 300), clean(d.district), clean(d.pincode),
    clean(d.caNo), clean(d.discom), clean(d.sanctionedLoad), clean(d.monthlyBill),
    clean(d.funding), clean(d.pan), clean(d.aadhaarLast4), clean(d.roof), clean(d.roofSize), clean(d.shading),
    clean(d.structure), loc ? 'https://maps.google.com/?q=' + loc : '',
    clean(d.systemType), clean(d.system), num(d.kwp), num(d.price), num(d.discount), num(d.finalPrice),
    num(d.centralSubsidy), num(d.stateSubsidy), num(d.loanAmount), Math.round(num(d.emi)), num(d.loanYears) || '',
    clean(d.leadStatus) || 'Open', isoDate(d.followUp), clean(d.followUpNote, 300), num(d.calls), clean(d.lastCall, 300),
    keep ? keep[COL['Quotation PDF'] - 1] : '', keep ? keep[COL['Site Report PDF'] - 1] : '',
    keep ? keep[COL['Voice Notes'] - 1] : '',
    clean(d.notes, 500), num(d.photos), clean(d.appVersion),
  ];
  if (row > 0) sheet.getRange(row, 1, 1, values.length).setValues([values]);
  else sheet.appendRow(values);

  // a visit started from a lead moves the lead on: Quoted / Booked (Converted) / Lost
  if (clean(d.leadId)) {
    try { stageFromVisit(book, d); } catch (err) { Logger.log('lead stage: ' + err); }
  }

  // Converted with an installation date → a Draft site in AVIP Solar Install Check
  if (clean(d.leadStatus) === 'Converted') {
    const m = clean(d.notes, 500).match(/Installation wanted: (\d{4}-\d{2}-\d{2})/);
    if (m) pushToInstallCheck(d, m[1], keep ? keep[COL['Site Report PDF'] - 1] : '');
  }
}

/**
 * Sends a converted visit to AVIP Solar Install Check. Needs two Script Properties
 * (Apps Script → Project Settings → Script Properties):
 *   INSTALL_CHECK_URL = the Install Check web app /exec URL
 *   INSTALL_CHECK_KEY = the link key printed by Install Check's "setup"
 * Without them nothing is sent. A failure never stops the visit from being logged.
 */
function pushToInstallCheck(d, installDate, reportPdf) {
  const p = PropertiesService.getScriptProperties();
  const url = p.getProperty('INSTALL_CHECK_URL');
  const key = p.getProperty('INSTALL_CHECK_KEY');
  if (!url || !key) return;
  try {
    UrlFetchApp.fetch(url, {
      method: 'post', contentType: 'text/plain', muteHttpExceptions: true, followRedirects: true,
      payload: JSON.stringify({
        key: 'avip-install-9Kp2', kind: 'salesVisit', linkKey: key,
        visitNo: clean(d.number), salesPerson: clean(d.officer), salesMobile: clean(d.officerMobile),
        customer: clean(d.customer),
        mobile: clean(d.mobile), address: clean(d.address, 300), district: clean(d.district),
        location: clean(d.location), kwp: num(d.kwp), systemType: clean(d.systemType),
        system: clean(d.system), discom: clean(d.discom), caNo: clean(d.caNo),
        visitDate: clean(d.visitDate), installDate: installDate, reportPdf: clean(reportPdf),
      }),
    });
  } catch (err) {
    console.log('Install Check push failed: ' + err);
  }
}

function saveFollowUp(book, d) {
  tab(book, 'Follow-ups', FOLLOW_HEADERS).appendRow([
    new Date(), clean(d.callDate), clean(d.number), clean(d.officer), clean(d.customer), clean(d.mobile),
    clean(d.outcome), clean(d.note, 500), isoDate(d.nextDate), clean(d.leadStatus),
  ]);
}

function saveOfficer(book, d) {
  const sheet = tab(book, 'Sales Team', TEAM_HEADERS);
  const row = [new Date(), clean(d.user.name), clean(d.user.mobile), clean(d.user.id), clean(d.installId), clean(d.appVersion)];
  const last = sheet.getLastRow();
  const ids = last > 1 ? sheet.getRange(2, 5, last - 1, 1).getValues().map(r => String(r[0])) : [];
  const i = ids.indexOf(String(row[4]));
  if (i >= 0) sheet.getRange(i + 2, 1, 1, row.length).setValues([row]);
  else sheet.appendRow(row);
}

// ---------------------------------------------------------------- tax invoices (for the bank, after the project is complete)

const INVOICE_HEADERS = ['Created', 'Invoice No', 'Invoice Date', 'Customer', 'Mobile', 'Address', 'Customer GSTIN', 'System', 'Capacity kW',
  'Total', 'Goods Value', 'Goods GST', 'Service Value', 'Service GST', 'Round Off', 'Visit No', 'Remarks', 'Status', 'Cancelled By', 'Cancelled On',
  'Made By', 'Maker Mobile', 'Maker Role', 'Ref', 'App Version', 'Edited By', 'Edited On', 'Edit Log'];
const INVOICE_ROLES = ['Founder', 'Manager', 'Backend Team'];
const INVOICE_PREFIX = 'AVS';
// Supply of a solar power system with installation: 70% of the value is goods at 5%, 30% is service at 18% (8.9% on the whole).
const INVOICE_TAX = { goodsShare: 0.7, goodsRate: 0.05, serviceRate: 0.18 };
function invoiceSheet(book) {
  const sh = tab(book, 'Tax Invoices', INVOICE_HEADERS);
  // columns added later (Edited By, Edited On, Edit Log) get their headings once
  const h = sh.getRange(1, 1, 1, INVOICE_HEADERS.length).getValues()[0];
  if (clean(h[INVOICE_HEADERS.length - 1]) !== INVOICE_HEADERS[INVOICE_HEADERS.length - 1]) sh.getRange(1, 1, 1, INVOICE_HEADERS.length).setValues([INVOICE_HEADERS]);
  return sh;
}
function IC(h) { return INVOICE_HEADERS.indexOf(h) + 1; }
function r2(x) { return Math.round(x * 100) / 100; }
function ist(d, f) { return Utilities.formatDate(d, 'Asia/Kolkata', f); }

/** The financial year of a date, as in the invoice number: April 2026 to March 2027 is "26-27". */
function fyOf(d) {
  const y = Number(ist(d, 'yyyy')), m = Number(ist(d, 'M'));
  const a = m >= 4 ? y : y - 1;
  return String(a).slice(2) + '-' + String(a + 1).slice(2);
}

/**
 * The amount the customer pays (GST inside it) split into taxable values and tax. The parts add up to the total
 * exactly, to the paisa: the taxable values are moved by a few paise where needed, so no round-off line is printed.
 * Each tax is in two equal halves (CGST and SGST), so the halves printed on the invoice add up too.
 */
function invoiceSplit(total) {
  const t = INVOICE_TAX;
  const P = Math.round(total * 100); // in paise
  const taxable = P / (1 + t.goodsShare * t.goodsRate + (1 - t.goodsShare) * t.serviceRate);
  const g0 = Math.round(taxable * t.goodsShare), s0 = Math.round(taxable * (1 - t.goodsShare));
  const even = function (x) { return 2 * Math.round(x / 2); }; // tax in whole paise that halves evenly
  let best = null;
  for (let dg = -6; dg <= 6; dg++) {
    for (let ds = -6; ds <= 6; ds++) {
      const g = g0 + dg, sv = s0 + ds, gt = even(g * t.goodsRate), st = even(sv * t.serviceRate);
      const off = P - g - gt - sv - st, cost = Math.abs(off) * 1000 + Math.abs(dg) + Math.abs(ds);
      if (!best || cost < best.cost) best = { cost: cost, g: g, gt: gt, sv: sv, st: st, off: off };
    }
  }
  return { goods: best.g / 100, goodsGst: best.gt / 100, service: best.sv / 100, serviceGst: best.st / 100, roundOff: best.off / 100 };
}

/** The project cost as typed: "1,99,000", "₹ 199000", "199000.00" all give 199000 (whole rupees). */
function invoiceTotal_(v) {
  const n = typeof v === 'number' ? v : Number(String(v === undefined || v === null ? '' : v).replace(/[^0-9.]/g, ''));
  return Math.round(n || 0);
}

/**
 * A tax invoice for a completed solar system, made by a founder, a manager or the backend team.
 * The number is given here, one after the other within the financial year (AVS/26-27/001), so it is made only
 * with the office reachable. The same request sent twice (ref) gives the same invoice, never a second one.
 */
function saveInvoice(book, u, d) {
  if (INVOICE_ROLES.indexOf(clean(u.role)) < 0 && !isFounder(u)) throw new Error('Tax invoices are made by a founder, a manager or the backend team.');
  const ref = clean(d.ref, 60);
  if (!/^[0-9A-Za-z-]{8,60}$/.test(ref)) throw new Error('Update the app to make a tax invoice.');
  const name = clean(d.name, 100), address = clean(d.address, 300), system = clean(d.system, 200);
  const total = invoiceTotal_(d.total);
  if (name.length < 2) throw new Error('Customer name is missing.');
  if (address.length < 5) throw new Error('Customer address is missing.');
  if (system.length < 3) throw new Error('The solar system is missing.');
  if (!(total >= 1000 && total <= 100000000)) throw new Error('The project cost is not valid.');
  const gstin = clean(d.gstin, 15).toUpperCase();
  if (gstin && !/^[0-9]{2}[A-Z0-9]{13}$/.test(gstin)) throw new Error('The customer GSTIN is not valid. Leave it blank if the customer has none.');
  const sh = invoiceSheet(book);
  const last = sh.getLastRow();
  const rows = last > 1 ? sh.getRange(2, 1, last - 1, INVOICE_HEADERS.length).getValues() : [];
  const same = rows.filter(function (r) { return clean(r[IC('Ref') - 1]) === ref; })[0];
  if (same) return invoiceOut(same);
  const today = new Date();
  let date = Number(d.date) > 0 ? new Date(Number(d.date)) : today;
  if (ist(date, 'yyyyMMdd') > ist(today, 'yyyyMMdd')) throw new Error('The invoice date cannot be in the future.');
  if (fyOf(date) !== fyOf(today)) throw new Error('The invoice date must be in the current financial year.');
  const head = INVOICE_PREFIX + '/' + fyOf(date) + '/';
  let top = 0;
  rows.forEach(function (r) { const no = clean(r[IC('Invoice No') - 1]); if (no.indexOf(head) === 0) top = Math.max(top, Number(no.slice(head.length)) || 0); });
  const no = head + ('00' + (top + 1)).slice(-Math.max(3, String(top + 1).length));
  const x = invoiceSplit(total);
  const row = [today, no, date, name, "'" + last10(d.mobile), address, gstin, system, Number(d.kw) > 0 ? r2(Number(d.kw)) : '', total,
    x.goods, x.goodsGst, x.service, x.serviceGst, x.roundOff, clean(d.visitNo, 40), clean(d.remarks, 300), 'Issued', '', '',
    u.name, "'" + last10(u.mobile), clean(u.role), ref, clean(d.appVersion, 20), '', '', ''];
  sh.appendRow(row);
  return invoiceOut(row);
}

function invoiceOut(r) {
  const c = function (h) { return r[IC(h) - 1]; };
  return { number: clean(c('Invoice No')), date: ms(c('Invoice Date')) || ms(c('Created')), name: clean(c('Customer')), mobile: last10(c('Mobile')), address: clean(c('Address')),
    gstin: clean(c('Customer GSTIN')), system: clean(c('System')), kw: Number(c('Capacity kW')) || 0, total: Number(c('Total')) || 0,
    goods: Number(c('Goods Value')) || 0, goodsGst: Number(c('Goods GST')) || 0, service: Number(c('Service Value')) || 0, serviceGst: Number(c('Service GST')) || 0,
    roundOff: Number(c('Round Off')) || 0, visitNo: clean(c('Visit No')), remarks: clean(c('Remarks')), cancelled: clean(c('Status')) === 'Cancelled',
    cancelledBy: clean(c('Cancelled By')), editedBy: clean(c('Edited By')), editedOn: ms(c('Edited On')), by: clean(c('Made By')), byMobile: last10(c('Maker Mobile')), byRole: clean(c('Maker Role')), ref: clean(c('Ref')),
    goodsRate: INVOICE_TAX.goodsRate * 100, serviceRate: INVOICE_TAX.serviceRate * 100 };
}

/** A founder gets every tax invoice (cancelled ones too); a manager or the backend team the ones they made. Newest first. */
function invoicesFor(book, u) {
  const sh = invoiceSheet(book);
  const last = sh.getLastRow();
  const rows = last > 1 ? sh.getRange(2, 1, last - 1, INVOICE_HEADERS.length).getValues() : [];
  const all = isFounder(u);
  const list = rows.filter(function (r) { return clean(r[IC('Invoice No') - 1]); }).map(invoiceOut)
    .filter(function (x) { return all || sameMobile(x.byMobile, u.mobile); });
  return { ok: true, invoices: list.slice(-1000).reverse(), all: all };
}

/**
 * Founders only: corrects an invoice that is not cancelled. The number stays; the date stays in the number's
 * financial year. The GST is worked out again from the new cost. What it said before is kept in the Edit Log.
 */
function editInvoice(book, u, number, d) {
  if (!isFounder(u)) throw new Error('Only a founder can edit a tax invoice.');
  const sh = invoiceSheet(book);
  const last = sh.getLastRow();
  const no = clean(number);
  const ids = last > 1 ? sh.getRange(2, IC('Invoice No'), last - 1, 1).getValues().map(function (r) { return clean(r[0]); }) : [];
  const i = ids.indexOf(no);
  if (!no || i < 0) throw new Error('This invoice is not in the list.');
  const rng = sh.getRange(i + 2, 1, 1, INVOICE_HEADERS.length);
  const row = rng.getValues()[0];
  const c = function (h) { return row[IC(h) - 1]; };
  if (clean(c('Status')) === 'Cancelled') throw new Error('A cancelled invoice cannot be edited.');
  const name = clean(d.name, 100), address = clean(d.address, 300), system = clean(d.system, 200);
  const total = invoiceTotal_(d.total);
  if (name.length < 2) throw new Error('Customer name is missing.');
  if (address.length < 5) throw new Error('Customer address is missing.');
  if (system.length < 3) throw new Error('The solar system is missing.');
  if (!(total >= 1000 && total <= 100000000)) throw new Error('The project cost is not valid.');
  const gstin = clean(d.gstin, 15).toUpperCase();
  if (gstin && !/^[0-9]{2}[A-Z0-9]{13}$/.test(gstin)) throw new Error('The customer GSTIN is not valid. Leave it blank if the customer has none.');
  const date = Number(d.date) > 0 ? new Date(Number(d.date)) : new Date(ms(c('Invoice Date')) || Date.now());
  if (ist(date, 'yyyyMMdd') > ist(new Date(), 'yyyyMMdd')) throw new Error('The invoice date cannot be in the future.');
  if (no.split('/')[1] !== fyOf(date)) throw new Error('The date must stay in the financial year of the invoice number (' + no.split('/')[1] + ').');
  const x = invoiceSplit(total);
  const now = {
    'Invoice Date': date, 'Customer': name, 'Mobile': "'" + last10(d.mobile), 'Address': address, 'Customer GSTIN': gstin, 'System': system,
    'Capacity kW': Number(d.kw) > 0 ? r2(Number(d.kw)) : c('Capacity kW'), 'Total': total, 'Goods Value': x.goods, 'Goods GST': x.goodsGst,
    'Service Value': x.service, 'Service GST': x.serviceGst, 'Round Off': x.roundOff, 'Visit No': clean(d.visitNo, 40),
  };
  // what changed, as it was before
  const show = function (h, v) { return h === 'Invoice Date' ? ist(new Date(ms(v) || 0), 'dd-MM-yyyy') : clean(v).replace(/^'/, ''); };
  const before = {};
  ['Invoice Date', 'Customer', 'Mobile', 'Address', 'Customer GSTIN', 'System', 'Capacity kW', 'Total', 'Visit No'].forEach(function (h) {
    if (show(h, c(h)) !== show(h, now[h])) before[h] = show(h, c(h));
  });
  if (!Object.keys(before).length) return invoiceOut(row);
  let log = [];
  try { log = JSON.parse(clean(c('Edit Log')) || '[]'); } catch (e) { log = []; }
  log.push({ at: Date.now(), by: clean(u.name), before: before });
  Object.keys(now).forEach(function (h) { row[IC(h) - 1] = now[h]; });
  row[IC('Edited By') - 1] = clean(u.name);
  row[IC('Edited On') - 1] = new Date();
  row[IC('Edit Log') - 1] = JSON.stringify(log.slice(-20));
  rng.setValues([row]);
  return invoiceOut(row);
}

/** Founders only (checked by the caller). The invoice stays in the list marked Cancelled, and its number is never used again. */
function cancelInvoice(book, number, by) {
  const sh = invoiceSheet(book);
  const last = sh.getLastRow();
  const no = clean(number);
  const ids = last > 1 ? sh.getRange(2, IC('Invoice No'), last - 1, 1).getValues().map(function (r) { return clean(r[0]); }) : [];
  const i = ids.indexOf(no);
  if (!no || i < 0) throw new Error('This invoice is not in the list.');
  if (clean(sh.getRange(i + 2, IC('Status')).getValue()) !== 'Cancelled') {
    sh.getRange(i + 2, IC('Status')).setValue('Cancelled');
    sh.getRange(i + 2, IC('Cancelled By')).setValue(clean(by));
    sh.getRange(i + 2, IC('Cancelled On')).setValue(new Date());
  }
  return invoiceOut(sh.getRange(i + 2, 1, 1, INVOICE_HEADERS.length).getValues()[0]);
}

// ---------------------------------------------------------------- CIBIL check (before a loan application)

const CIBIL_HEADERS = ['Received', 'Visit No', 'Customer', 'Score', 'Default / Write-off', 'Checked On', 'Entered By', 'By Mobile', 'By Role', 'App Version'];

/**
 * The customer reads their own free CIBIL report on their phone; the score they show is noted here.
 * Only the score and a yes/no for default or write-off are kept: never the report or a login.
 * Entered by the visit's own executive, a manager, a founder or the backend team. Each entry is a new
 * line (the latest one counts). Shown only in the team view, not on the web dashboard.
 */
function saveCibil(book, u, d) {
  const no = clean(d.number, 40);
  const sv = tab(book, 'Site Visits', VISIT_HEADERS);
  const row = no && sv.getLastRow() > 1 ? findRow(sv, no) : -1;
  if (row < 0) throw new Error('This visit is not in the office list yet. Try again after it has uploaded.');
  const own = last10(sv.getRange(row, COL['Exec Mobile']).getValue()) === last10(u.mobile);
  if (!own && !isManager(u) && !isBackend(u) && !isFounder(u)) throw new Error('You can enter the CIBIL result only for your own customers.');
  const none = d.noHistory === true || d.noHistory === 'true';
  const score = none ? 'No history' : Math.round(Number(d.score) || 0);
  if (!none && !(score >= 300 && score <= 900)) throw new Error('A CIBIL score is between 300 and 900.');
  const at = Number(d.at) > 0 ? new Date(Number(d.at)) : new Date();
  tab(book, 'Credit Checks', CIBIL_HEADERS).appendRow([new Date(), no, clean(d.customer, 100), score,
    (d.hasDefault === true || d.hasDefault === 'true') ? 'Yes' : 'No', at, u.name, "'" + last10(u.mobile), clean(u.role), clean(d.appVersion, 20)]);
}

/** The latest entry for each visit: { visitNo: { text, score, bad, on } }. */
function latestCibil(book) {
  const sh = book.getSheetByName('Credit Checks');
  const out = {};
  if (!sh || sh.getLastRow() < 2) return out;
  const tz = 'Asia/Kolkata';
  sh.getRange(2, 1, sh.getLastRow() - 1, CIBIL_HEADERS.length).getValues().forEach(function (r) {
    const no = clean(r[1]);
    if (!no) return;
    const on = r[5] instanceof Date ? Utilities.formatDate(r[5], tz, 'dd MMM yyyy') : clean(r[5]);
    const bad = clean(r[4]) === 'Yes';
    out[no] = { score: String(r[3]), bad: bad ? 'Yes' : 'No', on: on, text: String(r[3]) + (bad ? ' · default / write-off' : '') + ' · ' + on + ' · by ' + clean(r[6]) };
  });
  return out;
}

// ---------------------------------------------------------------- team view

/** All visits of the whole team, for Sales App Role "Manager" in the Team Directory. */
function teamVisits(book, d) {
  const founder = isFounder(d.user), back = isBackend(d.user);
  if (!founder && !back && !isManager(d.user)) return { ok: false, error: 'Team view is only for Sales App Role "Manager", "Founder" or "Backend Team". Ask the office.' };

  const sv = tab(book, 'Site Visits', VISIT_HEADERS);
  const last = sv.getLastRow();
  const rows = last > 1 ? sv.getRange(2, 1, last - 1, VISIT_HEADERS.length).getDisplayValues() : [];
  const roles = salesRoles_();
  const credit = latestCibil(book);
  const visits = [];
  rows.filter(r => r[COL['Visit No'] - 1]).slice(-1000).reverse().forEach(r => {
    // franchisees report to the founders: a manager does not see their visits; the backend team sees every customer
    const fr = roles[last10(r[COL['Exec Mobile'] - 1])] === 'Franchisee';
    if (fr && !founder && !back) return;
    const o = {};
    // PAN and the last 4 Aadhaar digits are included: managers, founders and the backend team need them for the loan application
    VISIT_HEADERS.forEach((h, i) => { if (r[i] !== '') o[h] = r[i]; });
    if (fr) o['Team'] = 'Franchisee';
    const cc = credit[String(r[COL['Visit No'] - 1])];
    if (cc) { o['CIBIL'] = cc.text; o['CIBIL Score'] = cc.score; o['CIBIL Default'] = cc.bad; o['CIBIL Checked'] = cc.on; }
    visits.push(o);
  });
  return { ok: true, visits: visits, viewer: founder ? 'Founder' : back ? 'Backend Team' : 'Manager' };
}

/**
 * One visit's Quotation or Site Report PDF, for the people who may see that visit: its own executive,
 * managers (not a franchisee's), founders and the backend team. The phone opens it without a browser login.
 */
function visitFile(book, u, d) {
  const sv = tab(book, 'Site Visits', VISIT_HEADERS);
  const row = findRow(sv, clean(d.number));
  if (row < 0) return { ok: false, error: 'This visit is not in the office records.' };
  const r = sv.getRange(row, 1, 1, VISIT_HEADERS.length).getValues()[0];
  const mob = r[COL['Exec Mobile'] - 1];
  const fr = salesRoles_()[last10(mob)] === 'Franchisee';
  if (!(isFounder(u) || isBackend(u) || sameMobile(mob, u.mobile) || (isManager(u) && !fr))) return { ok: false, error: 'This visit belongs to another team.' };
  const url = clean(r[COL[d.which === 'report' ? 'Site Report PDF' : 'Quotation PDF'] - 1], 400);
  if (!url) return { ok: false, error: 'This PDF has not reached the office yet.' };
  const id = (url.match(/[-\w]{25,}/) || [])[0];
  try {
    const blob = DriveApp.getFileById(id).getBlob();
    return { ok: true, name: blob.getName(), mime: blob.getContentType(), data: Utilities.base64Encode(blob.getBytes()) };
  } catch (err) {
    return { ok: true, url: url }; // an older file that is still in Google Drive: the phone opens the link
  }
}

/** Visit numbers removed by a founder from the ERP dashboard ("Deleted Visits" tab, column C). Newest 500. */
function deletedVisitNumbers() {
  try {
    const sh = SpreadsheetApp.getActiveSpreadsheet().getSheetByName('Deleted Visits');
    const n = sh ? sh.getLastRow() - 1 : 0;
    if (n < 1) return [];
    return sh.getRange(2, 3, n, 1).getValues().map(function (r) { return clean(r[0]); }).filter(String).slice(-500);
  } catch (err) { return []; }
}

function last10(v) { return String(v == null ? '' : v).replace(/\D/g, '').slice(-10); }

// ---------------------------------------------------------------- files

function saveFile(book, d) {
  const name = clean(d.name);
  const sub = subFolder(clean(d.number) + ' - ' + clean(d.customer));
  // a re-created PDF replaces the old one
  const old = sub.getFilesByName(name);
  while (old.hasNext()) old.next().setTrashed(true);
  const file = sub.createFile(Utilities.newBlob(Utilities.base64Decode(d.data), d.mime || 'application/octet-stream', name));

  const sheet = tab(book, 'Site Visits', VISIT_HEADERS);
  const row = findRow(sheet, d.number);
  if (row < 0) return;
  let col;
  if (/^Quotation/i.test(name)) col = COL['Quotation PDF'];
  else if (/^Site-Visit/i.test(name)) col = COL['Site Report PDF'];
  else col = COL['Voice Notes'];
  if (col === COL['Voice Notes']) {
    sheet.getRange(row, col).setValue(sub.getUrl()); // folder holds all notes
  } else {
    sheet.getRange(row, col).setValue(file.getUrl());
  }
  // a converted visit's report reaches Install Check too
  if (col === COL['Site Report PDF']) {
    const r = sheet.getRange(row, 1, 1, VISIT_HEADERS.length).getValues()[0];
    const m = String(r[COL['Site Notes'] - 1]).match(/Installation wanted: (\d{4}-\d{2}-\d{2})/);
    if (String(r[COL['Lead Status'] - 1]) === 'Converted' && m) {
      pushToInstallCheck({
        number: r[COL['Visit No'] - 1], officer: r[COL['Sales Executive'] - 1], officerMobile: r[COL['Exec Mobile'] - 1],
        customer: r[COL['Customer'] - 1],
        mobile: r[COL['WhatsApp'] - 1], address: r[COL['Address'] - 1], district: r[COL['District'] - 1],
        location: String(r[COL['Map'] - 1]).replace('https://maps.google.com/?q=', ''), kwp: r[COL['kWp'] - 1],
        systemType: r[COL['System Type'] - 1], system: r[COL['System'] - 1], discom: r[COL['DISCOM'] - 1],
        caNo: r[COL['CA No'] - 1], visitDate: r[COL['Visit Date'] - 1] instanceof Date
          ? Utilities.formatDate(r[COL['Visit Date'] - 1], 'Asia/Kolkata', 'yyyy-MM-dd') : String(r[COL['Visit Date'] - 1]),
      }, m[1], file.getUrl());
    }
  }
}

function folder() {
  const it = DriveApp.getFoldersByName(FOLDER_NAME);
  return it.hasNext() ? it.next() : DriveApp.createFolder(FOLDER_NAME);
}

function subFolder(name) {
  const parent = folder();
  const it = parent.getFoldersByName(name);
  return it.hasNext() ? it.next() : parent.createFolder(name);
}

// ---------------------------------------------------------------- dashboard

function dashboard(book, rebuild) {
  let sh = book.getSheetByName('Dashboard');
  if (sh && !rebuild) return;
  if (!sh) sh = book.insertSheet('Dashboard', 0);
  sh.clear();
  const L = c => columnLetter(COL[c]);
  const SV = "'Site Visits'!A2:" + columnLetter(VISIT_HEADERS.length);
  const today = '"&TEXT(TODAY(),"yyyy-mm-dd")&"';
  const monthStart = '"&TEXT(EOMONTH(TODAY(),-1)+1,"yyyy-mm-dd")&"';
  const in7 = '"&TEXT(TODAY()+7,"yyyy-mm-dd")&"';
  // Column letters inside QUERY must be the column's position letter (A, B …) of the range.
  const q = c => L(c);

  const blocks = [
    ['A1', 'AVIP Solar — Sales Dashboard (updates live)'],
    ['A3', 'Visits by sales executive — this month'],
    ['A4', '=IFERROR(QUERY(' + SV + ',"select ' + q('Sales Executive') + ', count(' + q('Visit No') + '), sum(' + q('kWp') + '), sum(' + q('Final Price') +
      ') where ' + q('Visit Date') + ' >= date \'' + monthStart + '\' group by ' + q('Sales Executive') +
      ' order by count(' + q('Visit No') + ') desc label ' + q('Sales Executive') + ' \'Executive\', count(' + q('Visit No') + ') \'Visits\', sum(' + q('kWp') +
      ') \'kWp quoted\', sum(' + q('Final Price') + ') \'Value quoted (₹)\'",0),"No visits this month yet")'],
    ['F3', 'Visits today'],
    ['F4', '=IFERROR(QUERY(' + SV + ',"select ' + q('Sales Executive') + ', count(' + q('Visit No') + ') where ' + q('Visit Date') +
      ' = date \'' + today + '\' group by ' + q('Sales Executive') + ' label ' + q('Sales Executive') + ' \'Executive\', count(' + q('Visit No') + ') \'Today\'",0),"None today")'],
    ['I3', 'Lead status by executive (all time)'],
    ['I4', '=IFERROR(QUERY(' + SV + ',"select ' + q('Sales Executive') + ', count(' + q('Visit No') + ') where ' + q('Visit No') +
      ' is not null group by ' + q('Sales Executive') + ' pivot ' + q('Lead Status') + ' label ' + q('Sales Executive') + ' \'Executive\'",0),"")'],
    ['A14', 'Follow-ups DUE (today or overdue)'],
    ['A15', '=IFERROR(QUERY(' + SV + ',"select ' + [q('Next Follow-up'), q('Sales Executive'), q('Customer'), q('WhatsApp'), q('System'), q('Final Price'), q('Follow-up Note'), q('Last Call'), q('Visit No')].join(', ') +
      ' where ' + q('Lead Status') + ' = \'Open\' and ' + q('Next Follow-up') + ' <= date \'' + today + '\' order by ' + q('Next Follow-up') +
      ' label ' + q('Next Follow-up') + ' \'Due\', ' + q('Sales Executive') + ' \'Executive\'",0),"Nothing due 🎉")'],
    ['A40', 'Follow-ups in the next 7 days'],
    ['A41', '=IFERROR(QUERY(' + SV + ',"select ' + [q('Next Follow-up'), q('Sales Executive'), q('Customer'), q('WhatsApp'), q('System'), q('Final Price'), q('Follow-up Note')].join(', ') +
      ' where ' + q('Lead Status') + ' = \'Open\' and ' + q('Next Follow-up') + ' > date \'' + today + '\' and ' + q('Next Follow-up') + ' <= date \'' + in7 + '\' order by ' + q('Next Follow-up') +
      ' label ' + q('Next Follow-up') + ' \'Date\', ' + q('Sales Executive') + ' \'Executive\'",0),"None scheduled")'],
  ];
  blocks.forEach(([cell, v]) => {
    const r = sh.getRange(cell);
    if (String(v).startsWith('=')) r.setFormula(v); else r.setValue(v).setFontWeight('bold').setFontColor('#0E6B3A');
  });
  sh.getRange('A1').setFontSize(16);
  sh.getRange('A15:A39').setNumberFormat('dd-mmm-yyyy');
  sh.getRange('A41:A60').setNumberFormat('dd-mmm-yyyy');
  sh.setFrozenRows(1);
  sh.setColumnWidths(1, 12, 130);
}

// ---------------------------------------------------------------- helpers

function tab(book, name, headers) {
  let sheet = book.getSheetByName(name);
  if (!sheet) {
    sheet = book.insertSheet(name);
    sheet.appendRow(headers);
    sheet.setFrozenRows(1);
    sheet.getRange(1, 1, 1, headers.length).setFontWeight('bold').setBackground('#E8F3EC');
    if (name === 'Site Visits') {
      sheet.getRange('C:C').setNumberFormat('dd-mmm-yyyy');
      sheet.getRange(1, COL['Next Follow-up'], sheet.getMaxRows(), 1).setNumberFormat('dd-mmm-yyyy');
      dashboard(book, false);
    }
  }
  return sheet;
}

function findRow(sheet, number) {
  const last = sheet.getLastRow();
  if (last < 2) return -1;
  const ids = sheet.getRange(2, COL['Visit No'], last - 1, 1).getValues().map(r => String(r[0]));
  const i = ids.indexOf(String(number));
  return i >= 0 ? i + 2 : -1;
}

function isoDate(s) {
  const m = /^(\d{4})-(\d{2})-(\d{2})/.exec(String(s || ''));
  return m ? new Date(Number(m[1]), Number(m[2]) - 1, Number(m[3])) : '';
}

function columnLetter(n) {
  let s = '';
  while (n > 0) { const m = (n - 1) % 26; s = String.fromCharCode(65 + m) + s; n = Math.floor((n - 1) / 26); }
  return s;
}

function num(v) { return Number(v) || 0; }

// Trim, cap length, and stop text being read as a formula.
function clean(value, max) {
  const v = String(value == null ? '' : value).trim().slice(0, max || 150);
  return /^[=+\-@]/.test(v) ? "'" + v : v;
}

function reply(obj) {
  return ContentService.createTextOutput(JSON.stringify(obj))
    .setMimeType(ContentService.MimeType.JSON);
}

// ---------------------------------------------------------------- leads

// Sales App Role "Founder" sees the whole team like a Manager; in the app a Founder has no visits or leads of their own.
function isManager(u) { const r = clean(u && u.role); return r === 'Manager' || r === 'Founder'; }
// "Backend Team": enters leads for the managers and founders to assign (and sees only the leads assigned to it), and reads every customer's quotation
// details for the PM Surya Ghar application and the loan. "Franchisee": works like a Sales Executive but reports
// to the founders only, so managers do not see a franchisee's leads or visits.
function isBackend(u) { return clean(u && u.role) === 'Backend Team'; }
/** Mobile (last 10 digits) → Sales App Role, from the team directory (cached there for a few minutes). */
function salesRoles_() {
  const out = {};
  try { authUsers_('sales').forEach(function (p) { const m = last10(p.mobile); if (m) out[m] = clean(p.role); }); } catch (_) {}
  return out;
}
function isFranchiseMobile(m) { return salesRoles_()[last10(m)] === 'Franchisee'; }
function sameMobile(a, b) { return last10(a) !== '' && last10(a) === last10(b); }

function leadRows(book) {
  const sh = tab(book, 'Leads', LEAD_HEADERS);
  const n = sh.getLastRow() - 1;
  if (n < 1) return { sh: sh, rows: [] };
  const vals = sh.getRange(2, 1, n, LEAD_HEADERS.length).getValues();
  return { sh: sh, rows: vals.map(function (r, i) { return { row: i + 2, v: r }; }).filter(function (x) { return clean(x.v[0]) !== ''; }) };
}

function cell(r, h) { return r[LEAD_HEADERS.indexOf(h)]; }
function ms(v) { return v instanceof Date ? v.getTime() : (Number(v) || 0); }

function leadOut(r) {
  let hist = [];
  try { hist = JSON.parse(clean(cell(r, 'History'), 45000) || '[]'); } catch (_) {}
  const loc = clean(cell(r, 'Visit Location')).replace('https://maps.google.com/?q=', '').split(',');
  return {
    id: clean(cell(r, 'Lead ID')), createdAt: ms(cell(r, 'Created')), name: clean(cell(r, 'Customer')),
    mobile: clean(cell(r, 'Mobile')), area: clean(cell(r, 'Area')), bill: clean(cell(r, 'Monthly Bill')),
    source: clean(cell(r, 'Source')), referredBy: clean(cell(r, 'Referred By')), type: clean(cell(r, 'Type')),
    finance: clean(cell(r, 'Finance')), notes: clean(cell(r, 'Notes'), 1000), stage: clean(cell(r, 'Stage')) || 'New',
    lostReason: clean(cell(r, 'Lost Reason')), exec: clean(cell(r, 'Executive')), execMobile: clean(cell(r, 'Exec Mobile')),
    nextNote: clean(cell(r, 'Next Action')), nextAt: ms(cell(r, 'Next Action At')), visitAt: ms(cell(r, 'Visit At')),
    visitAddress: clean(cell(r, 'Visit Address'), 300), visitLat: Number(loc[0]) || 0, visitLng: Number(loc[1]) || 0,
    visitNumber: clean(cell(r, 'Visit No')), updatedAt: ms(cell(r, 'Updated')), createdBy: clean(cell(r, 'Created By')),
    history: hist,
  };
}

function canSee(u, l) {
  if (isFounder(u)) return true;
  if (isManager(u)) return !isFranchiseMobile(l.execMobile); // a franchisee's leads are for the founders
  if (sameMobile(l.execMobile, u.mobile)) return true;
  // the backend team enters leads for others: it sees a lead only when the lead is assigned to that person
  if (isBackend(u)) return false;
  // what an executive entered: until it is assigned
  return clean(l.createdBy) === clean(u.name) && !l.execMobile;
}

/** The person's leads (managers: everyone's, and the team list for assigning). */
function leadsFor(book, u) {
  const list = leadRows(book).rows.map(function (x) { return leadOut(x.v); }).filter(function (l) { return canSee(u, l); });
  const out = { ok: true, leads: list.slice(-3000), manager: isManager(u) };
  if (isManager(u)) {
    // who a lead can be given to: executives, managers and the backend team (they visit too); franchisees only by a founder
    const founder = isFounder(u);
    try {
      out.team = authUsers_('sales').filter(function (p) {
        const r = clean(p.role);
        return clean(p.name) && r !== 'Founder' && (r !== 'Franchisee' || founder);
      }).map(function (p) { return { name: clean(p.name), mobile: clean(p.mobile), role: clean(p.role) }; });
    } catch (_) { out.team = []; }
  }
  return out;
}

/** Is this mobile number already a lead? (shows whose, so two executives do not chase the same customer) */
function leadCheck(book, u, d) {
  const m = last10(d.mobile);
  if (m.length < 10) return { ok: true, found: null };
  const hit = leadRows(book).rows.map(function (x) { return leadOut(x.v); })
    .filter(function (l) { return last10(l.mobile) === m && l.id !== clean(d.id); })[0];
  return { ok: true, found: hit ? { id: hit.id, name: hit.name, stage: hit.stage, exec: hit.exec || 'Unassigned', mine: canSee(u, hit) } : null };
}

/**
 * Creates or updates one lead (sent from the phone's upload queue, so it may come twice).
 * Executives change only their own leads and cannot hand a lead to someone else;
 * managers can change and assign any lead. History entries are merged by id.
 */
function saveLead(book, u, l) {
  const id = clean(l.id, 40);
  if (!/^LD-[0-9A-Za-z-]+$/.test(id)) throw new Error('Lead id missing. Update the app.');
  const t = leadRows(book);
  const hit = t.rows.filter(function (x) { return clean(x.v[0]) === id; })[0];
  // a lead a founder deleted stays deleted: a phone that still holds a change of it is answered "done" and nothing is saved
  if (!hit && deletedLeadIds_(book).indexOf(id) >= 0) return { lead: Object.assign({}, l, { id: id }), deleted: true };
  const old = hit ? leadOut(hit.v) : null;
  // (the backend team does not see what it entered, but the same entry sent again while it still waits unassigned is accepted)
  const ownEntry = old && isBackend(u) && clean(old.createdBy) === clean(u.name) && !old.execMobile;
  if (old && !canSee(u, old) && !ownEntry) throw new Error('This lead belongs to ' + (old.exec || 'another executive') + '.');
  let exec = clean(l.exec), execMobile = clean(l.execMobile);
  if (isBackend(u)) {
    // the backend team only enters leads: a new one waits for a manager or founder to assign it
    exec = old ? old.exec : ''; execMobile = old ? old.execMobile : '';
  } else if (!isManager(u)) {
    if (old) { exec = old.exec || u.name; execMobile = old.execMobile || u.mobile; }
    else { exec = u.name; execMobile = u.mobile; }
  } else if (execMobile && isFranchiseMobile(execMobile) && !isFounder(u) && !(old && sameMobile(old.execMobile, execMobile))) {
    throw new Error('Only a founder can assign a lead to a franchisee.');
  }
  const stage = STAGES.indexOf(clean(l.stage)) >= 0 ? clean(l.stage) : (old ? old.stage : 'New');
  // history: keep everything already there, add new entries
  const seen = {};
  const hist = [];
  (old ? old.history : []).concat(Array.isArray(l.history) ? l.history : []).forEach(function (e) {
    if (!e || !e.id || seen[e.id]) return;
    seen[e.id] = true;
    hist.push({ id: clean(e.id, 40), at: Number(e.at) || 0, by: clean(e.by, 60), kind: clean(e.kind, 20), text: clean(e.text, 300) });
  });
  hist.sort(function (a, b) { return a.at - b.at; });
  let histText = JSON.stringify(hist);
  while (histText.length > 45000 && hist.length > 1) { hist.shift(); histText = JSON.stringify(hist); }
  const when = function (v) { const n = Number(v) || 0; return n > 0 ? new Date(n) : ''; };
  const row = [
    id, old ? new Date(old.createdAt || Date.now()) : when(l.createdAt) || new Date(), clean(l.name, 100), clean(l.mobile, 20),
    clean(l.area, 120), clean(l.bill, 20), clean(l.source, 40), clean(l.referredBy, 100), clean(l.type, 40), clean(l.finance, 40),
    clean(l.notes, 1000), stage, stage === 'Lost' ? clean(l.lostReason, 120) : '', exec, execMobile ? "'" + execMobile : '',
    clean(l.nextNote, 200), when(l.nextAt), when(l.visitAt), clean(l.visitAddress, 300),
    (Number(l.visitLat) && Number(l.visitLng)) ? 'https://maps.google.com/?q=' + Number(l.visitLat).toFixed(6) + ',' + Number(l.visitLng).toFixed(6) : '',
    clean(l.visitNumber, 40) || (old ? old.visitNumber : ''), new Date(), old ? old.createdBy : u.name, histText,
  ];
  if (clean(l.name).length < 2) throw new Error('Customer name is missing.');
  if (last10(l.mobile).length < 10) throw new Error('Mobile number is missing.');
  if (hit) t.sh.getRange(hit.row, 1, 1, row.length).setValues([row]);
  else t.sh.appendRow(row);
  return { lead: leadOut(row) };
}

const APP_SETTINGS = 'App Settings';
/**
 * The app settings the founders changed on the web dashboard (erp.avipsolar.in, Settings): key → value.
 * A key that is here wins over the price sheet's "App Settings" tab and over the app's own standard value;
 * a key that is not here is left to those.
 */
function appSettings_(book) {
  const out = {};
  try {
    const sh = book.getSheetByName(APP_SETTINGS);
    const n = sh ? sh.getLastRow() - 1 : 0;
    if (n < 1) return out;
    sh.getRange(2, 1, n, 2).getValues().forEach(function (r) {
      const k = String(r[0] == null ? '' : r[0]).trim();
      if (/^[a-z][a-z0-9_]{1,39}$/.test(k)) out[k] = String(r[1] == null ? '' : r[1]).trim().replace(/^'(?=[=+\-@])/, '');
    });
  } catch (err) {}
  return out;
}

/** A founder saves settings on the dashboard: values is key → text ('' is a real value: "nothing"). Returns the keys changed. */
function saveAppSettings_(book, u, values) {
  if (!isFounder(u)) throw new Error('Only a founder can change the settings.');
  const sh = tab(book, APP_SETTINGS, ['Key', 'Value', 'Changed By', 'Changed On']);
  const n = sh.getLastRow() - 1;
  const at = {};
  if (n > 0) sh.getRange(2, 1, n, 2).getValues().forEach(function (r, i) { at[String(r[0]).trim()] = { row: i + 2, v: String(r[1] == null ? '' : r[1]).trim().replace(/^'(?=[=+\-@])/, '') }; });
  const changed = [];
  Object.keys(values || {}).slice(0, 120).forEach(function (k) {
    if (!/^[a-z][a-z0-9_]{1,39}$/.test(k)) return;
    const v = String(values[k] == null ? '' : values[k]).replace(/\s+/g, ' ').trim().slice(0, 600);
    const hit = at[k];
    if (hit && hit.v === v) return;
    const cells = [k, /^[=+\-@]/.test(v) ? "'" + v : v, clean(u.name), new Date()];
    if (hit) sh.getRange(hit.row, 1, 1, 4).setValues([cells]); else sh.appendRow(cells);
    changed.push(k);
  });
  return { changed: changed };
}

const DELETED_LEADS = 'Deleted Leads';
/** Ids of the leads removed by a founder ("Deleted Leads" tab, column D). Newest 2000. */
function deletedLeadIds_(book) {
  try {
    const sh = book.getSheetByName(DELETED_LEADS);
    const n = sh ? sh.getLastRow() - 1 : 0;
    if (n < 1) return [];
    return sh.getRange(2, 4, n, 1).getValues().map(function (r) { return clean(r[0]); }).filter(String).slice(-2000);
  } catch (err) { return []; }
}

/**
 * A founder deletes leads that are not real prospects (wrong number, duplicate, not eligible).
 * Each leaves the list and every phone; a line stays in "Deleted Leads" with who deleted it and why.
 * A lead that has a site visit or quotation is not deleted: it is marked Lost instead, so the visit keeps its lead.
 */
function removeLeads(book, u, ids, reason) {
  if (!isFounder(u)) throw new Error('Only a founder can delete a lead.');
  const want = {};
  (ids || []).slice(0, 500).forEach(function (x) { if (clean(x)) want[clean(x)] = true; });
  const t = leadRows(book);
  const hits = t.rows.filter(function (x) { return want[clean(x.v[0])]; });
  const done = [], kept = [];
  let log = null;
  // from the bottom, so the rows above keep their numbers
  hits.sort(function (a, b) { return b.row - a.row; }).forEach(function (x) {
    const l = leadOut(x.v);
    if (l.visitNumber) { kept.push(l.name + ': has site visit ' + l.visitNumber + ' (mark it Lost instead)'); return; }
    if (!log) log = tab(book, DELETED_LEADS, ['Deleted On', 'Deleted By', 'Reason'].concat(LEAD_HEADERS));
    const row = x.v.slice(0, LEAD_HEADERS.length);
    ['Mobile', 'Exec Mobile'].forEach(function (h) { const i = LEAD_HEADERS.indexOf(h); if (clean(row[i])) row[i] = "'" + clean(row[i]); });
    log.appendRow([new Date(), clean(u.name), clean(reason, 120) || 'Unqualified'].concat(row));
    t.sh.deleteRow(x.row);
    done.push({ id: l.id, name: l.name });
  });
  return { done: done, kept: kept };
}

/** A site visit started from a lead: Quoted when the quotation exists, Booked when Converted, Lost when Lost. */
function stageFromVisit(book, d) {
  const t = leadRows(book);
  const hit = t.rows.filter(function (x) { return clean(x.v[0]) === clean(d.leadId); })[0];
  if (!hit) return;
  const cur = clean(cell(hit.v, 'Stage')) || 'New';
  const st = clean(d.leadStatus);
  let next = cur;
  if (st === 'Converted') next = 'Booked';
  else if (st === 'Lost') next = 'Lost';
  else if (clean(d.system) && STAGES.indexOf(cur) < STAGES.indexOf('Quoted')) next = 'Quoted';
  const c = function (h) { return LEAD_HEADERS.indexOf(h) + 1; };
  if (next !== cur) t.sh.getRange(hit.row, c('Stage')).setValue(next);
  if (clean(d.number)) t.sh.getRange(hit.row, c('Visit No')).setValue(clean(d.number));
  t.sh.getRange(hit.row, c('Updated')).setValue(new Date());
}


// ---------------------------------------------------------------- cash receipts

const RECEIPT_HEADERS = ['Received', 'Receipt No', 'Date', 'Customer', 'Mobile', 'Address', 'Amount', 'Towards', 'Visit No', 'Remarks',
  'Received By', 'Receiver Mobile', 'Receiver Role', 'App Version'];
const RECEIPT_ROLES = ['Franchisee', 'Manager', 'Backend Team', 'Founder'];
function receiptSheet(book) { return tab(book, 'Receipts', RECEIPT_HEADERS); }
function RC(h) { return RECEIPT_HEADERS.indexOf(h) + 1; }

/**
 * A receipt for cash taken from a customer, made by a Franchisee, a Manager, the Backend Team or a Founder.
 * It is written once: the same number sent again (the phone's queue may repeat) changes nothing,
 * and nobody but a founder can remove it.
 */
function saveReceipt(book, u, d) {
  if (RECEIPT_ROLES.indexOf(clean(u.role)) < 0) throw new Error('Cash receipts are made by a Franchisee, a Manager, the Backend Team or a Founder.');
  const no = clean(d.number, 40);
  if (!/^RC-[0-9A-Za-z-]+$/.test(no)) throw new Error('Receipt number missing. Update the app.');
  const amount = Math.round(Number(d.amount) || 0);
  if (clean(d.name).length < 2) throw new Error('Customer name is missing.');
  if (!(amount >= 1 && amount < 200000)) throw new Error('The amount is not valid for a cash receipt.');
  const sh = receiptSheet(book);
  const last = sh.getLastRow();
  if (last > 1 && sh.getRange(2, RC('Receipt No'), last - 1, 1).getValues().some(function (r) { return clean(r[0]) === no; })) return;
  const at = Number(d.at) > 0 ? new Date(Number(d.at)) : new Date();
  sh.appendRow([new Date(), no, at, clean(d.name, 100), "'" + last10(d.mobile), clean(d.address, 300), amount, clean(d.towards, 60), clean(d.visitNo, 40),
    clean(d.remarks, 300), u.name, "'" + last10(u.mobile), clean(u.role), clean(d.appVersion, 20)]);
}

function receiptOut(r) {
  const c = function (h) { return r[RC(h) - 1]; };
  return { number: clean(c('Receipt No')), at: ms(c('Date')) || ms(c('Received')), name: clean(c('Customer')), mobile: clean(c('Mobile')), address: clean(c('Address')),
    amount: Number(c('Amount')) || 0, towards: clean(c('Towards')), visitNo: clean(c('Visit No')), remarks: clean(c('Remarks')),
    by: clean(c('Received By')), byMobile: clean(c('Receiver Mobile')), byRole: clean(c('Receiver Role')) };
}

/** A founder gets every receipt; everyone else the ones they made. Newest first. */
function receiptsFor(book, u) {
  const sh = receiptSheet(book);
  const last = sh.getLastRow();
  const rows = last > 1 ? sh.getRange(2, 1, last - 1, RECEIPT_HEADERS.length).getValues() : [];
  const all = isFounder(u);
  const list = rows.filter(function (r) { return clean(r[RC('Receipt No') - 1]); }).map(receiptOut)
    .filter(function (x) { return all || sameMobile(x.byMobile, u.mobile); });
  return { ok: true, receipts: list.slice(-1000).reverse(), all: all };
}

/** Founders only (checked by the caller). The receipt leaves the list; a line stays in "Deleted Receipts". */
function removeReceipt(book, number, by) {
  const sh = receiptSheet(book);
  const last = sh.getLastRow();
  const no = clean(number);
  const ids = last > 1 ? sh.getRange(2, RC('Receipt No'), last - 1, 1).getValues().map(function (r) { return clean(r[0]); }) : [];
  const i = ids.indexOf(no);
  if (!no || i < 0) throw new Error('This receipt is not there any more.');
  const row = sh.getRange(i + 2, 1, 1, RECEIPT_HEADERS.length).getValues()[0];
  const log = tab(book, 'Deleted Receipts', ['Deleted On', 'Deleted By'].concat(RECEIPT_HEADERS));
  row[RC('Mobile') - 1] = "'" + clean(row[RC('Mobile') - 1]); row[RC('Receiver Mobile') - 1] = "'" + clean(row[RC('Receiver Mobile') - 1]);
  log.appendRow([new Date(), clean(by)].concat(row));
  sh.deleteRow(i + 2);
  return receiptOut(row);
}


// ---------------------------------------------------------------- field route log

/** Only the founders (Admin in the AVIP Team Directory's Expense column) see the route report. */
function isFounder(u) { return !!(u && (clean(u.role) === 'Founder' || (u.roles && clean(u.roles.expense) === 'Admin'))); }

function routeSheet(book) { return tab(book, 'Routes', ROUTE_HEADERS); }
function dayKey(ms) { return Utilities.formatDate(new Date(Number(ms) || Date.now()), TZ, 'yyyy-MM-dd'); }

/**
 * A phone sends a batch of recent location points for its logged-in user. Appended to that
 * person's row for the day. Points are "latE5,lngE5,epochSec" joined by ";".
 */
function routePing(book, u, d) {
  const pts = Array.isArray(d.points) ? d.points : [];
  if (!pts.length) return { added: 0 };
  const sh = routeSheet(book);
  const key = dayKey(pts[0][2] ? pts[0][2] * 1000 : Date.now());
  const mob = last10(u.mobile);
  const n = sh.getLastRow() - 1;
  let row = -1, existing = '';
  if (n > 0) {
    const vals = sh.getRange(2, 1, n, 3).getValues();
    for (let i = 0; i < vals.length; i++) {
      if (Utilities.formatDate(new Date(vals[i][0]), TZ, 'yyyy-MM-dd') === key && last10(vals[i][2]) === mob) { row = i + 2; break; }
    }
  }
  const enc = pts.filter(function (p) { return p && p.length >= 3; })
    .map(function (p) { return Math.round(p[0] * 1e5) + ',' + Math.round(p[1] * 1e5) + ',' + Math.round(p[2]); }).join(';');
  if (row > 0) existing = clean(sh.getRange(row, COLR('Points'), 1, 1).getValue(), 48000);
  let merged = existing ? existing + ';' + enc : enc;
  let arr = merged.split(';');
  if (arr.length > ROUTE_MAX) { arr = arr.slice(arr.length - ROUTE_MAX); merged = arr.join(';'); }
  const first = arr[0] ? Number(arr[0].split(',')[2]) * 1000 : Date.now();
  const last = arr[arr.length - 1] ? Number(arr[arr.length - 1].split(',')[2]) * 1000 : Date.now();
  const values = [dayKey(first), clean(u.name), "'" + last10(u.mobile), new Date(first), new Date(last), merged, arr.length, new Date()];
  if (row > 0) sh.getRange(row, 1, 1, values.length).setValues([values]);
  else sh.appendRow(values);
  return { added: pts.length, total: arr.length };
}

function COLR(h) { return ROUTE_HEADERS.indexOf(h) + 1; }

/** Founders only: route points for a date. One executive (execMobile) or all. */
function routeReport(book, u, d) {
  if (!isFounder(u)) return { ok: false, error: 'Only the founders can open the route report.' };
  const sh = routeSheet(book);
  const n = sh.getLastRow() - 1;
  const want = clean(d.date) || dayKey(Date.now());
  const execWanted = last10(d.execMobile);
  const out = [];
  const execsSeen = {};
  if (n > 0) {
    const vals = sh.getRange(2, 1, n, ROUTE_HEADERS.length).getValues();
    vals.forEach(function (v) {
      const day = Utilities.formatDate(new Date(v[0]), TZ, 'yyyy-MM-dd');
      const mob = last10(v[2]);
      if (day !== want) return;
      execsSeen[mob] = clean(v[1]);
      if (execWanted && mob !== execWanted) return;
      const points = clean(v[5], 48000).split(';').filter(Boolean).map(function (p) {
        const a = p.split(','); return { lat: Number(a[0]) / 1e5, lng: Number(a[1]) / 1e5, t: Number(a[2]) * 1000 };
      });
      out.push({ exec: clean(v[1]), mobile: mob, first: new Date(v[3]).getTime(), last: new Date(v[4]).getTime(), count: Number(v[6]) || points.length, points: points });
    });
  }
  // who has data on this day (for the executive picker), plus everyone active (may have none)
  let people = [];
  try { people = authUsers_('sales').map(function (p) { return { name: clean(p.name), mobile: last10(p.mobile) }; }); } catch (_) {}
  const execs = people.map(function (p) { return { name: p.name, mobile: p.mobile, hasData: !!execsSeen[p.mobile] }; });
  Object.keys(execsSeen).forEach(function (m) { if (!people.some(function (p) { return p.mobile === m; })) execs.push({ name: execsSeen[m], mobile: m, hasData: true }); });
  return { ok: true, date: want, routes: out, execs: execs };
}


// ---------------------------------------------------------------- call tracking (telecalling)

function callSheet(book) { return tab(book, 'Calls', CALL_HEADERS); }
function COLC(h) { return CALL_HEADERS.indexOf(h) + 1; }

/**
 * A phone sends the calls it found in its call history with the numbers of its leads:
 * [{ leadId, mobile, dir: out|in|missed|rejected, at: ms, dur: seconds }]. Each call is kept once.
 */
function callLog(book, u, d) {
  const list = Array.isArray(d.calls) ? d.calls.slice(0, 500) : [];
  if (!list.length) return { added: 0 };
  const me = last10(u.mobile);
  const now = Date.now();
  // the person's leads by id and by number (a call is kept only with a lead's own number)
  const byId = {}, byMobile = {};
  leadRows(book).rows.forEach(function (x) {
    const l = leadOut(x.v);
    byId[l.id] = l;
    const m = last10(l.mobile);
    if (m && (!byMobile[m] || sameMobile(l.execMobile, me))) byMobile[m] = l;
  });
  const sh = callSheet(book);
  const n = sh.getLastRow() - 1;
  const seen = {};
  if (n > 0) {
    const from = Math.max(2, sh.getLastRow() - 5000 + 1);
    sh.getRange(from, COLC('Key'), sh.getLastRow() - from + 1, 1).getValues().forEach(function (r) { seen[clean(r[0])] = true; });
  }
  const rows = [];
  list.forEach(function (c) {
    const dir = CALL_DIRS[clean(c && c.dir)];
    const at = Number(c && c.at) || 0;
    const mob = last10(c && c.mobile);
    if (!dir || mob.length !== 10 || at < now - 40 * 86400000 || at > now + 3600000) return;
    let l = byId[clean(c.leadId, 40)];
    if (!l || last10(l.mobile) !== mob) l = byMobile[mob];
    if (!l) return;
    const dur = Math.max(0, Math.min(36000, Math.round(Number(c.dur) || 0)));
    const key = me + '|' + mob + '|' + Math.round(at / 1000);
    if (seen[key]) return;
    seen[key] = true;
    rows.push([dayKey(at), clean(u.name), "'" + me, l.id, clean(l.name), "'" + mob, dir, new Date(at), dur, new Date(), key]);
  });
  if (rows.length) sh.getRange(sh.getLastRow() + 1, 1, rows.length, CALL_HEADERS.length).setValues(rows);
  return { added: rows.length };
}

/** When the lead was given to its present executive: the last "assign" in its history, else when it was made. */
function assignedAt_(l) {
  let t = 0;
  (l.history || []).forEach(function (h) { if (h && h.kind === 'assign' && Number(h.at) > t) t = Number(h.at); });
  return t || l.createdAt || 0;
}

/**
 * Founders only: the calling report for a period (from..to, yyyy-MM-dd, India time; one executive or all).
 * people: per person counts and talk time; calls: the calls themselves (newest first);
 * pending: open leads whose executive has not yet spoken with the customer since the lead was given.
 */
function callReport(book, u, d) {
  if (!isFounder(u)) return { ok: false, error: 'Only the founders can open the call report.' };
  const today = dayKey(Date.now());
  let from = /^\d{4}-\d{2}-\d{2}$/.test(clean(d.from)) ? clean(d.from) : today;
  let to = /^\d{4}-\d{2}-\d{2}$/.test(clean(d.to)) ? clean(d.to) : from;
  if (to < from) { const t = to; to = from; from = t; }
  const want = last10(d.execMobile);
  const sh = callSheet(book);
  const n = sh.getLastRow() - 1;
  const all = n > 0 ? sh.getRange(2, 1, n, CALL_HEADERS.length).getValues() : [];
  const C = function (h) { return CALL_HEADERS.indexOf(h); };
  const calls = all.map(function (r) {
    return { day: r[C('Date')] instanceof Date ? dayKey(r[C('Date')].getTime()) : clean(r[C('Date')]).slice(0, 10),
      exec: clean(r[C('Executive')]), execMobile: last10(r[C('Exec Mobile')]), leadId: clean(r[C('Lead ID')]),
      customer: clean(r[C('Customer')]), mobile: last10(r[C('Customer Mobile')]), dir: clean(r[C('Direction')]),
      at: ms(r[C('Started')]), dur: Number(r[C('Duration (s)')]) || 0 };
  });
  // spoken with: an outgoing or incoming call that connected
  const spoke = {};
  calls.forEach(function (c) {
    if ((c.dir === 'Outgoing' || c.dir === 'Incoming') && c.dur > 0) {
      const k = c.execMobile + '|' + c.mobile;
      (spoke[k] = spoke[k] || []).push(c.at);
    }
  });
  const dialled = {};
  calls.forEach(function (c) { if (c.dir === 'Outgoing') { const k = c.execMobile + '|' + c.mobile; (dialled[k] = dialled[k] || []).push(c.at); } });
  const inRange = calls.filter(function (c) { return c.day >= from && c.day <= to && (!want || c.execMobile === want); });
  const people = {};
  function person(name, mobile) {
    return people[mobile] = people[mobile] || { name: name, mobile: mobile, dialled: 0, connected: 0, notAnswered: 0, incoming: 0, missed: 0,
      talkSec: 0, customers: 0, firstAt: 0, lastAt: 0, pending: 0, _c: {} };
  }
  inRange.forEach(function (c) {
    const p = person(c.exec, c.execMobile);
    if (c.dir === 'Outgoing') { p.dialled++; if (c.dur > 0) p.connected++; else p.notAnswered++; }
    else if (c.dir === 'Incoming') { if (c.dur > 0) p.incoming++; else p.missed++; }
    else p.missed++;
    p.talkSec += c.dur;
    p._c[c.mobile] = true;
    if (!p.firstAt || c.at < p.firstAt) p.firstAt = c.at;
    if (c.at > p.lastAt) p.lastAt = c.at;
  });
  // open leads not yet spoken with since they were given
  const pending = [];
  const now = Date.now();
  leadRows(book).rows.forEach(function (x) {
    const l = leadOut(x.v);
    const em = last10(l.execMobile), cm = last10(l.mobile);
    if (!em || !cm || l.stage === 'Booked' || l.stage === 'Lost') return;
    if (want && em !== want) return;
    const since = assignedAt_(l);
    const k = em + '|' + cm;
    if ((spoke[k] || []).some(function (t) { return t >= since - 60000; })) return;
    const tries = (dialled[k] || []).filter(function (t) { return t >= since - 60000; });
    pending.push({ id: l.id, name: l.name, mobile: cm, exec: l.exec, execMobile: em, stage: l.stage, assignedAt: since,
      hours: Math.round((now - since) / 3600000), tries: tries.length, lastTry: tries.length ? Math.max.apply(null, tries) : 0 });
    person(l.exec, em).pending++;
  });
  pending.sort(function (a, b) { return a.assignedAt - b.assignedAt; });
  const out = Object.keys(people).map(function (k) {
    const p = people[k]; p.customers = Object.keys(p._c).length; delete p._c; return p;
  }).sort(function (a, b) { return b.talkSec - a.talkSec || b.dialled - a.dialled || b.pending - a.pending; });
  inRange.sort(function (a, b) { return b.at - a.at; });
  return { ok: true, from: from, to: to, people: out, calls: inRange.slice(0, 1000), callCount: inRange.length, pending: pending.slice(0, 500), pendingCount: pending.length };
}


// ---------------------------------------------------------------- field documents

/**
 * Documents for the sales team, read from one shared Google Drive folder set in the script
 * property DOCS_FOLDER (the folder's id). Files sitting directly in the folder show under
 * "General"; each sub-folder becomes a category, so the office just drops files in — no app
 * update, no per-file list. Share the folder "Anyone with the link – Viewer" so staff can open them.
 */
function listDocs() {
  const fid = clean(PropertiesService.getScriptProperties().getProperty('DOCS_FOLDER'));
  if (!fid) return { ok: true, documents: [], note: 'DOCS_FOLDER not set' };
  let root;
  try { root = DriveApp.getFolderById(fid); } catch (e) { return { ok: true, documents: [], note: 'folder not found' }; }
  const out = [];
  const seen = {};
  function ext(name) { const m = name.match(/\.([A-Za-z0-9]{1,5})$/); return m ? m[1].toUpperCase() : ''; }
  function add(folder, category) {
    const it = folder.getFiles();
    let count = 0;
    while (it.hasNext() && count < 300) {
      const f = it.next();
      if (seen[f.getId()]) continue;
      seen[f.getId()] = true;
      count++;
      const name = f.getName();
      out.push({ title: name.replace(/\.[^.]+$/, ''), category: category, link: f.getUrl(), note: ext(name), updated: f.getLastUpdated().getTime() });
    }
  }
  add(root, 'General');
  const subs = root.getFolders();
  let sc = 0;
  while (subs.hasNext() && sc < 60) { const sf = subs.next(); sc++; add(sf, sf.getName()); }
  out.sort(function (a, b) { return (a.category === 'General' ? 0 : 1) - (b.category === 'General' ? 0 : 1) || a.category.localeCompare(b.category) || b.updated - a.updated; });
  return { ok: true, documents: out, count: out.length };
}
