'use strict';
/* =====================================================================
 * TimeBook 桌面版 · 主进程
 *  - 数据落在 %APPDATA%\TimeBook\data.json（原子写 + 上一版 .bak）
 *  - 备份文件与安卓版同格式，手机 ↔ 电脑可直接互导
 *  - 提醒交给主进程定时，窗口最小化也准时弹系统通知
 *  - 关闭窗口只是收进托盘，计时与提醒继续；托盘菜单里才能真正退出
 * ===================================================================== */

const { app, BrowserWindow, ipcMain, dialog, Notification, shell, Menu, globalShortcut, Tray, nativeImage } = require('electron');
const path = require('path');
const fs = require('fs');

app.setName('TimeBook');
app.setAppUserModelId('com.timebook.desktop');

const APP_DIR = path.join(app.getPath('appData'), 'TimeBook');
const DATA_FILE = path.join(APP_DIR, 'data.json');
const BACKUP_DIR = path.join(APP_DIR, 'backups');
const PHOTO_DIR = path.join(APP_DIR, 'photos');
const KEEP_AUTO_BACKUP = 5;

/** 手账图片规格，与安卓端 PhotoStore 保持一致：最长边 1600 / JPEG 82。 */
const PHOTO_MAX_EDGE = 1600;
const PHOTO_THUMB_EDGE = 360;
const PHOTO_JPEG_QUALITY = 82;

let win = null;
let tray = null;
let remindTimer = null;
let isRunning = false;
let runningName = '';
let runningStartAt = 0;
let trayTicker = null;
let balloonShown = false;

/* ------------------------------------------------------------ 文件 */

function ensureDir(p) {
  if (!fs.existsSync(p)) fs.mkdirSync(p, { recursive: true });
}

function defaultData() {
  const now = Date.now();
  return {
    tags: [
      { id: 1, name: '工作', colorArgb: 0xFF3C6E9C | 0, note: '', archived: false, createdAt: now, sortOrder: 0 },
      { id: 2, name: '学习', colorArgb: 0xFF6B5B95 | 0, note: '', archived: false, createdAt: now, sortOrder: 1 },
      { id: 3, name: '生活', colorArgb: 0xFFB4803A | 0, note: '', archived: false, createdAt: now, sortOrder: 2 }
    ],
    items: [], records: [], plans: [], planDocs: [], itemTags: []
  };
}

function normalize(d) {
  return {
    tags: Array.isArray(d.tags) ? d.tags : [],
    items: Array.isArray(d.items) ? d.items : [],
    records: Array.isArray(d.records) ? d.records : [],
    plans: Array.isArray(d.plans) ? d.plans : [],
    planDocs: Array.isArray(d.planDocs) ? d.planDocs : [],
    itemTags: Array.isArray(d.itemTags) ? d.itemTags : []
  };
}

function readData() {
  try {
    if (!fs.existsSync(DATA_FILE)) return defaultData();
    return normalize(JSON.parse(fs.readFileSync(DATA_FILE, 'utf8')));
  } catch (e) {
    // 文件损坏：先把坏文件留档，再退回空库，绝不静默覆盖用户数据
    try { fs.copyFileSync(DATA_FILE, DATA_FILE + '.broken-' + Date.now()); } catch (_) {}
    return defaultData();
  }
}

function writeData(data) {
  ensureDir(APP_DIR);
  const tmp = DATA_FILE + '.tmp';
  fs.writeFileSync(tmp, JSON.stringify(data, null, 2), 'utf8');
  try {
    if (fs.existsSync(DATA_FILE)) fs.copyFileSync(DATA_FILE, DATA_FILE + '.bak');
  } catch (_) {}
  fs.renameSync(tmp, DATA_FILE);
}

function backupFileName(now) {
  const d = new Date(now);
  const p = n => String(n).padStart(2, '0');
  return `TimeBook-备份-${d.getFullYear()}${p(d.getMonth() + 1)}${p(d.getDate())}-${p(d.getHours())}${p(d.getMinutes())}.json`;
}

/* ------------------------------------------------------------ 手账图片 */

/**
 * 图片只存文件名，不进 data.json —— 否则每次保存都要重写几十 MB 的 JSON。
 * 文件名白名单校验，防止备份里塞路径穿越。
 */
function photoFile(name) {
  if (typeof name !== 'string' || !name) return null;
  if (!/^[A-Za-z0-9_.-]+$/.test(name) || name.includes('..')) return null;
  const f = path.join(PHOTO_DIR, name);
  return fs.existsSync(f) && fs.statSync(f).isFile() ? f : null;
}

function newPhotoName(recordId) {
  const rnd = Math.random().toString(36).slice(2, 10);
  return `${recordId}_${Date.now()}_${rnd}.jpg`;
}

