'use strict';
/* 手账字段（mood / photos）在解析、合并、导出三个环节都不能丢。
   与安卓端 BackupMergerTest 的口径保持一致。 */

const TB = require('../src/core.js');

let pass = 0, fail = 0;
function check(name, cond, extra) {
  if (cond) { pass++; console.log('  PASS', name); }
  else { fail++; console.log('  FAIL', name, extra !== undefined ? JSON.stringify(extra) : ''); }
}

const raw = {
  app: 'TimeBook', schemaVersion: 4,
  tags: [{ id: 1, name: '工作', colorArgb: 0xFF3C6E9C }],
  items: [{ id: 1, name: '写方案', colorArgb: 0xFF3C6E9C }],
  itemTags: [{ itemId: 1, tagId: 1 }],
  records: [{
    id: 1, itemId: 1, startAt: 1000, endAt: 2000,
    note: '手账文字', mood: 'happy',
    photos: ['data:image/jpeg;base64,AAA', 'data:image/jpeg;base64,BBB'],
    targetMinutes: 0, remindAt: null
  }],
  plans: [], planDocs: []
};

console.log('--- 解析保留手账字段 ---');
const parsed = TB.parseBackup(raw);
const r = parsed.records[0];
check('mood 保留', r.mood === 'happy', r.mood);
check('photos 数量 2', r.photos.length === 2, r.photos.length);
check('photos 内容一致', r.photos[0] === 'data:image/jpeg;base64,AAA');

console.log('--- 导出往返 ---');
const out = TB.buildBackup(parsed, 12345);
check('导出 schemaVersion 4', out.schemaVersion === 4, out.schemaVersion);
check('导出 photos 保留', out.records[0].photos.length === 2);
check('往返 mood 一致', out.records[0].mood === 'happy');

console.log('--- 合并保留手账字段 ---');
const local = TB.emptyData();
const merged = TB.mergeData(local, parsed, {});
check('合并后 mood 保留', merged.data.records[0].mood === 'happy', merged.data.records[0].mood);
check('合并后 photos 保留', merged.data.records[0].photos.length === 2);
check('合并新增 1 条记录', merged.report.recordsAdded === 1, merged.report.recordsAdded);

console.log('--- 老备份兼容（无 mood / photos）---');
const old = TB.parseBackup({
  app: 'TimeBook', schemaVersion: 3,
  tags: [], items: [], itemTags: [],
  records: [{ id: 1, itemId: 1, startAt: 1, endAt: 2, note: 'x' }],
  plans: [], planDocs: []
});
check('老档 mood 为空串', old.records[0].mood === '');
check('老档 photos 为空数组', Array.isArray(old.records[0].photos) && old.records[0].photos.length === 0);

console.log('--- 图片数量上限 ---');
const many = TB.parseBackup({
  app: 'TimeBook', schemaVersion: 4, tags: [], items: [], itemTags: [],
  records: [{ id: 1, itemId: 1, startAt: 1, endAt: 2, photos: Array.from({ length: 20 }, (_, i) => 'data:image/jpeg;base64,' + i) }],
  plans: [], planDocs: []
});
check('超过 9 张被截断', many.records[0].photos.length === TB.MAX_PHOTOS, many.records[0].photos.length);

console.log('--- 心情常量与安卓一致 ---');
check('4 种心情', TB.MOODS.length === 4, TB.MOODS.length);
check('键与安卓一致', TB.MOODS.map(m => m.key).join(',') === 'happy,focus,tired,block', TB.MOODS.map(m => m.key));
check('moodOf 命中', TB.moodOf('focus').label === '专注');
check('moodOf 未知返回 null', TB.moodOf('nope') === null);

console.log(`\nRESULT ${fail === 0 ? 'PASS' : 'FAIL'}  pass=${pass} fail=${fail}`);
process.exit(fail === 0 ? 0 : 1);
