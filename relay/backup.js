// Suki Relay — Backup dua lapis.
//
// Lapis 1 (VPS, selalu jalan): bundle harian di relay/backups/
//   suki-backup-<tanggal>/ berisi suki.db + rules.json + export.json
//   (riwayat chat, pin, tugas, rules). Rotasi: simpan 7 hari terakhir.
// Lapis 2 (Google Drive, bila dikonfigurasi): bundle yang sama diunggah ke
//   folder "Suki Chat Backup" di Drive akun saripkdi01@gmail.com.
//   Butuh di .env (lihat .env.example): GOOGLE_DRIVE_CLIENT_ID,
//   GOOGLE_DRIVE_CLIENT_SECRET, GOOGLE_DRIVE_REFRESH_TOKEN. Kredensial
//   TIDAK PERNAH ditulis di log. Tanpa ketiganya, hanya Lapis 1 yang jalan
//   (Drive dilewati dengan warning) — backup lokal tetap ada.
//
// Dipanggil dari server.js: sekali saat start + tiap 24 jam + kapan pun
// aplikasi/agen mengirim pesan WS {type:'backup'} (balasan backup_status).
// Data aplikasi (riwayat, pin, rules, tugas) sudah tersimpan di relay
// (database), jadi bundle ini JUGA membackup data aplikasi — kecuali file
// audio voice note yang hanya ada di HP (dicatat di manifest bundle).
'use strict';

const fs = require('fs');
const path = require('path');

const BACKUP_DIR = path.join(__dirname, 'backups');
const KEEP_DAYS = Number(process.env.BACKUP_KEEP_DAYS || 7);
const DRIVE_FOLDER = 'Suki Chat Backup';

function stamp(d) {
  const p = (n) => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}_${p(d.getHours())}${p(d.getMinutes())}`;
}

function createBundle(db) {
  const now = new Date();
  const dir = path.join(BACKUP_DIR, `suki-backup-${stamp(now)}`);
  fs.mkdirSync(dir, { recursive: true });
  const files = [];
  const dbFile = path.join(__dirname, 'suki.db');
  if (fs.existsSync(dbFile)) {
    fs.copyFileSync(dbFile, path.join(dir, 'suki.db'));
    files.push('suki.db');
  }
  const rulesFile = path.join(__dirname, 'rules.json');
  if (fs.existsSync(rulesFile)) {
    fs.copyFileSync(rulesFile, path.join(dir, 'rules.json'));
    files.push('rules.json');
  }
  const data = {
    createdAt: now.toISOString(),
    note: 'Backup Suki Chat — riwayat chat, pin, rules agen, tugas. File audio voice note hanya ada di HP, tidak ikut.',
    history: db.getHistory(500),
    pins: db.getPins(),
    tasks: db.getTasks(),
    rules: db.getRules(),
  };
  fs.writeFileSync(path.join(dir, 'export.json'), JSON.stringify(data, null, 2));
  files.push('export.json');
  return { dir, name: path.basename(dir), files };
}

function rotate() {
  try {
    if (!fs.existsSync(BACKUP_DIR)) return;
    const cutoff = Date.now() - KEEP_DAYS * 24 * 60 * 60 * 1000;
    for (const entry of fs.readdirSync(BACKUP_DIR)) {
      const full = path.join(BACKUP_DIR, entry);
      try {
        const stat = fs.statSync(full);
        if (stat.isDirectory() && stat.mtimeMs < cutoff) {
          fs.rmSync(full, { recursive: true, force: true });
          console.log(`[backup] bundle lama dihapus: ${entry}`);
        }
      } catch {
        // Abaikan satu entri yang gagal dihapus.
      }
    }
  } catch (err) {
    console.warn(`[backup] rotasi gagal: ${err.message}`);
  }
}

// ---- Google Drive (REST, tanpa dependensi tambahan) ----
function driveCreds() {
  const id = process.env.GOOGLE_DRIVE_CLIENT_ID || '';
  const secret = process.env.GOOGLE_DRIVE_CLIENT_SECRET || '';
  const refresh = process.env.GOOGLE_DRIVE_REFRESH_TOKEN || '';
  if (!id || !secret || !refresh) return null;
  return { id, secret, refresh };
}

async function driveAccessToken(creds) {
  const res = await fetch('https://oauth2.googleapis.com/token', {
    method: 'POST',
    headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
    body: new URLSearchParams({
      client_id: creds.id,
      client_secret: creds.secret,
      refresh_token: creds.refresh,
      grant_type: 'refresh_token',
    }),
    signal: AbortSignal.timeout(15000),
  });
  if (!res.ok) throw new Error(`token HTTP ${res.status}`);
  const data = await res.json();
  if (!data.access_token) throw new Error('token kosong');
  return data.access_token;
}

async function driveFindFolder(token) {
  const q = `name='${DRIVE_FOLDER}' and mimeType='application/vnd.google-apps.folder' and trashed=false`;
  const res = await fetch(
    `https://www.googleapis.com/drive/v3/files?q=${encodeURIComponent(q)}&fields=files(id)`,
    { headers: { Authorization: `Bearer ${token}` }, signal: AbortSignal.timeout(15000) }
  );
  if (!res.ok) throw new Error(`cari folder HTTP ${res.status}`);
  const data = await res.json();
  return data.files && data.files[0] ? data.files[0].id : null;
}