/** 按 EXIF 转正 + 压到最长边上限，返回 JPEG buffer；解码失败返回 null。 */
function compressImage(img, maxEdge) {
  if (!img || img.isEmpty()) return null;
  const { width, height } = img.getSize();
  if (!width || !height) return null;
  const scale = Math.min(1, maxEdge / Math.max(width, height));
  const out = scale < 1
    ? img.resize({ width: Math.round(width * scale), height: Math.round(height * scale), quality: 'good' })
    : img;
  const buf = out.toJPEG(PHOTO_JPEG_QUALITY);
  return buf && buf.length ? buf : null;
}

function dataUriToBuffer(dataUri) {
  if (typeof dataUri !== 'string' || !dataUri.startsWith('data:image/')) return null;
  const comma = dataUri.indexOf(',');
  if (comma < 0) return null;
  try {
    const buf = Buffer.from(dataUri.slice(comma + 1), 'base64');
    return buf.length ? buf : null;
  } catch (_) {
    return null;
  }
}

/* ------------------------------------------------------------ 窗口 */

function showWindow() {
  if (!win || win.isDestroyed()) { createWindow(); return; }
  if (win.isMinimized()) win.restore();
  win.show();
  win.focus();
}

function createWindow() {
  win = new BrowserWindow({
    width: 1280,
    height: 860,
    minWidth: 1020,
    minHeight: 660,
    backgroundColor: '#FAF8F3',
    title: 'TimeBook · 柳比歇夫时间统计',
    icon: path.join(__dirname, 'build', 'icon.png'),
    show: false,
    autoHideMenuBar: true,
    webPreferences: {
      preload: path.join(__dirname, 'preload.js'),
      contextIsolation: true,
      nodeIntegration: false,
      spellcheck: false
    }
  });

  Menu.setApplicationMenu(null);
  win.loadFile(path.join(__dirname, 'src', 'index.html'));
  win.once('ready-to-show', () => win.show());

  // 关闭窗口 = 收进托盘：计时和到点提醒都继续，不打断正在做的事
  win.on('close', e => {
    if (app.isQuitting) return;
    e.preventDefault();
    win.hide();
    if (!balloonShown) {
      balloonShown = true;
      try {
        if (tray) tray.displayBalloon({
          title: 'TimeBook 还在后台运行',
          content: '计时和到点提醒继续有效。右键托盘图标可以退出。',
          iconType: 'info'
        });
      } catch (_) {}
    }
  });

  win.on('closed', () => { win = null; });
}

/* ------------------------------------------------------------ 托盘 */

function trayImage() {
  const ico = path.join(__dirname, 'build', 'tray.ico');
  if (fs.existsSync(ico)) return nativeImage.createFromPath(ico);
  return nativeImage.createFromPath(path.join(__dirname, 'build', 'tray.png'));
}

function clockText(ms) {
  const t = Math.max(0, Math.floor(ms / 1000));
  const p = n => String(n).padStart(2, '0');
  return p(Math.floor(t / 3600)) + ':' + p(Math.floor((t % 3600) / 60)) + ':' + p(t % 60);
}

function sendCmd(cmd) {
  if (win && !win.isDestroyed()) win.webContents.send('cmd', cmd);
}

function runningTip() {
  if (!isRunning) return '没有在计时';
  const used = runningStartAt ? clockText(Date.now() - runningStartAt) : '';
  return '正在计时：' + (runningName || '事项') + (used ? ' ' + used : '');
}

function refreshTray() {
  if (!tray) return;
  const tip = runningTip();
  tray.setToolTip('TimeBook · ' + tip);
  tray.setContextMenu(Menu.buildFromTemplate([
    { label: tip, enabled: false },
    { type: 'separator' },
    { label: '显示主窗口', click: () => showWindow() },
    {
      label: isRunning ? '结束计时并写备注…' : '开始计时…',
      click: () => { showWindow(); setTimeout(() => sendCmd('toggle'), 90); }
    },
    { type: 'separator' },
    { label: '打开数据文件夹', click: () => { ensureDir(APP_DIR); shell.showItemInFolder(DATA_FILE); } },
    { type: 'separator' },
    { label: '退出 TimeBook', click: () => { app.isQuitting = true; app.quit(); } }
  ]));
}

function createTray() {
  try {
    tray = new Tray(trayImage());
  } catch (err) {
    console.error('[tray] 创建失败：', err && err.message);
    return;
  }
  tray.setToolTip('TimeBook · 柳比歇夫时间统计');
  console.log('[tray] ready');
  tray.on('click', () => {
    // 窗口就在眼前 → 收起来；被别的窗口盖住或已隐藏 → 叫到最前
    if (win && !win.isDestroyed() && win.isVisible() && !win.isMinimized() && win.isFocused()) win.hide();
    else showWindow();
  });
  tray.on('double-click', () => showWindow());
  refreshTray();

  // 计时中每秒刷新一次托盘提示，鼠标悬停就能看到已用时间
  trayTicker = setInterval(() => {
    if (!tray) return;
    if (isRunning) tray.setToolTip('TimeBook · ' + runningTip());
  }, 1000);
}

