/**
 * Fayles — server akun (Google Apps Script + Google Sheets)
 * Dibuat oleh Affandi Ahnaf Bahtiar
 *
 * - Daftar, masuk, lupa sandi (kode dikirim ke email pengguna), sinkron data.
 * - Sandi TIDAK PERNAH disimpan apa adanya: yang disimpan hanya hash + salt.
 * - Setiap pendaftaran baru: pemilik mendapat email berisi lampiran Excel (.xlsx) data pengguna.
 *
 * Cara pasang ada di README.md bagian "Server akun".
 */
const OWNER_EMAIL = 'azzamfandy6@gmail.com';
const APP = 'Fayles';
/** Alamat pengirim email ke pengguna. Aktif otomatis kalau sudah ditambahkan sebagai "Kirim email sebagai" di Gmail pemilik. */
const SENDER_EMAIL = 'faylesmusic@gmail.com';
const USERS_HEADER = ['Tanggal daftar', 'Nama', 'Email', 'Login terakhir', 'Jumlah login', 'Perangkat', 'Foto profil', 'Bio'];
const AUTH_HEADER = ['Email', 'Salt', 'Hash', 'Token', 'Kode reset', 'Kode berlaku sampai', 'Data aplikasi', 'Percobaan gagal'];

function doGet() { return json_({ ok: true, app: 'fayles-akun' }); }

function doPost(e) {
  let res;
  try {
    const body = verify_(JSON.parse(e.postData.contents));
    const lock = LockService.getScriptLock();
    lock.waitLock(20000);
    try { res = handle_(body); } finally { lock.releaseLock(); }
  } catch (err) {
    res = { ok: false, message: String(err && err.message || err) };
  }
  return json_(res);
}

/**
 * Memastikan permintaan benar-benar dari aplikasi Fayles: ditandatangani HMAC-SHA256 dengan
 * APP_SECRET (Project Settings > Script properties) dan cap waktu maksimal 10 menit.
 */
function verify_(env) {
  if (!env || typeof env.p !== 'string') throw new Error('Permintaan tidak valid');
  const secret = PropertiesService.getScriptProperties().getProperty('APP_SECRET');
  if (secret) {
    const ts = Number(env.ts || 0);
    if (Math.abs(Date.now() - ts) > 10 * 60000) throw new Error('Permintaan kedaluwarsa, periksa jam HP');
    const raw = Utilities.computeHmacSha256Signature(ts + '.' + env.p, secret, Utilities.Charset.UTF_8);
    const hex = raw.map(b => ('0' + (b & 0xff).toString(16)).slice(-2)).join('');
    if (hex !== String(env.sig || '')) throw new Error('Permintaan ditolak');
    const cache = CacheService.getScriptCache(), k = 'sig:' + env.sig;
    if (cache.get(k)) throw new Error('Permintaan ganda ditolak');
    cache.put(k, '1', 900);
  }
  return JSON.parse(env.p);
}

/** Batas sederhana: maksimal 40 pendaftaran per jam. */
function rateOk_(name, max) {
  const cache = CacheService.getScriptCache(), k = 'rate:' + name + ':' + new Date().getHours();
  const n = Number(cache.get(k) || 0);
  if (n >= max) return false;
  cache.put(k, String(n + 1), 3600);
  return true;
}

function json_(o) { return ContentService.createTextOutput(JSON.stringify(o)).setMimeType(ContentService.MimeType.JSON); }

function handle_(b) {
  switch (b.action) {
    case 'register': return register_(b);
    case 'login': return login_(b);
    case 'forgot': return forgot_(b);
    case 'reset': return reset_(b);
    case 'me': return me_(b);
    case 'save': return save_(b);
    case 'load': return load_(b);
    case 'logout': return logout_(b);
    case 'profile': return profile_(b);
    case 'room_create': return roomCreate_(b);
    case 'room_set': return roomSet_(b);
    case 'room_get': return roomGet_(b);
    default: return { ok: false, message: 'Aksi tidak dikenal' };
  }
}

// ---------- lembar ----------
function sheet_(name, header) {
  const ss = SpreadsheetApp.getActive();
  let sh = ss.getSheetByName(name);
  if (!sh) {
    sh = ss.insertSheet(name);
    sh.appendRow(header);
    sh.setFrozenRows(1);
    sh.getRange(1, 1, 1, header.length).setFontWeight('bold');
    if (name === 'Auth') sh.hideSheet();
  }
  return sh;
}
const users_ = () => {
  const sh = sheet_('Pengguna', USERS_HEADER);
  if (sh.getRange(1, 7).getValue() === '') sh.getRange(1, 7, 1, 2).setValues([['Foto profil', 'Bio']]).setFontWeight('bold');
  return sh;
};
const userInfo_ = (u, email) => ({ name: u ? u.v[1] : '', email: email, photo: u ? String(u.v[6] || '') : '', bio: u ? String(u.v[7] || '') : '' });
const auth_ = () => sheet_('Auth', AUTH_HEADER);
const norm_ = e => String(e || '').trim().toLowerCase();

