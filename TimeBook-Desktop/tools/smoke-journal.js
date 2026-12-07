'use strict';
/* 手账冒烟：真实窗口里验证手账面板、心情贴纸、图片增删、导入导出图片往返。
   用独立 userData 目录跑，不碰用户真实数据，也避开被锁住的 GPU 缓存。 */
const fs = require('fs');
const path = require('path');
const { app, BrowserWindow, ipcMain } = require('electron');

const SANDBOX = path.join(__dirname, '..', '.smoke-userdata');
// main.js 用 appData 拼数据目录，所以要重定向的是 appData，不是 userData
app.setPath('appData', SANDBOX);
app.setPath('userData', path.join(SANDBOX, 'userdata'));
app.disableHardwareAcceleration();
require(path.join(__dirname, '..', 'main.js'));

const wait = ms => new Promise(r => setTimeout(r, ms));

app.whenReady().then(async () => {
  await wait(3200);
  const win = BrowserWindow.getAllWindows()[0];
  if (!win) { console.log('NO_WINDOW'); app.quit(); return; }

  const errors = [];
  win.webContents.on('console-message', e => {
    const msg = e && e.message ? e.message : '';
    if (msg && (e.level === 'error' || e.level === 'warning')) errors.push(msg);
  });

  const exec = js => win.webContents.executeJavaScript(js);
  const shot = async name => {
    const img = await win.webContents.capturePage();
    fs.writeFileSync(path.join(__dirname, '..', name), img.toPNG());
    console.log('SHOT', name);
  };
  const click = async sel => {
    const ok = await exec(`(() => { const el = document.querySelector('${sel}'); if (!el) return false; el.click(); return true; })()`);
    if (!ok) console.log('MISS_CLICK', sel);
    await wait(700);
    return ok;
  };

  const photoDir = path.join(SANDBOX, 'TimeBook', 'photos');
  console.log('PHOTO_DIR_EXISTS:', fs.existsSync(photoDir));

  console.log('--- 建事项并计时 ---');
  await click('[data-page="items"]');
  const hasItems = await exec(`__tb.state.data.items.length`);
  console.log('ITEMS_BEFORE:', hasItems);
  if (!hasItems) {
    await click('[data-act="new-item"]');
    await exec(`document.getElementById('itName').value = '手账测试事项'`);
    await click('[data-act="save-item"]');
  }
  await click('[data-page="timer"]');
  await click('.qcard[data-act="start"]');
  await wait(1300);
  await click('[data-act="stop"]');
  await wait(600);

  console.log('--- 手账面板 ---');
  const panel = await exec(`JSON.stringify({
    paper: !!document.querySelector('.journal-paper'),
    tape: !!document.querySelector('.journal-tape'),
    stamp: (document.querySelector('.journal-stamp')||{}).textContent,
    moods: document.querySelectorAll('#journalMoods .mood').length,
    addBtn: !!document.querySelector('.jadd'),
    textarea: !!document.getElementById('noteInput')
  })`);
  console.log('JOURNAL_PANEL:', panel);
  await shot('.shot-journal.png');

  console.log('--- 心情贴纸 ---');
  await click('[data-act="pick-mood"][data-m="focus"]');
  const moodOn = await exec(`document.querySelectorAll('#journalMoods .mood.on').length`);
  console.log('MOOD_ON:', moodOn);
  await click('[data-act="pick-mood"][data-m="focus"]');
  const moodOff = await exec(`document.querySelectorAll('#journalMoods .mood.on').length`);
  console.log('MOOD_TOGGLE_OFF:', moodOff);
  await click('[data-act="pick-mood"][data-m="happy"]');

  console.log('--- 加图片（用 fixture 替掉系统文件框）---');
  // 造一张 1x1 的合法 JPEG data URI
  const tinyJpeg = 'data:image/jpeg;base64,/9j/4AAQSkZJRgABAQEAYABgAAD/2wBDAAgGBgcGBQgHBwcJCQgKDBQNDAsLDBkSEw8UHRofHh0aHBwgJC4nICIsIxwcKDcpLDAxNDQ0Hyc5PTgyPC4zNDL/wAALCAABAAEBAREA/8QAFAABAAAAAAAAAAAAAAAAAAAACf/EABQQAQAAAAAAAAAAAAAAAAAAAAD/2gAIAQEAAD8AKp//2Q==';
  ipcMain.removeHandler('photo:pick');
  ipcMain.handle('photo:pick', () => ({ ok: true, names: [] }));
  // 直接走 save-data-uri 造两张真图，再塞进草稿
  const saved = await exec(`(async () => {
    const a = await bridge.photoSaveDataUri(1, ${JSON.stringify(tinyJpeg)});
    const b = await bridge.photoSaveDataUri(1, ${JSON.stringify(tinyJpeg)});
    return JSON.stringify([a, b]);
  })()`);
  console.log('PHOTO_SAVED:', saved);
  const names = JSON.parse(saved).filter(x => x.ok).map(x => x.name);
  console.log('PHOTO_FILES_ON_DISK:', JSON.stringify(names.map(n => fs.existsSync(path.join(photoDir, n)))));

  // 把这两张图塞进当前草稿，验证九宫格渲染
  await exec(`(() => {
    __tb.journalDraft.photos.push(${JSON.stringify(names[0])}, ${JSON.stringify(names[1])});
    __tb.journalDraft.added.push(${JSON.stringify(names[0])}, ${JSON.stringify(names[1])});
    __tb.renderJournalPhotos();
  })()`);
  await wait(900);
  const grid = await exec(`JSON.stringify({
    cells: document.querySelectorAll('.jphoto').length,
    addBtn: !!document.querySelector('.jadd'),
    imgsLoaded: [...document.querySelectorAll('.jphoto img')].filter(i => i.src.startsWith('data:image')).length
  })`);
  console.log('PHOTO_GRID:', grid);
  await shot('.shot-journal-photos.png');

  console.log('--- 写文字并保存 ---');
  await exec(`document.getElementById('noteInput').value = '冒烟测试：手账文字 + 心情 + 图片'`);
  await click('[data-act="save-journal"]');
  await wait(800);

  const dataFile = path.join(SANDBOX, 'TimeBook', 'data.json');
  const after = JSON.parse(fs.readFileSync(dataFile, 'utf8'));
  const rec = after.records.filter(r => r.note && r.note.includes('冒烟测试'))[0];
  console.log('SAVED_RECORD:', JSON.stringify(rec ? {
    note: rec.note, mood: rec.mood, photos: rec.photos, photoCount: (rec.photos || []).length
  } : null));
  console.log('PHOTOS_ARE_FILENAMES:', JSON.stringify((rec && rec.photos || []).every(n => !n.startsWith('data:'))));

  console.log('--- 记录页手账单元格 ---');
  await click('[data-page="records"]');
  await wait(500);
  const cell = await exec(`JSON.stringify({
    jcell: !!document.querySelector('.jcell'),
    mood: !!document.querySelector('.jmood'),
    count: (document.querySelector('.jcount')||{}).textContent
  })`);
  console.log('JOURNAL_CELL:', cell);
  await shot('.shot-records-journal.png');

  console.log('--- 导出：文件名换成 data URI ---');
  const exported = await exec(`backupTextWithPhotos().then(t => { const j = JSON.parse(t); return JSON.stringify({
    schemaVersion: j.schemaVersion,
    photoCount: j.records.reduce((a, r) => a + (r.photos||[]).length, 0),
    allDataUri: j.records.every(r => (r.photos||[]).every(p => p.startsWith('data:image/'))),
    moodKept: j.records.some(r => r.mood === 'happy')
  }); })`);
  console.log('EXPORT:', exported);

  console.log('--- 导入：data URI 落盘 ---');
  const before = JSON.parse(fs.readFileSync(dataFile, 'utf8'));
  const fixture = {
    app: 'TimeBook', schemaVersion: 4, exportedAt: Date.now(),
    tags: [{ id: 1, name: '工作', colorArgb: 0xFF3C6E9C }],
    items: [{ id: 1, name: '写方案', colorArgb: 0xFF3C6E9C }],
    itemTags: [{ itemId: 1, tagId: 1 }],
    records: [{
      id: 99, itemId: 1, startAt: Date.now() - 7200000, endAt: Date.now() - 3600000,
      note: '来自手机的记录', mood: 'tired', photos: [tinyJpeg], targetMinutes: 0, remindAt: null
    }],
    plans: [], planDocs: []
  };
  ipcMain.removeHandler('file:import');
  ipcMain.handle('file:import', () => ({ ok: true, text: JSON.stringify(fixture), file: 'D:\\手机备份.json' }));
  await click('#navBackup');
  await click('[data-act="import"]');
  await wait(500);
  await click('[data-act="import-merge"]');
  await wait(1800);

  const afterImport = JSON.parse(fs.readFileSync(dataFile, 'utf8'));
  const imported = afterImport.records.filter(r => r.note === '来自手机的记录')[0];
  console.log('IMPORTED_RECORD:', JSON.stringify(imported ? {
    mood: imported.mood, photoCount: (imported.photos || []).length,
    isFilename: (imported.photos || []).every(n => !n.startsWith('data:')),
    fileExists: (imported.photos || []).every(n => fs.existsSync(path.join(photoDir, n)))
  } : null));
  console.log('LOCAL_NOT_LOST:', JSON.stringify({
    recordsBefore: before.records.length, recordsAfter: afterImport.records.length,
    journalKept: afterImport.records.some(r => r.note && r.note.includes('冒烟测试'))
  }));

  console.log('--- 删除记录连带删图 ---');
  await click('[data-page="records"]');
  await wait(400);
  const delTarget = await exec(`(() => {
    const r = __tb.state.data.records.find(x => x.note === '来自手机的记录');
    return r ? r.id : null;
  })()`);
  if (delTarget) {
    const filesBefore = fs.readdirSync(photoDir).length;
    await exec(`(() => { const el = document.querySelector('[data-act="del-record"][data-id="${delTarget}"]'); if (el) el.click(); })()`);
    await wait(600);
    await click('#confirmOk');
    await wait(900);
    console.log('DELETE_PHOTOS:', JSON.stringify({
      filesBefore, filesAfter: fs.readdirSync(photoDir).length
    }));
  }

  console.log('ERRORS:', JSON.stringify(errors.slice(0, 10)));
  app.quit();
});