/* ------------------------------------------------------------ IPC */

ipcMain.handle('data:load', () => ({ data: readData(), file: DATA_FILE, existed: fs.existsSync(DATA_FILE) }));

ipcMain.handle('data:save', (_e, data) => {
  try {
    writeData(normalize(data));
    return { ok: true };
  } catch (err) {
    return { ok: false, error: err.message };
  }
});

ipcMain.on('running:update', (_e, payload) => {
  if (payload && typeof payload === 'object') {
    isRunning = !!payload.running;
    runningName = isRunning ? String(payload.itemName || '') : '';
    runningStartAt = isRunning ? Number(payload.startAt || 0) : 0;
  } else {
    isRunning = !!payload;
    if (!isRunning) { runningName = ''; runningStartAt = 0; }
  }
  refreshTray();
});

ipcMain.handle('reminder:set', (_e, payload) => {
  if (remindTimer) { clearTimeout(remindTimer); remindTimer = null; }
  if (!payload || !payload.at) return { ok: true };
  const delay = payload.at - Date.now();
  if (delay <= 0) return { ok: true, past: true };
  if (delay > 0x7fffffff) return { ok: true, skipped: true };
  remindTimer = setTimeout(() => {
    remindTimer = null;
    if (!Notification.isSupported()) return;
    new Notification({
      title: 'TimeBook 提醒',
      body: payload.body || '到点了',
      silent: false
    }).show();
    if (win && !win.isDestroyed()) win.webContents.send('cmd', 'reminded');
  }, delay);
  return { ok: true };
});

ipcMain.on('reminder:clear', () => {
  if (remindTimer) { clearTimeout(remindTimer); remindTimer = null; }
});

ipcMain.handle('notify', (_e, { title, body }) => {
  if (!Notification.isSupported()) return { ok: false };
  new Notification({ title: title || 'TimeBook', body: body || '' }).show();
  return { ok: true };
});

ipcMain.handle('file:export', async (_e, { text, name }) => {
  const res = await dialog.showSaveDialog(win, {
    title: '导出备份',
    defaultPath: path.join(app.getPath('documents'), name || backupFileName(Date.now())),
    filters: [{ name: 'TimeBook 备份', extensions: ['json'] }]
  });
  if (res.canceled || !res.filePath) return { ok: false, canceled: true };
  try {
    fs.writeFileSync(res.filePath, text, 'utf8');
    return { ok: true, file: res.filePath };
  } catch (err) {
    return { ok: false, error: err.message };
  }
});

ipcMain.handle('file:import', async () => {
  const res = await dialog.showOpenDialog(win, {
    title: '选择备份文件',
    properties: ['openFile'],
    filters: [{ name: 'TimeBook 备份', extensions: ['json'] }]
  });
  if (res.canceled || !res.filePaths.length) return { ok: false, canceled: true };
  try {
    const text = fs.readFileSync(res.filePaths[0], 'utf8');
    return { ok: true, text, file: res.filePaths[0] };
  } catch (err) {
    return { ok: false, error: err.message };
  }
});

/** 自动备份：写进 backups/，只留最近 5 份 */
ipcMain.handle('backup:auto', (_e, text) => {
  try {
    ensureDir(BACKUP_DIR);
    const file = path.join(BACKUP_DIR, backupFileName(Date.now()));
    fs.writeFileSync(file, text, 'utf8');
    const files = fs.readdirSync(BACKUP_DIR)
      .filter(f => f.startsWith('TimeBook-备份-') && f.endsWith('.json'))
      .map(f => ({ f, t: fs.statSync(path.join(BACKUP_DIR, f)).mtimeMs }))
      .sort((a, b) => b.t - a.t);
    files.slice(KEEP_AUTO_BACKUP).forEach(x => {
      try { fs.unlinkSync(path.join(BACKUP_DIR, x.f)); } catch (_) {}
    });
    return { ok: true, file, kept: Math.min(files.length, KEEP_AUTO_BACKUP) };
  } catch (err) {
    return { ok: false, error: err.message };
  }
});

ipcMain.handle('dir:open', () => {
  ensureDir(APP_DIR);
  shell.showItemInFolder(DATA_FILE);
  return { ok: true, dir: APP_DIR };
});

/* ---------------------------------------------------- 手账图片 IPC */