function findRow_(sh, col, value) {
  const v = sh.getDataRange().getValues();
  for (let i = 1; i < v.length; i++) if (String(v[i][col]) === value) return { row: i + 1, v: v[i] };
  return null;
}
const findAuth_ = email => findRow_(auth_(), 0, email);
const findUser_ = email => findRow_(users_(), 2, email);

function byToken_(token) {
  if (!token) return null;
  const a = findRow_(auth_(), 3, String(token));
  if (!a) return null;
  const u = findUser_(a.v[0]);
  return { a: a, u: u, email: a.v[0], name: u ? u.v[1] : '' };
}

// ---------- keamanan ----------
function hash_(salt, pass) {
  let h = salt + ':' + pass;
  for (let i = 0; i < 1000; i++) {
    h = Utilities.base64Encode(Utilities.computeDigest(Utilities.DigestAlgorithm.SHA_256, h + salt));
  }
  return h;
}
const token_ = () => Utilities.getUuid() + Utilities.getUuid().replace(/-/g, '');
const validEmail_ = e => /^[^\s@]+@[^\s@]+\.[^\s@]{2,}$/.test(e);
const validPass_ = p => typeof p === 'string' && p.length >= 8 && /[A-Za-z]/.test(p) && /\d/.test(p);

// ---------- aksi ----------
function register_(b) {
  const email = norm_(b.email), name = String(b.name || '').trim().slice(0, 60);
  if (!name) return { ok: false, code: 'NAME', message: 'Nama wajib diisi.' };
  if (!validEmail_(email)) return { ok: false, code: 'EMAIL', message: 'Format email tidak valid.' };
  if (!validPass_(b.password)) return { ok: false, code: 'WEAK', message: 'Sandi minimal 8 karakter dan berisi huruf serta angka.' };
  if (findAuth_(email)) return { ok: false, code: 'EXISTS', message: 'Email ini sudah terdaftar. Silakan masuk.' };
  if (!rateOk_('register', 40)) return { ok: false, code: 'RATE', message: 'Pendaftaran sedang ramai. Coba lagi sebentar lagi.' };
  const salt = Utilities.getUuid(), token = token_(), now = new Date();
  auth_().appendRow([email, salt, hash_(salt, b.password), token, '', '', '', 0]);
  users_().appendRow([now, name, email, now, 1, String(b.device || '').slice(0, 80)]);
  try { notifyOwner_(name, email, now); } catch (e) { console.error(e); }
  try {
    sendMail_({
      to: email, name: APP, subject: 'Selamat datang di Fayles',
      htmlBody: mail_('Halo ' + esc_(name) + '!', 'Akun Fayles-mu sudah aktif. Selamat mendengarkan musik tanpa iklan.')
    });
  } catch (e) { console.error(e); }
  return { ok: true, token: token, user: { name: name, email: email } };
}

function login_(b) {
  const email = norm_(b.email);
  const a = findAuth_(email);
  if (!a) return { ok: false, code: 'NOT_FOUND', message: 'Email ini belum terdaftar.' };
  const fails = Number(a.v[7] || 0);
  if (fails >= 10) return { ok: false, code: 'LOCKED', message: 'Terlalu banyak percobaan. Atur ulang sandi lewat "Lupa sandi".' };
  if (hash_(a.v[1], String(b.password || '')) !== a.v[2]) {
    auth_().getRange(a.row, 8).setValue(fails + 1);
    return { ok: false, code: 'WRONG', message: 'Sandi salah.' };
  }
  let token = a.v[3];
  if (!token) { token = token_(); auth_().getRange(a.row, 4).setValue(token); }
  auth_().getRange(a.row, 8).setValue(0);
  const u = findUser_(email);
  if (u) users_().getRange(u.row, 4, 1, 2).setValues([[new Date(), Number(u.v[4] || 0) + 1]]);
  return { ok: true, token: token, user: userInfo_(u, email) };
}

