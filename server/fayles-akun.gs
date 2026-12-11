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
const USERS_HEADER = ['Tanggal daftar', 'Nama', 'Email', 'Login terakhir', 'Jumlah login', 'Perangkat', 'Foto profil', 'Bio', 'Lencana', 'Streak', 'Hari terakhir', 'Streak terbaik', 'ID', 'Privat', 'Bagikan putar', 'Diblokir', 'Pengaturan chat'];
const BADGES = ['verified', 'dev', 'vip', 'artist', 'early', 'mod'];
const AUTH_HEADER = ['Email', 'Salt', 'Hash', 'Token', 'Kode reset', 'Kode berlaku sampai', 'Data aplikasi', 'Percobaan gagal'];

function doGet() { return json_({ ok: true, app: 'fayles-akun' }); }

function doPost(e) {
  AU_ = null;
  let res;
  try {
    const body = verify_(JSON.parse(e.postData.contents));
    if (NOLOCK.indexOf(body.action) >= 0) res = handle_(body); // baca/kirim chat tidak perlu antre
    else {
      const lock = LockService.getScriptLock();
      lock.waitLock(20000);
      try { res = handle_(body); } finally { lock.releaseLock(); }
    }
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
  if (env.p.length > 600000) throw new Error('Permintaan terlalu besar');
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

const NOLOCK = ['pl_get', 'hb', 'user_random', 'game_top', 'social', 'user_search', 'user_profile', 'chat_list', 'chat_get', 'chat_send', 'np_set', 'photos', 'notifs', 'inbox', 'chat_react', 'match', 'chat_prefs', 'chat_del'];

function handle_(b) {
  switch (b.action) {
    case 'register': return register_(Object.assign({}, b, { _admin: false }));
    case 'reg_code': return regCode_(b);
    case 'admin_create': return adminCreate_(b);
    case 'login': return login_(b);
    case 'forgot': return forgot_(b);
    case 'reset': return reset_(b);
    case 'me': return me_(b);
    case 'save': return save_(b);
    case 'load': return load_(b);
    case 'logout': return logout_(b);
    case 'profile': return profile_(b);
    case 'pl_share': return plShare_(b);
    case 'pl_get': return plGet_(b);
    case 'admin_users': case 'admin_badge': case 'admin_announce': case 'admin_mail': return admin_(b);
    case 'social': case 'user_search': case 'user_profile': case 'follow': case 'privacy': case 'np_set':
    case 'chat_list': case 'chat_get': case 'chat_send': case 'photos': case 'notifs': case 'friend_req': case 'req_answer': case 'inbox': case 'chat_react': case 'match': case 'chat_prefs': case 'chat_del':
    case 'user_random': case 'game_score': case 'game_top': return social_(b);
    case 'admin_ban': case 'admin_official': case 'admin_feature': case 'admin_live': case 'admin_broadcast': case 'admin_edit': case 'admin_delete': case 'admin_report': case 'admin_push': return admin_(b);
    case 'hb': return hb_(b);
    case 'admin_active': return adminActive_(b);
    case 'room_create': return roomCreate_(b);
    case 'room_msg': return roomMsg_(b);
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
  if (sh.getRange(1, 13).getValue() === '') sh.getRange(1, 7, 1, USERS_HEADER.length - 6).setValues([USERS_HEADER.slice(6)]).setFontWeight('bold');
  return sh;
};
const isOwner_ = email => norm_(email) === norm_(OWNER_EMAIL);
const badgesOf_ = (u, email) => {
  const b = String(u && u.v[8] || '').split(',').map(x => x.trim()).filter(x => BADGES.indexOf(x) >= 0);
  if (isOwner_(email)) ['verified', 'dev'].forEach(x => { if (b.indexOf(x) < 0) b.push(x); });
  return b;
};
const userInfo_ = (u, email) => ({ name: u ? u.v[1] : '', email: email, photo: u ? String(u.v[6] || '') : '', bio: u ? String(u.v[7] || '') : '',
  badges: badgesOf_(u, email), streak: u ? Number(u.v[9] || 0) : 0, best: u ? Number(u.v[11] || 0) : 0, admin: isOwner_(email),
  uid: u ? uidOf_(u) : '', priv: u ? !!u.v[13] : false, shareNp: u ? u.v[14] !== false && u.v[14] !== 'FALSE' : true });
const day_ = d => Utilities.formatDate(d || new Date(), 'Asia/Jakarta', 'yyyyMMdd'); // angka, supaya Sheets tidak mengubahnya jadi tanggal

// Streak: hari berturut-turut membuka Fayles (zona WIB).
function touchStreak_(u) {
  if (!u) return u;
  const today = day_(), last = String(u.v[10] || '');
  if (last === today) return u;
  const y = day_(new Date(Date.now() - 86400000));
  const streak = last === y ? Number(u.v[9] || 0) + 1 : 1, best = Math.max(streak, Number(u.v[11] || 0));
  users_().getRange(u.row, 10, 1, 3).setValues([[streak, today, best]]);
  u.v[9] = streak; u.v[10] = today; u.v[11] = best;
  return u;
}
const announce_ = () => { try { return JSON.parse(PropertiesService.getScriptProperties().getProperty('ANNOUNCE') || 'null'); } catch (e) { return null; } };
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
  const t = String(token);
  const v = auth_().getDataRange().getValues();
  let a = null;
  for (let i = 1; i < v.length; i++) if (String(v[i][3]).split(' ').indexOf(t) >= 0) { a = { row: i + 1, v: v[i] }; break; }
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
const googleMail_ = e => /@(gmail|googlemail)\.com$/.test(e);
// Kode verifikasi pendaftaran: memastikan email benar-benar ada & milik pendaftar.
/* ---------- bagikan playlist antar pengguna ---------- */
function plSheet_() { return sheet_('Playlist Dibagikan', ['Kode', 'ID pemilik', 'Nama', 'Lagu (JSON)', 'Waktu', 'Diimpor']); }
function plShare_(b) {
  const s = byToken_(b.token);
  if (!s) return { ok: false, code: 'AUTH', message: 'Masuk dulu untuk membagikan playlist.' };
  if (!rateOk_('plshare:' + s.email, 20)) return { ok: false, code: 'RATE', message: 'Terlalu sering. Coba lagi nanti.' };
  const name = String(b.name || 'Playlist').trim().slice(0, 80);
  const tr = (Array.isArray(b.tracks) ? b.tracks : []).slice(0, 300).map(t => ({ id: String(t.id || '').slice(0, 20), title: String(t.title || '').slice(0, 150), artist: String(t.artist || '').slice(0, 150), thumb: /^https:\/\//.test(String(t.thumb || '')) ? String(t.thumb).slice(0, 400) : '', dur: Math.max(0, Math.min(36000, Number(t.dur) || 0)) })).filter(t => t.title);
  if (!tr.length) return { ok: false, message: 'Playlist kosong.' };
  const abc = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789';
  let code = ''; for (let i = 0; i < 8; i++) code += abc[Math.floor(Math.random() * abc.length)];
  plSheet_().appendRow([code, uidOf_(findUser_(s.email)), name, JSON.stringify(tr), new Date(), 0]);
  return { ok: true, code: code };
}
function plGet_(b) {
  const code = String(b.code || '').toUpperCase().replace(/[^A-Z0-9]/g, '');
  if (code.length < 6) return { ok: false, message: 'Kode tidak valid.' };
  if (!rateOk_('plget', 300)) return { ok: false, code: 'RATE', message: 'Sedang ramai. Coba lagi.' };
  const v = plSheet_().getDataRange().getValues();
  for (let i = 1; i < v.length; i++) if (String(v[i][0]) === code) {
    let owner = ''; try { const u = allUsers_().find(x => String(x.v[12]) === String(v[i][1])); owner = u ? u.v[1] : ''; } catch (e) { }
    return { ok: true, name: v[i][2], owner: owner, tracks: JSON.parse(v[i][3] || '[]') };
  }
  return { ok: false, message: 'Playlist tidak ditemukan. Periksa kodenya.' };
}

function regCode_(b) {
  const email = norm_(b.email);
  if (!validEmail_(email)) return { ok: false, code: 'EMAIL', message: 'Format email tidak valid.' };
  if (!googleMail_(email)) return { ok: false, code: 'GMAIL', message: 'Gunakan email Google (Gmail) yang aktif.' };
  if (findAuth_(email)) return { ok: false, code: 'EXISTS', message: 'Email ini sudah terdaftar. Silakan masuk.' };
  if (!rateOk_('regcode', 60)) return { ok: false, code: 'RATE', message: 'Sedang ramai. Coba lagi sebentar lagi.' };
  const c = CacheService.getScriptCache(), k = 'rc:' + email;
  if (c.get(k + ':t')) return { ok: true, sent: true, message: 'Kode sudah dikirim. Cek kotak masuk / spam.' };
  const code = String(Math.floor(100000 + Math.random() * 900000));
  c.put(k, code, 900); c.put(k + ':t', '1', 60);
  sendMail_({ to: email, name: APP, subject: 'Kode verifikasi Fayles: ' + code,
    htmlBody: mail_('Kode verifikasimu', 'Masukkan kode ini di aplikasi Fayles untuk membuat akun:<br><br><b style="font-size:28px;letter-spacing:6px">' + code + '</b><br><br>Berlaku 15 menit. Abaikan email ini kalau kamu tidak mendaftar.') });
  return { ok: true, sent: true };
}

function adminCreate_(b) {
  const s = byToken_(b.token);
  if (!s || !isOwner_(s.email)) return { ok: false, code: 'FORBIDDEN', message: 'Khusus pemilik Fayles.' };
  const r = register_({ name: b.name, email: b.email, password: b.password, device: 'Dibuat oleh admin', _admin: true });
  return r.ok ? { ok: true, message: 'Akun ' + norm_(b.email) + ' dibuat.' } : r;
}

function register_(b) {
  const email = norm_(b.email), name = String(b.name || '').trim().slice(0, 60);
  if (!name) return { ok: false, code: 'NAME', message: 'Nama wajib diisi.' };
  if (!validEmail_(email)) return { ok: false, code: 'EMAIL', message: 'Format email tidak valid.' };
  if (!b._admin) {
    if (!googleMail_(email)) return { ok: false, code: 'GMAIL', message: 'Gunakan email Google (Gmail) yang aktif.' };
    const c = CacheService.getScriptCache(), want = c.get('rc:' + email);
    if (!want || String(b.code || '').trim() !== want) return { ok: false, code: 'CODE', message: 'Kode verifikasi salah atau kedaluwarsa.' };
    c.remove('rc:' + email);
  }
  if (!validPass_(b.password)) return { ok: false, code: 'WEAK', message: 'Sandi minimal 8 karakter dan berisi huruf serta angka.' };
  if (findAuth_(email)) return { ok: false, code: 'EXISTS', message: 'Email ini sudah terdaftar. Silakan masuk.' };
  if (!rateOk_('register', 40)) return { ok: false, code: 'RATE', message: 'Pendaftaran sedang ramai. Coba lagi sebentar lagi.' };
  const salt = Utilities.getUuid(), token = token_(), now = new Date();
  auth_().appendRow([email, salt, hash_(salt, b.password), token, '', '', '', 0]);
  users_().appendRow([now, name, email, now, 1, String(b.device || '').slice(0, 80), '', '', '', 1, day_(now), 1, Utilities.getUuid().replace(/-/g, '').slice(0, 10), '', '', '']);
  try {
    const off = PropertiesService.getScriptProperties().getProperty('OFFICIAL'), nu = findUser_(email);
    if (off && nu) follows_().appendRow([uidOf_(nu), off, now]);
  } catch (e) { console.error(e); }
  try { notifyOwner_(name, email, now); } catch (e) { console.error(e); }
  if (!b._admin) try {
    sendMail_({
      to: email, name: APP, subject: 'Selamat datang di Fayles',
      htmlBody: mail_('Halo ' + esc_(name) + '!', 'Akun Fayles-mu sudah aktif. Selamat mendengarkan musik tanpa iklan.')
    });
  } catch (e) { console.error(e); }
  return { ok: true, token: token, user: { name: name, email: email, photo: '', bio: '', badges: isOwner_(email) ? ['verified', 'dev'] : [], streak: 1, best: 1, admin: isOwner_(email) } };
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
  const ub = findUser_(email);
  if (ub && ub.v[15]) return { ok: false, code: 'BANNED', message: 'Akun ini diblokir oleh pengelola Fayles.' };
  // Maks 3 perangkat masuk bersamaan (HP, PC, dll). Perangkat ke-4 menggantikan sesi tertua.
  const token = token_();
  const toks = [token].concat(String(a.v[3] || '').split(' ').filter(Boolean)).slice(0, 3);
  auth_().getRange(a.row, 4).setValue(toks.join(' '));
  auth_().getRange(a.row, 8).setValue(0);
  const u = findUser_(email);
  if (u) users_().getRange(u.row, 4, 1, 2).setValues([[new Date(), Number(u.v[4] || 0) + 1]]);
  touchStreak_(u);
  return { ok: true, token: token, user: userInfo_(u, email), announce: announce_() };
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
  if (!s) return { ok: false, code: 'TOKEN', message: 'Sesi berakhir, silakan masuk lagi.' };
  if (s.u && s.u.v[15]) return { ok: false, code: 'TOKEN', message: 'Akun ini diblokir oleh pengelola Fayles.' };
  touchStreak_(s.u);
  return { ok: true, user: userInfo_(s.u, s.email), announce: announce_() };
}

// ---------- dashboard pemilik ----------
function admin_(b) {
  const s = byToken_(b.token);
  if (!s || !isOwner_(s.email)) return { ok: false, code: 'FORBIDDEN', message: 'Khusus pemilik Fayles.' };
  const sh = users_();
  if (b.action === 'admin_users') {
    const v = sh.getDataRange().getValues().slice(1), today = day_(), week = Date.now() - 7 * 86400000;
    const users = v.filter(r => r[2]).map(r => ({ name: r[1], email: r[2], joined: r[0] ? new Date(r[0]).getTime() : 0, last: r[3] ? new Date(r[3]).getTime() : 0,
      logins: Number(r[4] || 0), device: String(r[5] || ''), hasPhoto: !!r[6], bio: String(r[7] || ''), badges: badgesOf_({ v: r }, r[2]),
      streak: String(r[10] || '') >= day_(new Date(Date.now() - 86400000)) ? Number(r[9] || 0) : 0, best: Number(r[11] || 0),
      priv: !!r[13], banned: !!r[15], uid: String(r[12] || ''),
      followers: 0 }));
    const off = PropertiesService.getScriptProperties().getProperty('OFFICIAL') || '';
    const fvv = SpreadsheetApp.getActive().getSheetByName('Ikuti');
    if (fvv) fvv.getDataRange().getValues().slice(1).forEach(r => { const x = users.find(u => u.uid === String(r[1])); if (x) x.followers++; });
    const feat = (PropertiesService.getScriptProperties().getProperty('FEATURED') || '').split(',');
    users.forEach(u => { u.official = !!off && u.uid === off; u.featured = !!u.uid && feat.indexOf(u.uid) >= 0; });
    const pm = SpreadsheetApp.getActive().getSheetByName('Pesan'), ik = SpreadsheetApp.getActive().getSheetByName('Ikuti');
    return { ok: true, users: users, stats: { total: users.length, today: v.filter(r => String(r[10] || '') === today).length,
      newWeek: users.filter(u => u.joined > week).length, withPhoto: users.filter(u => u.hasPhoto).length,
      messages: pm ? Math.max(0, pm.getLastRow() - 1) : 0, follows: ik ? Math.max(0, ik.getLastRow() - 1) : 0,
      banned: users.filter(u => u.banned).length, priv: users.filter(u => u.priv).length, daily: daily_(users) }, announce: announce_() };
  }
  if (b.action === 'admin_badge') {
    const u = findUser_(norm_(b.email));
    if (!u) return { ok: false, message: 'Pengguna tidak ditemukan.' };
    const list = (Array.isArray(b.badges) ? b.badges : []).filter(x => BADGES.indexOf(x) >= 0);
    sh.getRange(u.row, 9).setValue(list.join(','));
    return { ok: true, badges: badgesOf_({ v: Object.assign([], u.v, { 8: list.join(',') }) }, u.v[2]) };
  }
  if (b.action === 'admin_ban') {
    const u = findUser_(norm_(b.email));
    if (!u) return { ok: false, message: 'Pengguna tidak ditemukan.' };
    if (isOwner_(u.v[2])) return { ok: false, message: 'Akun pemilik tidak bisa diblokir.' };
    sh.getRange(u.row, 16).setValue(b.on ? 'YA' : '');
    if (b.on) { const a = findAuth_(norm_(b.email)); if (a) auth_().getRange(a.row, 4).setValue(''); } // keluarkan dari semua HP
    return { ok: true, banned: !!b.on };
  }
  if (b.action === 'admin_live') {
    // Lagu yang sedang diputar semua pengguna (yang tidak privat), untuk dipantau pemilik.
    const c = CacheService.getScriptCache(), out = [];
    allUsers_().forEach(u => { if (!u.v[12] || u.v[13]) return; const raw = c.get('np:' + u.v[12]); if (!raw) return; const n = JSON.parse(raw); if (Date.now() - n.at < 20 * 60000) out.push({ name: u.v[1], uid: String(u.v[12]), np: n }); });
    out.sort((x, y) => y.np.at - x.np.at);
    const top = {};
    out.forEach(x => { const k = x.np.title + ' — ' + x.np.artist; top[k] = (top[k] || 0) + 1; });
    return { ok: true, live: out, top: Object.keys(top).map(k => ({ song: k, n: top[k] })).sort((a, c2) => c2.n - a.n).slice(0, 10) };
  }
  if (b.action === 'admin_broadcast') {
    // Pesan siaran: dikirim sebagai chat dari akun resmi (atau akun pemilik) ke semua pengguna, tersimpan permanen.
    const text = String(b.text || '').trim().slice(0, 1000);
    if (!text) return { ok: false, message: 'Tulis pesannya dulu.' };
    const off = PropertiesService.getScriptProperties().getProperty('OFFICIAL') || uidOf_(s.u);
    const rows = [], at = Date.now();
    allUsers_().forEach((u, i) => { const id = uidOf_(u); if (id !== off && !u.v[15]) rows.push([pairKey_(off, id), at + i, off, id, 'text', text, '']); });
    if (rows.length) msgs_().getRange(msgs_().getLastRow() + 1, 1, rows.length, 7).setValues(rows);
    return { ok: true, sent: rows.length };
  }
  if (b.action === 'admin_edit') {
    const u = findUser_(norm_(b.email));
    if (!u) return { ok: false, message: 'Pengguna tidak ditemukan.' };
    if (typeof b.name === 'string' && b.name.trim()) sh.getRange(u.row, 2).setValue(b.name.trim().slice(0, 60));
    if (typeof b.bio === 'string') sh.getRange(u.row, 8).setValue(b.bio.trim().slice(0, 120));
    if (b.removePhoto) sh.getRange(u.row, 7).setValue('');
    return { ok: true };
  }
  if (b.action === 'admin_delete') {
    AU_ = null;
    const email = norm_(b.email), u = findUser_(email);
    if (!u) return { ok: false, message: 'Pengguna tidak ditemukan.' };
    if (isOwner_(email)) return { ok: false, message: 'Akun pemilik tidak bisa dihapus.' };
    const id = String(u.v[12] || '');
    const a = findAuth_(email);
    if (a) auth_().deleteRow(a.row);
    sh.deleteRow(u.row);
    if (id) { const f = follows_(), fv = f.getDataRange().getValues(); for (let i = fv.length - 1; i >= 1; i--) if (fv[i][0] === id || fv[i][1] === id) f.deleteRow(i + 1); }
    return { ok: true };
  }
  if (b.action === 'admin_push') {
    // Notifikasi kustom: muncul sebagai notifikasi sistem di HP semua pengguna.
    const title = String(b.title || '').trim().slice(0, 80), body = String(b.body || '').trim().slice(0, 300);
    if (!title || !body) return { ok: false, message: 'Isi judul dan pesan notifikasi.' };
    const props = PropertiesService.getScriptProperties();
    let list = []; try { list = JSON.parse(props.getProperty('NOTICES') || '[]'); } catch (e) { }
    list.push({ id: Utilities.getUuid().slice(0, 8), title: title, body: body, link: /^https:\/\//.test(String(b.link || '')) ? String(b.link).slice(0, 300) : '', at: Date.now() });
    props.setProperty('NOTICES', JSON.stringify(list.slice(-20)));
    return { ok: true };
  }
  if (b.action === 'admin_report') { kirimLaporanExcel(); return { ok: true }; }
  if (b.action === 'admin_feature') {
    // Akun pilihan: dipromosikan di tab Teman semua pengguna supaya mendapat pengikut sungguhan.
    const u = findUser_(norm_(b.email));
    if (!u) return { ok: false, message: 'Pengguna tidak ditemukan.' };
    const props = PropertiesService.getScriptProperties(), id = uidOf_(u);
    let list = (props.getProperty('FEATURED') || '').split(',').filter(Boolean).filter(x => x !== id);
    if (b.on) list.unshift(id);
    props.setProperty('FEATURED', list.slice(0, 12).join(','));
    return { ok: true, featured: !!b.on };
  }
  if (b.action === 'admin_official') {
    // Akun resmi: diikuti otomatis oleh setiap pengguna baru (mereka tetap bisa berhenti mengikuti).
    const props = PropertiesService.getScriptProperties();
    if (!b.email) { props.deleteProperty('OFFICIAL'); return { ok: true, official: '' }; }
    const u = findUser_(norm_(b.email));
    if (!u) return { ok: false, message: 'Pengguna tidak ditemukan.' };
    props.setProperty('OFFICIAL', uidOf_(u));
    return { ok: true, official: norm_(b.email) };
  }
  if (b.action === 'admin_announce') {
    const t = String(b.text || '').trim().slice(0, 300);
    const props = PropertiesService.getScriptProperties();
    if (!t) { props.deleteProperty('ANNOUNCE'); return { ok: true, announce: null }; }
    const a = { text: t, at: Date.now(), link: /^https:\/\//.test(String(b.link || '')) ? String(b.link).slice(0, 300) : '' };
    props.setProperty('ANNOUNCE', JSON.stringify(a));
    return { ok: true, announce: a };
  }
  if (b.action === 'admin_mail') {
    // Kirim email ke satu pengguna (mis. ucapan terima kasih / info akun).
    const to = norm_(b.email), subj = String(b.subject || '').trim().slice(0, 120), body = String(b.body || '').trim().slice(0, 3000);
    if (!findUser_(to) || !subj || !body) return { ok: false, message: 'Isi penerima, judul, dan pesan.' };
    if (!rateOk_('adminmail', 50)) return { ok: false, message: 'Batas kirim email tercapai, coba lagi nanti.' };
    sendMail_({ to: to, name: APP, subject: subj, htmlBody: mail_(esc_(subj), esc_(body).replace(/\n/g, '<br>')) });
    return { ok: true };
  }
  return { ok: false, message: 'Aksi tidak dikenal' };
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
  s.u.v[1] = name; s.u.v[6] = photo; s.u.v[7] = bio;
  return { ok: true, user: userInfo_(s.u, s.email) };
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
  if (s) auth_().getRange(s.a.row, 4).setValue(String(s.a.v[3] || '').split(' ').filter(x => x && x !== String(b.token)).join(' '));
  return { ok: true };
}

// ---------- putar bareng (ruang dengar bersama, disimpan sementara 6 jam) ----------
// ---------- sosial: ikuti, sedang diputar, chat ----------
const FOLLOW_HEADER = ['Pengikut (ID)', 'Diikuti (ID)', 'Sejak'];
const MSG_HEADER = ['Kunci', 'Waktu', 'Dari (ID)', 'Ke (ID)', 'Jenis', 'Isi', 'Dibaca', 'Balasan', 'Reaksi'];
const follows_ = () => sheet_('Ikuti', FOLLOW_HEADER);
const REQ_HEADER = ['Dari (ID)', 'Ke (ID)', 'Jenis', 'Waktu', 'Status'];
const NOTIF_HEADER = ['Untuk (ID)', 'Waktu', 'Jenis', 'Dari (ID)', 'Info', 'Dibaca'];
const reqs_ = () => sheet_('Permintaan', REQ_HEADER);
const notifs_ = () => sheet_('Notif', NOTIF_HEADER);
function notify_(to, kind, from, info) { try { notifs_().appendRow([to, Date.now(), kind, from, info || '', '']); } catch (e) { console.error(e); } }
function pendingReq_(from, to, kind) {
  const v = reqs_().getDataRange().getValues();
  for (let i = 1; i < v.length; i++) if (v[i][0] === from && v[i][1] === to && v[i][2] === kind && v[i][4] === 'menunggu') return i + 1;
  return -1;
}
function addFollow_(a, b) {
  const sh = follows_(), v = sh.getDataRange().getValues();
  for (let i = 1; i < v.length; i++) if (v[i][0] === a && v[i][1] === b) return false;
  sh.appendRow([a, b, new Date()]);
  return true;
}
const msgs_ = () => { const sh = sheet_('Pesan', MSG_HEADER); if (sh.getRange(1, 8).getValue() === '') sh.getRange(1, 8, 1, 2).setValues([['Balasan', 'Reaksi']]).setFontWeight('bold'); return sh; };

// ID publik acak per pengguna (email tidak pernah dibagikan ke pengguna lain).
/* ---------- Pengguna aktif (login & tamu) ---------- */
// Aplikasi mengirim sinyal "hb" tiap ±4 menit selama dibuka. Isinya hanya ID acak perangkat
// (bukan data pribadi), jenis perangkat, versi, dan token jika sedang masuk.
const HB_SHARDS = 16, HB_WIN = 5 * 60000;
function hbShard_(dev) { let h = 0; for (let i = 0; i < dev.length; i++) h = (h * 31 + dev.charCodeAt(i)) | 0; return Math.abs(h) % HB_SHARDS; }
function hb_(b) {
  const dev = String(b.dev || '').replace(/[^\w-]/g, '').slice(0, 40);
  if (dev.length < 8) return { ok: false };
  const c = CacheService.getScriptCache(), now = Date.now(), plat = b.plat === 'pc' ? 'pc' : 'android';
  let uid = '';
  if (b.token) {
    const tk = 'tk:' + Utilities.base64EncodeWebSafe(Utilities.computeDigest(Utilities.DigestAlgorithm.SHA_256, String(b.token))).slice(0, 32);
    uid = c.get(tk);
    if (uid === null) { const ss = byToken_(b.token); uid = ss && ss.u ? uidOf_(ss.u) : ''; c.put(tk, uid, 21600); }
  }
  const bucket = Math.floor(now / HB_WIN), k = 'on:' + bucket + ':' + hbShard_(dev);
  const m = JSON.parse(c.get(k) || '{}');
  m[dev] = { u: uid, p: plat, v: String(b.ver || '').slice(0, 12), at: now };
  c.put(k, JSON.stringify(m), 900);
  // aktif harian: dicatat sekali per perangkat (per 6 jam) di lembar "Aktif"
  const day = day_(), sk = 'seen:' + day + ':' + dev + ':' + (uid ? 1 : 0);
  if (!c.get(sk)) { c.put(sk, '1', 21600); sheet_('Aktif', ['Hari', 'Perangkat', 'ID pengguna', 'Jenis', 'Waktu']).appendRow([day, dev, uid, plat, new Date()]); }
  return { ok: true };
}
function adminActive_(b) {
  const s = byToken_(b.token);
  if (!s || !isOwner_(s.email)) return { ok: false, code: 'FORBIDDEN', message: 'Khusus pemilik Fayles.' };
  const c = CacheService.getScriptCache(), now = Date.now(), bk = Math.floor(now / HB_WIN), keys = [];
  for (let i = 0; i < HB_SHARDS; i++) { keys.push('on:' + bk + ':' + i); keys.push('on:' + (bk - 1) + ':' + i); }
  const all = c.getAll(keys), devs = {};
  Object.keys(all).forEach(k => { const m = JSON.parse(all[k] || '{}'); Object.keys(m).forEach(d => { if (now - m[d].at < 2 * HB_WIN && (!devs[d] || devs[d].at < m[d].at)) devs[d] = m[d]; }); });
  const names = {}; allUsers_().forEach(u => { names[uidOf_(u)] = u.v[1]; });
  const online = Object.keys(devs).map(d => devs[d]), users = {};
  online.forEach(o => { if (o.u) users[o.u] = { uid: o.u, name: names[o.u] || 'Pengguna', p: o.p, at: Math.max(o.at, (users[o.u] || {}).at || 0) }; });
  const now_ = { total: online.length, login: online.filter(o => o.u).length, guest: online.filter(o => !o.u).length,
    android: online.filter(o => o.p === 'android').length, pc: online.filter(o => o.p === 'pc').length,
    users: Object.keys(users).map(k => users[k]).sort((a, c2) => c2.at - a.at).slice(0, 50) };
  // 7 hari terakhir (perangkat unik per hari)
  const sh = sheet_('Aktif', ['Hari', 'Perangkat', 'ID pengguna', 'Jenis', 'Waktu']), v = sh.getDataRange().getValues().slice(1);
  const days = []; for (let i = 6; i >= 0; i--) days.push(day_(new Date(now - i * 86400000)));
  const per = {}; days.forEach(d => per[d] = { day: d, login: {}, guest: {}, users: {} });
  v.forEach(r => { const d = String(r[0]), p = per[d]; if (!p) return; if (r[2]) { p.login[r[1]] = 1; p.users[r[2]] = 1; } else p.guest[r[1]] = 1; });
  const week = days.map(d => { const p = per[d], lg = Object.keys(p.login); return { day: d, users: Object.keys(p.users).length, guest: Object.keys(p.guest).filter(x => lg.indexOf(x) < 0).length }; });
  // bersihkan catatan lebih dari 30 hari
  const old = day_(new Date(now - 30 * 86400000)); let cut = 0; while (cut < v.length && String(v[cut][0]) < old) cut++;
  if (cut > 0) sh.deleteRows(2, cut);
  return { ok: true, now: now_, week };
}

function uidOf_(u) {
  let id = String(u.v[12] || '');
  if (!id) {
    id = Utilities.getUuid().replace(/-/g, '').slice(0, 10);
    users_().getRange(u.row, 13).setValue(id);
    u.v[12] = id;
  }
  return id;
}
function cprefs_(u) { try { const p = JSON.parse(u.v[16] || '{}'); p.pin = p.pin || []; p.arch = p.arch || []; p.clr = p.clr || {}; return p; } catch (e) { return { pin: [], arch: [], clr: {} }; } }
const pairKey_ = (a, b) => (a < b ? a + '_' + b : b + '_' + a);
const pv_ = p => (p ? String(p.length) + String(p).slice(-6) : '');

let AU_ = null; // dibaca sekali per permintaan supaya server lebih ringan
function allUsers_() {
  if (AU_) return AU_;
  const v = users_().getDataRange().getValues();
  const out = [];
  for (let i = 1; i < v.length; i++) if (v[i][2]) out.push({ row: i + 1, v: v[i] });
  AU_ = out;
  return out;
}

function pub_(u, me, extra) {
  const id = uidOf_(u), off = PropertiesService.getScriptProperties().getProperty('OFFICIAL') || '';
  const o = { uid: id, name: u.v[1], bio: String(u.v[7] || ''), badges: badgesOf_(u, u.v[2]), pv: pv_(u.v[6]), priv: !!u.v[13], official: id === off };
  return Object.assign(o, extra || {});
}

function gameTop_(me, myBest) {
  const c = CacheService.getScriptCache();
  let all = JSON.parse(c.get('gtop') || 'null');
  if (!all) {
    const v = sheet_('Tebak Lagu', ['ID', 'Skor terbaik', 'Jumlah main', 'Skor terakhir', 'Waktu']).getDataRange().getValues().slice(1);
    const byId = {}; allUsers_().forEach(u => { if (u.v[12] && !u.v[15]) byId[String(u.v[12])] = u; });
    all = v.filter(r => byId[String(r[0])]).map(r => ({ id: String(r[0]), best: Number(r[1] || 0), games: Number(r[2] || 0) }))
      .sort((a, z) => z.best - a.best || z.games - a.games)
      .map(r => { const u = byId[r.id]; return { uid: r.id, name: u.v[1], pv: pv_(u.v[6]), badges: badgesOf_(u, u.v[2]), best: r.best, games: r.games }; });
    c.put('gtop', JSON.stringify(all.slice(0, 300)), 120);
  }
  const rank = all.findIndex(r => r.uid === me);
  return { ok: true, top: all.slice(0, 50), me: rank >= 0 ? Object.assign({ rank: rank + 1 }, all[rank]) : (myBest != null ? { rank: 0, best: myBest } : null), total: all.length };
}

function npOf_(u) {
  if (u.v[13] || u.v[14] === false || u.v[14] === 'FALSE') return null;
  const raw = CacheService.getScriptCache().get('np:' + uidOf_(u));
  if (!raw) return null;
  const n = JSON.parse(raw);
  return Date.now() - n.at < 20 * 60000 ? n : null; // dianggap berhenti setelah 20 menit tanpa kabar
}

function social_(b) {
  const s = byToken_(b.token);
  if (!s || !s.u) return { ok: false, code: 'TOKEN', message: 'Sesi berakhir, silakan masuk lagi.' };
  if (s.u.v[15]) return { ok: false, code: 'TOKEN', message: 'Akun ini diblokir.' };
  const me = uidOf_(s.u);
  const fsh = follows_(), fv = fsh.getDataRange().getValues().slice(1);
  const myFollowing = fv.filter(r => r[0] === me).map(r => String(r[1]));
  const followersOf = id => fv.filter(r => r[1] === id).length;
  const followingOf = id => fv.filter(r => r[0] === id).length;

  switch (b.action) {
    case 'np_set': {
      const t = b.track, c = CacheService.getScriptCache();
      if (!t || !t.id) c.remove('np:' + me);
      else c.put('np:' + me, JSON.stringify({ id: String(t.id).slice(0, 20), title: String(t.title || '').slice(0, 120), artist: String(t.artist || '').slice(0, 120),
        thumb: String(t.thumb || '').slice(0, 400), at: Date.now() }), 21600);
      return { ok: true };
    }
    case 'privacy': {
      if ('priv' in b) users_().getRange(s.u.row, 14).setValue(b.priv ? 'YA' : '');
      if ('shareNp' in b) users_().getRange(s.u.row, 15).setValue(b.shareNp ? '' : 'FALSE');
      if (b.priv || b.shareNp === false) CacheService.getScriptCache().remove('np:' + me);
      return { ok: true, priv: 'priv' in b ? !!b.priv : !!s.u.v[13], shareNp: 'shareNp' in b ? !!b.shareNp : !(s.u.v[14] === 'FALSE' || s.u.v[14] === false) };
    }
    case 'follow': {
      const id = String(b.uid || '');
      if (!id || id === me) return { ok: false, message: 'Tidak valid.' };
      const t = allUsers_().find(u => String(u.v[12]) === id);
      if (!t || t.v[15]) return { ok: false, message: 'Pengguna tidak ditemukan.' };
      // doPost sudah memegang kunci untuk aksi ini.
      const rows = fsh.getDataRange().getValues();
      let found = -1;
      for (let i = 1; i < rows.length; i++) if (rows[i][0] === me && rows[i][1] === id) { found = i + 1; break; }
      if (b.on && found < 0) {
        // Akun privat: jadi permintaan mengikuti yang harus disetujui dulu.
        if (t.v[13] && !fv.some(r => r[0] === id && r[1] === me)) {
          if (pendingReq_(me, id, 'follow') < 0) { reqs_().appendRow([me, id, 'follow', Date.now(), 'menunggu']); notify_(id, 'follow_req', me); }
          return { ok: true, following: false, pending: true };
        }
        fsh.appendRow([me, id, new Date()]);
        notify_(id, 'follow', me);
      }
      if (!b.on && found > 0) fsh.deleteRow(found);
      if (!b.on) { const pr = pendingReq_(me, id, 'follow'); if (pr > 0) reqs_().getRange(pr, 5).setValue('dibatalkan'); }
      return { ok: true, following: !!b.on };
    }
    case 'user_random': {
      // Cari teman acak: semua pengguna Fayles (kecuali diblokir, diri sendiri, dan yang sudah diikuti) diacak.
      const pool = allUsers_().filter(u => !u.v[15] && String(u.v[12]) && String(u.v[12]) !== me && myFollowing.indexOf(String(u.v[12])) < 0);
      for (let i = pool.length - 1; i > 0; i--) { const j = Math.floor(Math.random() * (i + 1)); const t = pool[i]; pool[i] = pool[j]; pool[j] = t; }
      pool.sort((a, c) => (npOf_(c) ? 1 : 0) - (npOf_(a) ? 1 : 0)); // yang sedang mendengarkan tampil duluan
      return { ok: true, users: pool.slice(0, 15).map(u => pub_(u, me, { following: false, np: npOf_(u), followers: followersOf(uidOf_(u)) })) };
    }
    case 'game_score': {
      // Skor Tebak Lagu: tanpa batas ronde (3 nyawa), maks 400 poin per ronde.
      const score = Math.floor(Number(b.score || 0));
      if (!(score >= 0 && score <= 1000000)) return { ok: false, message: 'Skor tidak valid.' };
      const sh = sheet_('Tebak Lagu', ['ID', 'Skor terbaik', 'Jumlah main', 'Skor terakhir', 'Waktu']), v = sh.getDataRange().getValues();
      let row = -1;
      for (let i = 1; i < v.length; i++) if (String(v[i][0]) === me) { row = i + 1; break; }
      let best = score;
      if (row > 0) { best = Math.max(Number(v[row - 1][1] || 0), score); sh.getRange(row, 2, 1, 4).setValues([[best, Number(v[row - 1][2] || 0) + 1, score, new Date()]]); }
      else sh.appendRow([me, score, 1, score, new Date()]);
      CacheService.getScriptCache().remove('gtop');
      return gameTop_(me, best);
    }
    case 'game_top': return gameTop_(me);
    case 'user_search': {
      const q = String(b.q || '').trim().toLowerCase();
      if (q.length < 2) return { ok: true, users: [] };
      const res = allUsers_().filter(u => !u.v[13] && !u.v[15] && String(u.v[12]) !== me && String(u.v[1]).toLowerCase().indexOf(q) >= 0)
        .slice(0, 25).map(u => pub_(u, me, { following: myFollowing.indexOf(String(uidOf_(u))) >= 0 }));
      return { ok: true, users: res };
    }
    case 'user_profile': {
      const u = allUsers_().find(x => String(x.v[12]) === String(b.uid));
      if (!u || u.v[15]) return { ok: false, message: 'Pengguna tidak ditemukan.' };
      const id = uidOf_(u), isMe = id === me, theyFollowMe = fv.some(r => r[0] === id && r[1] === me);
      if (u.v[13] && !isMe && !theyFollowMe && myFollowing.indexOf(id) < 0) return { ok: true, user: { uid: id, name: u.v[1], priv: true, locked: true, badges: badgesOf_(u, u.v[2]), pv: pv_(u.v[6]), followPending: pendingReq_(me, id, 'follow') > 0, friend: pendingReq_(me, id, 'friend') > 0 ? 'sent' : '' } };
      // Daftar pengikut tidak pernah dikirim, hanya jumlahnya.
      const fr = myFollowing.indexOf(id) >= 0 && theyFollowMe ? 'friend' : pendingReq_(me, id, 'friend') > 0 ? 'sent' : pendingReq_(id, me, 'friend') > 0 ? 'received' : '';
      return { ok: true, user: pub_(u, me, { followers: followersOf(id), followingCount: followingOf(id), following: myFollowing.indexOf(id) >= 0,
        friend: fr, followPending: pendingReq_(me, id, 'follow') > 0, followsMe: theyFollowMe,
        np: isMe ? null : npOf_(u), streak: String(u.v[10] || '') >= day_(new Date(Date.now() - 86400000)) ? Number(u.v[9] || 0) : 0 }) };
    }
    case 'photos': {
      const ids = (Array.isArray(b.uids) ? b.uids : []).slice(0, 30).map(String), map = {};
      allUsers_().forEach(u => { const id = String(u.v[12]); if (ids.indexOf(id) >= 0) map[id] = String(u.v[6] || ''); });
      return { ok: true, photos: map };
    }
    case 'friend_req': {
      const id = String(b.uid || '');
      const t = allUsers_().find(u => String(u.v[12]) === id);
      if (!t || t.v[15] || id === me) return { ok: false, message: 'Pengguna tidak ditemukan.' };
      if (b.cancel) { const pr = pendingReq_(me, id, 'friend'); if (pr > 0) reqs_().getRange(pr, 5).setValue('dibatalkan'); return { ok: true, status: '' }; }
      const mutual = myFollowing.indexOf(id) >= 0 && fv.some(r => r[0] === id && r[1] === me);
      if (mutual) return { ok: true, status: 'friend' };
      const rev = pendingReq_(id, me, 'friend');
      if (rev > 0) { // dia sudah meminta duluan: langsung berteman
        reqs_().getRange(rev, 5).setValue('diterima'); addFollow_(me, id); addFollow_(id, me); notify_(id, 'friend_ok', me);
        return { ok: true, status: 'friend' };
      }
      if (pendingReq_(me, id, 'friend') < 0) { reqs_().appendRow([me, id, 'friend', Date.now(), 'menunggu']); notify_(id, 'friend_req', me); }
      return { ok: true, status: 'sent' };
    }
    case 'req_answer': {
      const from = String(b.uid || ''), kind = b.kind === 'follow' ? 'follow' : 'friend', pr = pendingReq_(from, me, kind);
      if (pr < 0) return { ok: false, message: 'Permintaan sudah tidak berlaku.' };
      reqs_().getRange(pr, 5).setValue(b.accept ? 'diterima' : 'ditolak');
      if (b.accept) {
        addFollow_(from, me);
        if (kind === 'friend') addFollow_(me, from);
        notify_(from, kind === 'friend' ? 'friend_ok' : 'follow_ok', me);
      }
      return { ok: true };
    }
    case 'inbox': {
      // Dipanggil HP di latar belakang: pesan baru, notifikasi sosial, dan notifikasi dari pengelola.
      const since = Number(b.since || 0), users = allUsers_(), byId = {};
      users.forEach(u => { if (u.v[12]) byId[String(u.v[12])] = u; });
      const mv = msgs_().getDataRange().getValues(), msgs = [];
      let unread = 0;
      for (let i = 1; i < mv.length; i++) {
        const r = mv[i];
        if (r[3] !== me || r[6]) continue;
        unread++;
        if (Number(r[1]) <= since) continue;
        const u = byId[String(r[2])];
        let text = String(r[5]);
        if (r[4] === 'song') { try { text = '🎵 ' + JSON.parse(r[5]).title; } catch (e) { text = '🎵 Lagu'; } }
        msgs.push({ at: Number(r[1]), from: String(r[2]), name: u ? u.v[1] : 'Teman', text: text.slice(0, 200) });
      }
      const nv = notifs_().getDataRange().getValues(), soc = [];
      for (let i = 1; i < nv.length; i++) { const r = nv[i]; if (r[0] === me && !r[5] && Number(r[1]) > since) { const u = byId[String(r[3])]; soc.push({ at: Number(r[1]), kind: r[2], from: String(r[3]), name: u ? u.v[1] : 'Seseorang' }); } }
      let notices = []; try { notices = JSON.parse(PropertiesService.getScriptProperties().getProperty('NOTICES') || '[]').filter(n => n.at > since); } catch (e) { }
      return { ok: true, now: Date.now() + 10, unread: unread, msgs: msgs.slice(-8), social: soc.slice(-8), notices: notices };
    }
    case 'notifs': {
      const users = allUsers_(), byId = {};
      users.forEach(u => { if (u.v[12]) byId[String(u.v[12])] = u; });
      const nsh = notifs_(), nv = nsh.getDataRange().getValues(), list = [], unreadCells = [];
      for (let i = nv.length - 1; i >= 1 && list.length < 60; i--) {
        const r = nv[i];
        if (r[0] !== me) continue;
        const u = byId[String(r[3])];
        if (!u || u.v[15]) continue;
        if (!r[5]) unreadCells.push('F' + (i + 1));
        list.push(Object.assign({ at: Number(r[1]), kind: r[2], read: !!r[5] }, { user: pub_(u, me) }));
      }
      if (b.mark && unreadCells.length) nsh.getRangeList(unreadCells).setValue(1);
      const rv = reqs_().getDataRange().getValues(), incoming = [];
      for (let i = 1; i < rv.length; i++) if (rv[i][1] === me && rv[i][4] === 'menunggu' && byId[String(rv[i][0])]) incoming.push({ kind: rv[i][2], at: Number(rv[i][3]), user: pub_(byId[String(rv[i][0])], me) });
      return { ok: true, notifs: list, requests: incoming.reverse() };
    }
    case 'social': {
      const users = allUsers_(), byId = {};
      users.forEach(u => { if (u.v[12]) byId[String(u.v[12])] = u; });
      const following = myFollowing.map(id => byId[id]).filter(u => u && !u.v[15]).map(u => pub_(u, me, { np: npOf_(u) }));
      const off = PropertiesService.getScriptProperties().getProperty('OFFICIAL') || '';
      const sug = off && off !== me && myFollowing.indexOf(off) < 0 && byId[off] ? pub_(byId[off], me) : null;
      const feat = (PropertiesService.getScriptProperties().getProperty('FEATURED') || '').split(',').filter(id => id && id !== me && id !== off && myFollowing.indexOf(id) < 0 && byId[id] && !byId[id].v[15] && !byId[id].v[13])
        .slice(0, 8).map(id => pub_(byId[id], me, { followers: followersOf(id) }));
      const followsMe = fv.filter(r => r[1] === me).map(r => String(r[0]));
      following.forEach(f => { f.friend = followsMe.indexOf(f.uid) >= 0; });
      const nv = notifs_().getDataRange().getValues().slice(1), rv = reqs_().getDataRange().getValues().slice(1);
      const notifUnread = nv.filter(r => r[0] === me && !r[5]).length, reqIn = rv.filter(r => r[1] === me && r[4] === 'menunggu').length;
      return { ok: true, me: me, followers: followersOf(me), followingCount: myFollowing.length, following: following, unread: unreadCount_(me), official: sug, featured: feat,
        friends: following.filter(f => f.friend).length, notifUnread: notifUnread, reqIn: reqIn };
    }
    case 'chat_list': {
      const users = allUsers_(), byId = {};
      users.forEach(u => { if (u.v[12]) byId[String(u.v[12])] = u; });
      const v = msgs_().getDataRange().getValues(), conv = {}, clrAll = cprefs_(s.u).clr;
      for (let i = 1; i < v.length; i++) {
        const row = v[i];
        if (row[2] !== me && row[3] !== me) continue;
        const peer = row[2] === me ? String(row[3]) : String(row[2]);
        if (clrAll[peer] && Number(row[1]) <= clrAll[peer]) continue; // obrolan yang sudah dihapus
        const c = conv[peer] || (conv[peer] = { uid: peer, last: null, unread: 0 });
        let text = String(row[5]);
        if (row[4] === 'song') { try { text = '🎵 ' + JSON.parse(row[5]).title; } catch (e) { text = '🎵 Lagu'; } }
        if (row[4] === 'deleted') text = '🚫 Pesan dihapus';
        const m = { at: Number(row[1]), from: String(row[2]), kind: row[4], text: text.slice(0, 120) };
        if (!c.last || m.at > c.last.at) c.last = m;
        if (row[3] === me && !row[6]) c.unread++;
      }
      const pf = cprefs_(s.u);
      const list = Object.keys(conv).filter(id => conv[id].last).map(id => { const u = byId[id]; return Object.assign(conv[id], u ? pub_(u, me) : { name: 'Pengguna', badges: [] },
        { pinned: pf.pin.indexOf(id) >= 0, archived: pf.arch.indexOf(id) >= 0 }); })
        .sort((x, y) => (y.pinned - x.pinned) || (y.pinned && x.pinned ? pf.pin.indexOf(x.uid) - pf.pin.indexOf(y.uid) : y.last.at - x.last.at));
      return { ok: true, chats: list };
    }
    case 'chat_get': {
      const peer = String(b.uid || ''), key = pairKey_(me, peer), since = Number(b.since || 0), sh = msgs_();
      const v = sh.getDataRange().getValues(), out = [], toRead = [], clr = Number(cprefs_(s.u).clr[peer] || 0);
      let readUpTo = 0; // pesan dariku yang sudah dibaca dia (untuk centang biru)
      const rxAll = {}, delAll = []; // reaksi & pesan terhapus, supaya pesan lama ikut diperbarui
      for (let i = 1; i < v.length; i++) {
        const row = v[i];
        if (row[0] !== key) continue;
        if (row[3] === me && !row[6]) toRead.push('G' + (i + 1));
        if (Number(row[1]) <= clr) continue;
        if (row[2] === me && row[6] && Number(row[1]) > readUpTo) readUpTo = Number(row[1]);
        let rp = null, rx = null;
        try { if (row[7]) rp = JSON.parse(row[7]); } catch (e) { }
        try { if (row[8]) rx = JSON.parse(row[8]); } catch (e) { }
        if (rx && Object.keys(rx).length) rxAll[Number(row[1])] = rx;
        if (row[4] === 'deleted') delAll.push(Number(row[1]));
        if (Number(row[1]) > since) out.push({ at: Number(row[1]), from: String(row[2]), kind: row[4], body: row[5], read: !!row[6] || row[3] === me, reply: rp, rx: rx });
      }
      if (toRead.length) sh.getRangeList(toRead).setValue(1); // tandai sudah dibaca
      const u = allUsers_().find(z => String(z.v[12]) === peer);
      return { ok: true, msgs: out.slice(-300), readUpTo: readUpTo, rx: rxAll, del: delAll, peer: u ? pub_(u, me, { np: npOf_(u), following: myFollowing.indexOf(peer) >= 0 }) : null };
    }
    case 'match': {
      // Kecocokan selera musik: dihitung di server dari data dengar masing-masing; data mentah teman tidak dikirim.
      const id = String(b.uid || '');
      const u = allUsers_().find(z => String(z.v[12]) === id);
      if (!u || u.v[15] || id === me) return { ok: false, message: 'Pengguna tidak ditemukan.' };
      const theyFollowMe = fv.some(r => r[0] === id && r[1] === me);
      if (u.v[13] && !theyFollowMe) return { ok: false, message: 'Akun ini privat.' };
      const prof = email => { const a = findAuth_(norm_(email)); let d = {}; try { d = JSON.parse(a && a.v[6] || '{}'); } catch (e) { }
        const art = {}, songs = {}, disp = {};
        const add = (t, w) => { if (!t || !t.title) return; const ar = String(t.artist || '').split(/,|&| x |•/)[0].trim().toLowerCase(); if (ar) { art[ar] = (art[ar] || 0) + w; disp[ar] = disp[ar] || String(t.artist || '').split(/,|&| x |•/)[0].trim(); } const k = String(t.title).toLowerCase().replace(/\s*[(\[].*$/, '').trim(); songs[k] = { w: (songs[k] ? songs[k].w : 0) + w, t: t.title, a: t.artist || '' }; };
        Object.values(d.plays || {}).forEach(p => add(p, 1 + Math.min(20, (p.ms || 0) / 60000)));
        (d.liked || []).forEach(t => add(t, 6));
        (d.hist || []).forEach(t => add(t, 1));
        return { art: art, songs: songs, disp: disp };
      };
      const A = prof(s.email), B = prof(u.v[2]);
      const cos = (x, y) => { let dot = 0, nx = 0, ny = 0; Object.keys(x).forEach(k => { nx += x[k] * x[k]; if (y[k]) dot += x[k] * y[k]; }); Object.keys(y).forEach(k => { ny += y[k] * y[k]; }); return nx && ny ? dot / Math.sqrt(nx * ny) : 0; };
      const sw = o => Object.fromEntries(Object.keys(o).map(k => [k, o[k].w]));
      const nA = Object.keys(A.art).length, nB = Object.keys(B.art).length;
      if (nA < 2 || nB < 2) return { ok: true, enough: false, me: nA >= 2 };
      const raw = 0.65 * cos(A.art, B.art) + 0.35 * cos(sw(A.songs), sw(B.songs));
      const score = Math.round(Math.min(99, Math.max(3, Math.sqrt(raw) * 100)));
      const commonArt = Object.keys(A.art).filter(k => B.art[k]).sort((x, y) => (B.art[y] + A.art[y]) - (B.art[x] + A.art[x])).slice(0, 5);
      const commonSongs = Object.keys(A.songs).filter(k => B.songs[k]).sort((x, y) => (B.songs[y].w + A.songs[y].w) - (B.songs[x].w + A.songs[x].w)).slice(0, 5).map(k => ({ title: A.songs[k].t, artist: A.songs[k].a }));
      return { ok: true, enough: true, score: score, artists: commonArt.map(k => A.disp[k] || k), songs: commonSongs, name: u.v[1] };
    }
    case 'chat_prefs': {
      const id = String(b.uid || ''), p = cprefs_(s.u);
      const tog = (arr, on) => { const i = arr.indexOf(id); if (on && i < 0) arr.unshift(id); if (!on && i >= 0) arr.splice(i, 1); };
      if ('pin' in b) { tog(p.pin, !!b.pin); p.pin = p.pin.slice(0, 5); }
      if ('arch' in b) { tog(p.arch, !!b.arch); if (b.arch) tog(p.pin, false); }
      if (b.clear) { p.clr[id] = Date.now() + 10; tog(p.pin, false); tog(p.arch, false); }
      users_().getRange(s.u.row, 17).setValue(JSON.stringify(p));
      return { ok: true, prefs: p };
    }
    case 'chat_del': {
      // Hapus pesan milik sendiri untuk semua orang.
      const peer = String(b.uid || ''), key = pairKey_(me, peer), at = Number(b.at || 0), sh = msgs_(), v = sh.getDataRange().getValues();
      for (let i = v.length - 1; i >= 1; i--) {
        if (v[i][0] !== key || Number(v[i][1]) !== at) continue;
        if (v[i][2] !== me) return { ok: false, message: 'Hanya pesanmu sendiri yang bisa dihapus.' };
        sh.getRange(i + 1, 5, 1, 5).setValues([['deleted', '', 1, '', '']]);
        return { ok: true };
      }
      return { ok: false, message: 'Pesan tidak ditemukan.' };
    }
    case 'chat_react': {
      const peer = String(b.uid || ''), key = pairKey_(me, peer), at = Number(b.at || 0), sh = msgs_();
      const emo = String(b.emo || '');
      if (emo && !/^[\u{1F300}-\u{1FAFF}\u2600-\u27BF\u2764\uFE0F\u{1F44D}]{1,4}$/u.test(emo)) return { ok: false, message: 'Reaksi tidak valid.' };
      const v = sh.getDataRange().getValues();
      for (let i = v.length - 1; i >= 1; i--) {
        if (v[i][0] !== key || Number(v[i][1]) !== at) continue;
        let rx = {}; try { rx = JSON.parse(v[i][8] || '{}'); } catch (e) { }
        if (emo) rx[me] = emo; else delete rx[me];
        sh.getRange(i + 1, 9).setValue(Object.keys(rx).length ? JSON.stringify(rx) : '');
        if (emo && v[i][2] !== me) notify_(String(v[i][2]), 'react', me, emo);
        return { ok: true, rx: rx };
      }
      return { ok: false, message: 'Pesan tidak ditemukan.' };
    }
    case 'chat_send': {
      const peer = String(b.uid || '');
      const u = allUsers_().find(z => String(z.v[12]) === peer);
      if (!u || u.v[15] || peer === me) return { ok: false, message: 'Pengguna tidak ditemukan.' };
      // Akun privat hanya bisa dikirimi pesan oleh orang yang dia ikuti.
      if (u.v[13] && !fv.some(r => r[0] === peer && r[1] === me)) return { ok: false, message: 'Akun ini privat. Dia harus mengikutimu dulu.' };
      if (!rateOk_('chat:' + me, 300)) return { ok: false, message: 'Terlalu banyak pesan, istirahat sebentar ya.' };
      let kind = 'text', body;
      if (b.song && b.song.id) { kind = 'song'; body = JSON.stringify({ id: String(b.song.id).slice(0, 20), title: String(b.song.title || '').slice(0, 120), artist: String(b.song.artist || '').slice(0, 120), thumb: String(b.song.thumb || '').slice(0, 400), dur: Number(b.song.dur || 0) }); }
      else { body = String(b.text || '').trim().slice(0, 1000); if (!body) return { ok: false, message: 'Pesan kosong.' }; }
      const at = Date.now() + Math.floor(Math.random() * 7);
      let reply = '';
      if (b.reply && b.reply.at) reply = JSON.stringify({ at: Number(b.reply.at), from: String(b.reply.from || '').slice(0, 20), text: String(b.reply.text || '').slice(0, 140) });
      msgs_().appendRow([pairKey_(me, peer), at, me, peer, kind, body, '', reply, '']);
      return { ok: true, at: at };
    }
  }
  return { ok: false, message: 'Aksi tidak dikenal' };
}

function daily_(users) {
  const out = [];
  for (let d = 13; d >= 0; d--) {
    const start = new Date(); start.setHours(0, 0, 0, 0); start.setDate(start.getDate() - d);
    const end = start.getTime() + 86400000;
    out.push({ day: Utilities.formatDate(start, 'Asia/Jakarta', 'd/M'), joined: users.filter(u => u.joined >= start.getTime() && u.joined < end).length,
      active: users.filter(u => u.last >= start.getTime() && u.last < end).length });
  }
  return out;
}

function unreadCount_(me) {
  const sh = SpreadsheetApp.getActive().getSheetByName('Pesan');
  if (!sh || sh.getLastRow() < 2) return 0;
  const v = sh.getRange(2, 4, sh.getLastRow() - 1, 4).getValues(); // Ke, Jenis, Isi, Dibaca
  let n = 0;
  v.forEach(r => { if (r[0] === me && !r[3]) n++; });
  return n;
}

function roomCreate_(b) {
  const s = byToken_(b.token);
  if (!s) return { ok: false, code: 'TOKEN', message: 'Masuk dulu untuk membuat ruang.' };
  const cache = CacheService.getScriptCache();
  let code;
  for (let i = 0; i < 10; i++) { code = String(Math.floor(100000 + Math.random() * 900000)); if (!cache.get('room:' + code)) break; }
  const key = Utilities.getUuid();
  cache.put('room:' + code, JSON.stringify({ key: key, host: s.name || 'Teman', state: null, members: {}, msgs: [], at: Date.now() }), 21600);
  return { ok: true, code: code, hostKey: key };
}

// Baca-ubah-tulis ruang. doPost sudah memegang kunci skrip, jadi permintaan tidak saling menimpa.
function roomTx_(code, fn) {
  const cache = CacheService.getScriptCache(), raw = cache.get('room:' + String(code));
  if (!raw) return { ok: false, code: 'ROOM', message: 'Kode ruang tidak ditemukan atau sudah berakhir.' };
  const r = JSON.parse(raw);
  r.members = r.members || {}; r.msgs = r.msgs || [];
  const out = fn(r);
  if (out && out.ok === false) return out;
  cache.put('room:' + String(code), JSON.stringify(r), 21600);
  return out;
}

function roomView_(r, b, isHost) {
  const now = Date.now(), since = Number(b.since || 0), members = [];
  Object.keys(r.members).forEach(n => { if (now - r.members[n] < 30000) members.push(n); else delete r.members[n]; });
  return { ok: true, host: r.host, state: r.state, now: now, members: members, host_: isHost,
    msgs: r.msgs.filter(m => m.at > since), last: r.msgs.length ? r.msgs[r.msgs.length - 1].at : since };
}

const nm_ = v => String(v || '').replace(/[\u0000-\u001f]/g, '').trim().slice(0, 40);

function roomSet_(b) {
  return roomTx_(b.code, r => {
    if (r.key !== b.hostKey) return { ok: false, message: 'Bukan pemilik ruang.' };
    const st = b.state;
    if (st) r.state = { id: String(st.id || '').slice(0, 20), title: String(st.title || '').slice(0, 120), artist: String(st.artist || '').slice(0, 120),
      thumb: String(st.thumb || '').slice(0, 400), dur: Number(st.dur || 0), t: Number(st.t || 0), p: !!st.p, at: Date.now() };
    return roomView_(r, b, true);
  });
}

function roomGet_(b) {
  return roomTx_(b.code, r => {
    const n = nm_(b.name);
    if (n && n !== r.host) r.members[n] = Date.now();
    return roomView_(r, b, false);
  });
}

function roomMsg_(b) {
  return roomTx_(b.code, r => {
    const m = { n: nm_(b.name) || 'Teman', at: Date.now() };
    if (b.emo) { if (!/^[\u{1F300}-\u{1FAFF}☀-➿❤️]{1,4}$/u.test(String(b.emo))) return { ok: false, message: 'Reaksi tidak valid.' }; m.k = 'emo'; m.t = String(b.emo); }
    else if (b.song && b.song.id) { m.k = 'req'; m.song = { id: String(b.song.id).slice(0, 20), title: String(b.song.title || '').slice(0, 120), artist: String(b.song.artist || '').slice(0, 120), thumb: String(b.song.thumb || '').slice(0, 400) }; }
    else { const t = String(b.text || '').trim().slice(0, 160); if (!t) return { ok: false, message: 'Pesan kosong.' }; m.k = 'chat'; m.t = t; }
    if (r.msgs.length && r.msgs[r.msgs.length - 1].at >= m.at) m.at = r.msgs[r.msgs.length - 1].at + 1;
    r.msgs.push(m);
    if (r.msgs.length > 40) r.msgs = r.msgs.slice(-40);
    return { ok: true, at: m.at };
  });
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
  users_(); auth_(); follows_(); msgs_(); reqs_(); notifs_();
  allUsers_().forEach(uidOf_);
  console.log('Siap. Sekarang Deploy > New deployment > Web app.');
}