/** 选图：弹系统文件框，压缩后落盘，返回文件名列表。 */
ipcMain.handle('photo:pick', async (_e, { recordId }) => {
  const res = await dialog.showOpenDialog(win, {
    title: '选择手账图片',
    properties: ['openFile', 'multiSelections'],
    filters: [{ name: '图片', extensions: ['jpg', 'jpeg', 'png', 'webp', 'bmp', 'gif'] }]
  });
  if (res.canceled || !res.filePaths.length) return { ok: false, canceled: true };
  ensureDir(PHOTO_DIR);
  const names = [];
  for (const src of res.filePaths) {
    try {
      const buf = compressImage(nativeImage.createFromPath(src), PHOTO_MAX_EDGE);
      if (!buf) continue;
      const name = newPhotoName(recordId);
      fs.writeFileSync(path.join(PHOTO_DIR, name), buf);
      names.push(name);
    } catch (_) { /* 单张失败不影响其它 */ }
  }
  return names.length ? { ok: true, names } : { ok: false, error: '选中的图片都无法读取' };
});

/** 导入备份时把 data URI 落盘，返回文件名。 */
ipcMain.handle('photo:save-data-uri', (_e, { recordId, dataUri }) => {
  const raw = dataUriToBuffer(dataUri);
  if (!raw) return { ok: false };
  try {
    ensureDir(PHOTO_DIR);
    const buf = compressImage(nativeImage.createFromBuffer(raw), PHOTO_MAX_EDGE) || raw;
    const name = newPhotoName(recordId);
    fs.writeFileSync(path.join(PHOTO_DIR, name), buf);
    return { ok: true, name };
  } catch (err) {
    return { ok: false, error: err.message };
  }
});

/** 读图给界面显示：返回 data URI（缩略图按需缩小）。 */
ipcMain.handle('photo:read', (_e, { name, thumb }) => {
  const f = photoFile(name);
  if (!f) return { ok: false };
  try {
    if (thumb) {
      const small = compressImage(nativeImage.createFromPath(f), PHOTO_THUMB_EDGE);
      if (small) return { ok: true, dataUri: 'data:image/jpeg;base64,' + small.toString('base64') };
    }
    const buf = fs.readFileSync(f);
    return { ok: true, dataUri: 'data:image/jpeg;base64,' + buf.toString('base64') };
  } catch (err) {
    return { ok: false, error: err.message };
  }
});

/** 导出备份：把文件名换成 data URI。 */
ipcMain.handle('photo:to-data-uri', (_e, { name }) => {
  const f = photoFile(name);
  if (!f) return { ok: false };
  try {
    return { ok: true, dataUri: 'data:image/jpeg;base64,' + fs.readFileSync(f).toString('base64') };
  } catch (err) {
    return { ok: false, error: err.message };
  }
});

ipcMain.handle('photo:delete', (_e, { names }) => {
  const list = Array.isArray(names) ? names : [];
  let removed = 0;
  list.forEach(n => {
    const f = photoFile(n);
    if (!f) return;
    try { fs.unlinkSync(f); removed++; } catch (_) {}
  });
  return { ok: true, removed };
});

/** 覆盖导入前清空旧图，避免残留孤儿文件。 */
ipcMain.handle('photo:clear', () => {
  try {
    if (fs.existsSync(PHOTO_DIR)) {
      fs.readdirSync(PHOTO_DIR).forEach(n => {
        const f = path.join(PHOTO_DIR, n);
        try { if (fs.statSync(f).isFile()) fs.unlinkSync(f); } catch (_) {}
      });
    }
    return { ok: true };
  } catch (err) {
    return { ok: false, error: err.message };
  }
});

ipcMain.handle('app:info', () => ({
  version: app.getVersion(),
  electron: process.versions.electron,
  dataFile: DATA_FILE,
  backupDir: BACKUP_DIR,
  photoDir: PHOTO_DIR
}));

/* ------------------------------------------------------------ 生命周期 */

const gotLock = app.requestSingleInstanceLock();
if (!gotLock) {
  app.quit();
} else {
  app.on('second-instance', () => showWindow());

  app.whenReady().then(() => {
    ensureDir(APP_DIR);
    ensureDir(PHOTO_DIR);
    createTray();
    createWindow();

    // Ctrl+Alt+Space：窗口叫回来；有计时就结束，没有就开始选事项
    globalShortcut.register('CommandOrControl+Alt+Space', () => {
      if (!win || win.isDestroyed()) createWindow();
      showWindow();
      setTimeout(() => sendCmd('toggle'), 90);
    });

    app.on('activate', () => showWindow());
  });

  // 关掉窗口只是收进托盘，进程继续跑（计时、提醒都不受影响）
  app.on('window-all-closed', () => {});

  app.on('before-quit', () => { app.isQuitting = true; });

  app.on('will-quit', () => {
    app.isQuitting = true;
    globalShortcut.unregisterAll();
    if (trayTicker) { clearInterval(trayTicker); trayTicker = null; }
    if (tray) { tray.destroy(); tray = null; }
  });
}