function forgot_(b) {
  const email = norm_(b.email);
  const a = findAuth_(email);
  if (a && rateOk_('forgot:' + email, 5)) {
    const code = String(Math.floor(100000 + Math.random() * 900000));
    auth_().getRange(a.row, 5, 1, 2).setValues([[code, new Date(Date.now() + 15 * 60000)]]);
    sendMail_({
      to: email, name: APP, subject: 'Kode atur ulang sandi Fayles: ' + code,
      htmlBody: mail_('Kode atur ulang sandi', 'Masukkan kode ini di aplikasi Fayles untuk membuat sandi baru. Berlaku 15 menit.<div style="font-size:34px;font-weight:800;letter-spacing:8px;margin:18px 0">' + code + '</div>Kalau kamu tidak meminta ini, abaikan email ini.')
    });
  }
  // Jawaban sama walau email tidak terdaftar, supaya daftar email tidak bisa ditebak.
  return { ok: true, info: 'sent' };
}

function reset_(b) {
  const email = norm_(b.email);
  const a = findAuth_(email);
  if (!a || !a.v[4] || String(a.v[4]) !== String(b.code || '').trim()) return { ok: false, code: 'CODE', message: 'Kode salah.' };
  if (new Date(a.v[5]).getTime() < Date.now()) return { ok: false, code: 'EXPIRED', message: 'Kode sudah kedaluwarsa. Minta kode baru.' };
  if (!validPass_(b.password)) return { ok: false, code: 'WEAK', message: 'Sandi minimal 8 karakter dan berisi huruf serta angka.' };
  const salt = Utilities.getUuid(), token = token_();
  auth_().getRange(a.row, 2, 1, 7).setValues([[salt, hash_(salt, b.password), token, '', '', a.v[6], 0]]);
  const u = findUser_(email);
  return { ok: true, token: token, user: userInfo_(u, email) };
}

function me_(b) {
  const s = byToken_(b.token);
  return s ? { ok: true, user: userInfo_(s.u, s.email) } : { ok: false, code: 'TOKEN', message: 'Sesi berakhir, silakan masuk lagi.' };
}

function profile_(b) {
  const s = byToken_(b.token);
  if (!s || !s.u) return { ok: false, code: 'TOKEN', message: 'Sesi berakhir, silakan masuk lagi.' };
  const name = String(b.name || '').trim().slice(0, 60);
  if (!name) return { ok: false, message: 'Nama wajib diisi.' };
  const bio = String(b.bio || '').trim().slice(0, 120);
  let photo = s.u.v[6] || '';
  if (b.photo === '') photo = '';
  else if (typeof b.photo === 'string' && b.photo) {
    if (!/^data:image\/(jpeg|png|webp);base64,[A-Za-z0-9+\/=]+$/.test(b.photo) || b.photo.length > 45000) return { ok: false, message: 'Foto tidak valid atau terlalu besar.' };
    photo = b.photo;
  }
  users_().getRange(s.u.row, 2).setValue(name);
  users_().getRange(s.u.row, 7, 1, 2).setValues([[photo, bio]]);
  return { ok: true, user: { name: name, email: s.email, photo: photo, bio: bio } };
}

function save_(b) {
  const s = byToken_(b.token);
  if (!s) return { ok: false, code: 'TOKEN' };
  const data = String(b.data || '');
  if (data.length > 45000) return { ok: false, message: 'Data terlalu besar' };
  auth_().getRange(s.a.row, 7).setValue(data);
  return { ok: true };
}

function load_(b) {
  const s = byToken_(b.token);
  if (!s) return { ok: false, code: 'TOKEN' };
  return { ok: true, data: String(s.a.v[6] || '') };
}

function logout_(b) {
  const s = byToken_(b.token);
  if (s) auth_().getRange(s.a.row, 4).setValue('');
  return { ok: true };
}

// ---------- putar bareng (ruang dengar bersama, disimpan sementara 6 jam) ----------
function roomCreate_(b) {
  const s = byToken_(b.token);
  if (!s) return { ok: false, code: 'TOKEN', message: 'Masuk dulu untuk membuat ruang.' };
  const cache = CacheService.getScriptCache();
  let code;
  for (let i = 0; i < 10; i++) { code = String(Math.floor(100000 + Math.random() * 900000)); if (!cache.get('room:' + code)) break; }
  const key = Utilities.getUuid();
  cache.put('room:' + code, JSON.stringify({ key: key, host: s.name || 'Teman', state: null, at: Date.now() }), 21600);
  return { ok: true, code: code, hostKey: key };
}

