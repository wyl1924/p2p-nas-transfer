// Sandboxed preload scripts use Electron's restricted CommonJS loader.
const { contextBridge, ipcRenderer } = require("electron");

contextBridge.exposeInMainWorld("p2pDesktop", {
  getConfig: () => ipcRenderer.invoke("app:get-config"),
  startLanReceiver: (payload) => ipcRenderer.invoke("lan:start-receiver", payload),
  stopLanReceiver: () => ipcRenderer.invoke("lan:stop-receiver"),
  getLanReceiverState: () => ipcRenderer.invoke("lan:get-receiver-state"),
  listLanPeers: () => ipcRenderer.invoke("lan:list-peers"),
  respondToLanSignal: (payload) => ipcRenderer.invoke("lan:respond-signal", payload),
  restoreQueuedSourceFile: (payload) => ipcRenderer.invoke("file:restore-queued-source", payload),
  saveReceivedFile: (payload) => ipcRenderer.invoke("file:save-received", payload),
  pickReceivedDirectory: (payload) => ipcRenderer.invoke("file:pick-received-directory", payload),
  saveReceivedFileToDirectory: (payload) => ipcRenderer.invoke("file:save-received-to-directory", payload),
  pickSharedDirectory: () => ipcRenderer.invoke("file:pick-shared-directory"),
  listSharedDirectory: (payload) => ipcRenderer.invoke("file:list-shared-directory", payload),
  resolveSharedFile: (payload) => ipcRenderer.invoke("file:resolve-shared-file", payload),
  onLanPeers: (callback) => {
    const listener = (_event, peers) => callback(peers);
    ipcRenderer.on("lan:peers", listener);
    return () => ipcRenderer.removeListener("lan:peers", listener);
  },
  onLanSignalRequest: (callback) => {
    const listener = (_event, request) => callback(request);
    ipcRenderer.on("lan:signal-request", listener);
    return () => ipcRenderer.removeListener("lan:signal-request", listener);
  },
  onLanReceiverState: (callback) => {
    const listener = (_event, receiverState) => callback(receiverState);
    ipcRenderer.on("lan:receiver-state", listener);
    return () => ipcRenderer.removeListener("lan:receiver-state", listener);
  }
});
