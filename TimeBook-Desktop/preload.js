'use strict';

const { contextBridge, ipcRenderer } = require('electron');

contextBridge.exposeInMainWorld('bridge', {
  loadData: () => ipcRenderer.invoke('data:load'),
  saveData: data => ipcRenderer.invoke('data:save', data),
  exportFile: (text, name) => ipcRenderer.invoke('file:export', { text, name }),
  importFile: () => ipcRenderer.invoke('file:import'),
  autoBackup: text => ipcRenderer.invoke('backup:auto', text),
  openDataFolder: () => ipcRenderer.invoke('dir:open'),
  notify: (title, body) => ipcRenderer.invoke('notify', { title, body }),
  setReminder: payload => ipcRenderer.invoke('reminder:set', payload),
  clearReminder: () => ipcRenderer.send('reminder:clear'),
  setRunning: (running, info) => ipcRenderer.send('running:update', {
    running: !!running,
    itemName: info && info.itemName ? String(info.itemName) : '',
    startAt: info && info.startAt ? Number(info.startAt) : 0
  }),
  info: () => ipcRenderer.invoke('app:info'),
  /* 手账图片：只传文件名，文件由主进程管，渲染进程不碰磁盘路径 */
  photoPick: recordId => ipcRenderer.invoke('photo:pick', { recordId }),
  photoSaveDataUri: (recordId, dataUri) => ipcRenderer.invoke('photo:save-data-uri', { recordId, dataUri }),
  photoRead: (name, thumb) => ipcRenderer.invoke('photo:read', { name, thumb: !!thumb }),
  photoToDataUri: name => ipcRenderer.invoke('photo:to-data-uri', { name }),
  photoDelete: names => ipcRenderer.invoke('photo:delete', { names }),
  photoClear: () => ipcRenderer.invoke('photo:clear'),
  onCommand: cb => ipcRenderer.on('cmd', (_e, cmd) => cb(cmd))
});