async function driveCreateFolder(token) {
  const res = await fetch('https://www.googleapis.com/drive/v3/files', {
    method: 'POST',
    headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' },
    body: JSON.stringify({
      name: DRIVE_FOLDER,
      mimeType: 'application/vnd.google-apps.folder',
    }),
    signal: AbortSignal.timeout(15000),
  });
  if (!res.ok) throw new Error(`buat folder HTTP ${res.status}`);
  return (await res.json()).id;
}

async function driveUploadFile(token, folderId, filePath, fileName, mimeType) {
  const content = fs.readFileSync(filePath);
  const boundary = `suki-${Date.now()}`;
  const meta = Buffer.from(JSON.stringify({ name: fileName, parents: [folderId] }));
  const head = Buffer.from(
    `--${boundary}\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n`
  );
  const mid = Buffer.from(
    `\r\n--${boundary}\r\nContent-Type: ${mimeType}\r\n\r\n`
  );
  const tail = Buffer.from(`\r\n--${boundary}--`);
  const body = Buffer.concat([head, meta, mid, content, tail]);
  const res = await fetch(
    'https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart',
    {
      method: 'POST',
      headers: {
        Authorization: `Bearer ${token}`,
        'Content-Type': `multipart/related; boundary=${boundary}`,
        'Content-Length': String(body.length),
      },
      body,
      signal: AbortSignal.timeout(120000),
    }
  );
  if (!res.ok) throw new Error(`upload ${fileName} HTTP ${res.status}`);
  return (await res.json()).id;
}

async function uploadToDrive(bundle) {
  const creds = driveCreds();
  if (!creds) return { drive: 'skipped', reason: 'kredensial Drive belum di .env' };
  try {
    const token = await driveAccessToken(creds);
    let folderId = await driveFindFolder(token);
    if (!folderId) folderId = await driveCreateFolder(token);
    const uploaded = [];
    for (const file of bundle.files) {
      const mime = file.endsWith('.json')
        ? 'application/json'
        : 'application/octet-stream';
      const id = await driveUploadFile(
        token,
        folderId,
        path.join(bundle.dir, file),
        `${bundle.name}_${file}`,
        mime
      );
      uploaded.push({ file, id });
    }
    return { drive: 'ok', uploaded: uploaded.length };
  } catch (err) {
    console.warn(`[backup] upload Drive gagal: ${err.message}`);
    return { drive: 'failed', reason: err.message };
  }
}

// Jalankan satu backup lengkap (Lapis 1 + Lapis 2 bila ada kredensial).
async function runBackup(db) {
  const bundle = createBundle(db);
  rotate();
  const drive = await uploadToDrive(bundle);
  const totalBytes = bundle.files.reduce((sum, f) => {
    try {
      return sum + fs.statSync(path.join(bundle.dir, f)).size;
    } catch {
      return sum;
    }
  }, 0);
  console.log(
    `[backup] selesai: ${bundle.name} (${bundle.files.length} file, ${totalBytes} byte) — Drive: ${drive.drive}`
  );
  return { name: bundle.name, files: bundle.files, bytes: totalBytes, ...drive };
}

module.exports = { runBackup };
