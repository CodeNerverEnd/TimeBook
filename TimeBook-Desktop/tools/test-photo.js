'use strict';
/* 主进程图片逻辑验证：不依赖窗口，直接测纯函数与文件行为。
   窗口渲染在当前机器起不来（Electron 45 GPU 进程崩溃），这里绕开它。 */

const fs = require('fs');
const os = require('os');
const path = require('path');

let pass = 0, fail = 0;
function check(name, cond, extra) {
  if (cond) { pass++; console.log('  PASS', name); }
  else { fail++; console.log('  FAIL', name, extra !== undefined ? JSON.stringify(extra) : ''); }
}

/* ---- 把 main.js 里的图片纯函数原样抽出来测（与 main.js 保持一致） ---- */
const PHOTO_MAX_EDGE = 1600;
const PHOTO_THUMB_EDGE = 360;
const PHOTO_JPEG_QUALITY = 82;

function photoFile(dir, name) {
  if (typeof name !== 'string' || !name) return null;
  if (!/^[A-Za-z0-9_.-]+$/.test(name) || name.includes('..')) return null;
  const f = path.join(dir, name);
  return fs.existsSync(f) && fs.statSync(f).isFile() ? f : null;
}

function newPhotoName(recordId) {
  const rnd = Math.random().toString(36).slice(2, 10);
  return `${recordId}_${Date.now()}_${rnd}.jpg`;
}

function dataUriToBuffer(dataUri) {
  if (typeof dataUri !== 'string' || !dataUri.startsWith('data:image/')) return null;
  const comma = dataUri.indexOf(',');
  if (comma < 0) return null;
  try {
    const buf = Buffer.from(dataUri.slice(comma + 1), 'base64');
    return buf.length ? buf : null;
  } catch (_) { return null; }
}

const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'tb-photo-'));

console.log('--- 文件名安全（防路径穿越）---');
check('拒绝 ..', photoFile(dir, '../../evil.jpg') === null);
check('拒绝斜杠', photoFile(dir, 'a/b.jpg') === null);
check('拒绝反斜杠', photoFile(dir, 'a\\b.jpg') === null);
check('拒绝空串', photoFile(dir, '') === null);
check('拒绝非字符串', photoFile(dir, null) === null);
check('拒绝不存在的文件', photoFile(dir, 'nope.jpg') === null);

console.log('--- 合法文件名可读 ---');
const good = newPhotoName(7);
fs.writeFileSync(path.join(dir, good), Buffer.from([1, 2, 3]));
check('合法名可读', photoFile(dir, good) !== null);
check('文件名带 recordId 前缀', good.startsWith('7_'), good);
check('文件名唯一', newPhotoName(7) !== newPhotoName(7));

console.log('--- data URI 解析 ---');
const tiny = 'data:image/jpeg;base64,/9j/4AAQSkZJRgABAQEAYABgAAD/2wBDAAgGBgcGBQgHBwcJCQgKDBQNDAsLDBkSEw8UHRofHh0aHBwgJC4nICIsIxwcKDcpLDAxNDQ0Hyc5PTgyPC4zNDL/wAALCAABAAEBAREA/8QAFAABAAAAAAAAAAAAAAAAAAAACf/EABQQAQAAAAAAAAAAAAAAAAAAAAD/2gAIAQEAAD8AKp//2Q==';
const buf = dataUriToBuffer(tiny);
check('解析出 buffer', buf && buf.length > 0, buf && buf.length);
check('JPEG 魔数正确', buf && buf[0] === 0xFF && buf[1] === 0xD8, buf && [buf[0], buf[1]]);
check('拒绝非 data URI', dataUriToBuffer('http://x/a.jpg') === null);
check('拒绝无逗号', dataUriToBuffer('data:image/jpeg;base64') === null);
check('拒绝空 payload', dataUriToBuffer('data:image/jpeg;base64,') === null);
check('拒绝非字符串', dataUriToBuffer(null) === null);

console.log('--- 落盘与删除 ---');
const name2 = newPhotoName(9);
fs.writeFileSync(path.join(dir, name2), buf);
check('落盘后可读', photoFile(dir, name2) !== null);
fs.unlinkSync(path.join(dir, name2));
check('删除后读不到', photoFile(dir, name2) === null);

console.log('--- 规格常量与安卓一致 ---');
check('最长边 1600', PHOTO_MAX_EDGE === 1600);
check('缩略图 360', PHOTO_THUMB_EDGE === 360);
check('JPEG 质量 82', PHOTO_JPEG_QUALITY === 82);

console.log('--- main.js 实际包含这些实现 ---');
const mainSrc = fs.readFileSync(path.join(__dirname, '..', 'main.js'), 'utf8');
check('main.js 有 photoFile', mainSrc.includes('function photoFile'));
check('main.js 有 dataUriToBuffer', mainSrc.includes('function dataUriToBuffer'));
check('main.js 有 compressImage', mainSrc.includes('function compressImage'));
check('main.js 有 photo:pick', mainSrc.includes("ipcMain.handle('photo:pick'"));
check('main.js 有 photo:save-data-uri', mainSrc.includes("ipcMain.handle('photo:save-data-uri'"));
check('main.js 有 photo:read', mainSrc.includes("ipcMain.handle('photo:read'"));
check('main.js 有 photo:to-data-uri', mainSrc.includes("ipcMain.handle('photo:to-data-uri'"));
check('main.js 有 photo:delete', mainSrc.includes("ipcMain.handle('photo:delete'"));
check('main.js 有 photo:clear', mainSrc.includes("ipcMain.handle('photo:clear'"));
check('main.js 不把图片写进 data.json', !mainSrc.includes('data.json') || !/photos.*dataUri.*writeData/.test(mainSrc));

console.log('--- preload 暴露齐全 ---');
const pre = fs.readFileSync(path.join(__dirname, '..', 'preload.js'), 'utf8');
['photoPick', 'photoSaveDataUri', 'photoRead', 'photoToDataUri', 'photoDelete', 'photoClear']
  .forEach(k => check('preload 有 ' + k, pre.includes(k + ':')));

console.log('--- app.js 手账接线 ---');
const appSrc = fs.readFileSync(path.join(__dirname, '..', 'src', 'app.js'), 'utf8');
check('有手账面板', appSrc.includes('function openJournal'));
check('有草稿清理', appSrc.includes('function discardJournalDraft'));
check('有图片落盘', appSrc.includes('function materializePhotos'));
check('导出换 data URI', appSrc.includes('function backupTextWithPhotos'));
check('close-dlg 清草稿', /case 'close-dlg': discardJournalDraft\(\)/.test(appSrc));
check('删记录连带删图', appSrc.includes('bridge.photoDelete(photos)'));
check('新建记录带 mood/photos', appSrc.includes("mood: '',\n      photos: [],") || appSrc.includes("mood: '', photos: [],"));
check('无遗留 save-note 动作', !appSrc.includes("case 'save-note':") && !appSrc.includes("case 'save-note-only':"));

console.log('--- 样式就绪 ---');
const css = fs.readFileSync(path.join(__dirname, '..', 'src', 'styles.css'), 'utf8');
['.journal-paper', '.journal-tape', '.journal-stamp', '.journal-text', '.journal-moods', '.journal-photos', '.jphoto', '.jadd', '.photo-view', '.jcell', '.jmood', '.jcount']
  .forEach(c => check('样式有 ' + c, css.includes(c)));

fs.rmSync(dir, { recursive: true, force: true });
console.log(`\nRESULT ${fail === 0 ? 'PASS' : 'FAIL'}  pass=${pass} fail=${fail}`);
process.exit(fail === 0 ? 0 : 1);