function roomSet_(b) {
  const cache = CacheService.getScriptCache(), raw = cache.get('room:' + String(b.code));
  if (!raw) return { ok: false, code: 'ROOM', message: 'Ruang sudah berakhir.' };
  const r = JSON.parse(raw);
  if (r.key !== b.hostKey) return { ok: false, message: 'Bukan pemilik ruang.' };
  const st = b.state || {};
  r.state = { id: String(st.id || '').slice(0, 20), title: String(st.title || '').slice(0, 120), artist: String(st.artist || '').slice(0, 120),
    thumb: String(st.thumb || '').slice(0, 400), dur: Number(st.dur || 0), t: Number(st.t || 0), p: !!st.p, at: Date.now() };
  cache.put('room:' + String(b.code), JSON.stringify(r), 21600);
  return { ok: true };
}

function roomGet_(b) {
  const cache = CacheService.getScriptCache(), raw = cache.get('room:' + String(b.code));
  if (!raw) return { ok: false, code: 'ROOM', message: 'Kode ruang tidak ditemukan atau sudah berakhir.' };
  const r = JSON.parse(raw);
  return { ok: true, host: r.host, state: r.state, now: Date.now() };
}

// ---------- email ----------
function sendMail_(opt) {
  const o = { htmlBody: opt.htmlBody, name: opt.name || APP, replyTo: SENDER_EMAIL };
  if (opt.attachments) o.attachments = opt.attachments;
  try { if (GmailApp.getAliases().indexOf(SENDER_EMAIL) >= 0) o.from = SENDER_EMAIL; } catch (e) { }
  GmailApp.sendEmail(opt.to, opt.subject, 'Buka email ini dengan aplikasi yang mendukung HTML.', o);
}

function esc_(s) { return String(s).replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c])); }

function mail_(title, body) {
  return '<div style="font-family:Arial,sans-serif;background:#0b0b0b;padding:28px"><div style="max-width:460px;margin:auto;background:#fff;border-radius:18px;padding:28px;color:#111">' +
    '<div style="font-size:22px;font-weight:800;letter-spacing:-.5px">Fayles</div>' +
    '<h2 style="margin:18px 0 8px">' + title + '</h2><div style="font-size:15px;line-height:1.55">' + body + '</div>' +
    '<p style="margin-top:26px;font-size:12px;color:#777">Dibuat oleh Affandi Ahnaf Bahtiar</p></div></div>';
}

function usersXlsx_() {
  const vals = users_().getDataRange().getValues();
  const tmp = SpreadsheetApp.create('Fayles - Data Pengguna');
  tmp.getSheets()[0].getRange(1, 1, vals.length, vals[0].length).setValues(vals);
  SpreadsheetApp.flush();
  const blob = UrlFetchApp.fetch('https://docs.google.com/spreadsheets/d/' + tmp.getId() + '/export?format=xlsx', {
    headers: { Authorization: 'Bearer ' + ScriptApp.getOAuthToken() }
  }).getBlob().setName('Fayles-Data-Pengguna.xlsx');
  DriveApp.getFileById(tmp.getId()).setTrashed(true);
  return blob;
}

function notifyOwner_(name, email, when) {
  const total = Math.max(0, users_().getLastRow() - 1);
  sendMail_({
    to: OWNER_EMAIL, name: APP + ' (server akun)',
    subject: 'Pengguna baru Fayles: ' + name + ' (total ' + total + ')',
    htmlBody: mail_('Ada pengguna baru', 'Nama: <b>' + esc_(name) + '</b><br>Email: <b>' + esc_(email) + '</b><br>Waktu: ' + when.toLocaleString('id-ID') +
      '<br><br>Total pengguna: <b>' + total + '</b>.<br>Data lengkap ada di lampiran Excel dan di spreadsheet ini:<br><a href="' + SpreadsheetApp.getActive().getUrl() + '">Buka spreadsheet</a>'),
    attachments: [usersXlsx_()]
  });
}

/** Jalankan manual dari editor untuk mengirim laporan Excel kapan saja. */
function kirimLaporanExcel() {
  sendMail_({
    to: OWNER_EMAIL, name: APP + ' (server akun)', subject: 'Laporan pengguna Fayles',
    htmlBody: mail_('Laporan pengguna', 'Total pengguna: <b>' + Math.max(0, users_().getLastRow() - 1) + '</b>. Data lengkap ada di lampiran.'),
    attachments: [usersXlsx_()]
  });
}

/** Jalankan sekali dari editor untuk membuat lembar dan memberi izin. */
function siapkan() {
  users_(); auth_();
  console.log('Siap. Sekarang Deploy > New deployment > Web app.');
}
