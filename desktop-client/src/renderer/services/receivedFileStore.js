const DB_NAME = "p2p-received-files";
const DB_VERSION = 1;
const FILES_STORE = "received_files";

export const RECEIVED_FILE_CACHE_MAX_BYTES = 256 * 1024 * 1024;

let dbPromise = null;

function supportsIndexedDb() {
  return typeof indexedDB !== "undefined";
}

function requestAsPromise(request) {
  return new Promise((resolve, reject) => {
    request.addEventListener("success", () => resolve(request.result));
    request.addEventListener("error", () => reject(request.error ?? new Error("IndexedDB request failed")));
  });
}

function transactionDone(transaction) {
  return new Promise((resolve, reject) => {
    transaction.addEventListener("complete", () => resolve());
    transaction.addEventListener("error", () => reject(transaction.error ?? new Error("IndexedDB transaction failed")));
    transaction.addEventListener("abort", () => reject(transaction.error ?? new Error("IndexedDB transaction aborted")));
  });
}

function cloneArrayBuffer(value) {
  if (value instanceof ArrayBuffer) {
    return value.slice(0);
  }

  if (ArrayBuffer.isView(value)) {
    return value.buffer.slice(value.byteOffset, value.byteOffset + value.byteLength);
  }

  return new Uint8Array(0).buffer;
}

function normalizeEntryId(entryId) {
  return String(entryId ?? "").trim();
}

export function canPersistReceivedFileLocally(payload = {}) {
  const size = Number(payload.size) || 0;
  return size > 0 && size <= RECEIVED_FILE_CACHE_MAX_BYTES;
}

async function openReceivedFilesDatabase() {
  if (!supportsIndexedDb()) {
    return null;
  }

  if (dbPromise) {
    return dbPromise;
  }

  dbPromise = new Promise((resolve, reject) => {
    const request = indexedDB.open(DB_NAME, DB_VERSION);

    request.addEventListener("upgradeneeded", () => {
      const database = request.result;

      if (!database.objectStoreNames.contains(FILES_STORE)) {
        database.createObjectStore(FILES_STORE, {
          keyPath: "id"
        });
      }
    });

    request.addEventListener("success", () => {
      const database = request.result;
      database.addEventListener("versionchange", () => {
        database.close();
        dbPromise = null;
      });
      resolve(database);
    });

    request.addEventListener("error", () => {
      dbPromise = null;
      reject(request.error ?? new Error("failed to open IndexedDB"));
    });
  });

  return dbPromise;
}

export async function persistReceivedFile(entry = {}, buffer) {
  const id = normalizeEntryId(entry.id);
  if (!id || !canPersistReceivedFileLocally(entry)) {
    return false;
  }

  const database = await openReceivedFilesDatabase();
  if (!database) {
    return false;
  }

  const transaction = database.transaction([FILES_STORE], "readwrite");
  transaction.objectStore(FILES_STORE).put({
    id,
    name: String(entry.name ?? ""),
    relativePath: String(entry.relativePath ?? ""),
    size: Number(entry.size) || 0,
    mimeType: String(entry.mimeType || "application/octet-stream"),
    buffer: cloneArrayBuffer(buffer),
    updatedAt: Date.now()
  });

  await transactionDone(transaction);
  return true;
}

export async function loadPersistedReceivedFile(entryId) {
  const id = normalizeEntryId(entryId);
  if (!id) {
    return null;
  }

  const database = await openReceivedFilesDatabase();
  if (!database) {
    return null;
  }

  const transaction = database.transaction([FILES_STORE], "readonly");
  const record = await requestAsPromise(transaction.objectStore(FILES_STORE).get(id));
  await transactionDone(transaction);

  if (!record) {
    return null;
  }

  return {
    id: record.id,
    name: record.name,
    relativePath: record.relativePath,
    size: Number(record.size) || 0,
    mimeType: record.mimeType || "application/octet-stream",
    buffer: cloneArrayBuffer(record.buffer),
    updatedAt: Number(record.updatedAt) || 0
  };
}

export async function deletePersistedReceivedFile(entryId) {
  const id = normalizeEntryId(entryId);
  if (!id) {
    return false;
  }

  const database = await openReceivedFilesDatabase();
  if (!database) {
    return false;
  }

  const transaction = database.transaction([FILES_STORE], "readwrite");
  transaction.objectStore(FILES_STORE).delete(id);
  await transactionDone(transaction);
  return true;
}

export async function prunePersistedReceivedFiles(validEntryIds = []) {
  const database = await openReceivedFilesDatabase();
  if (!database) {
    return 0;
  }

  const validIds = new Set(validEntryIds.map((entryId) => normalizeEntryId(entryId)).filter(Boolean));
  const transaction = database.transaction([FILES_STORE], "readwrite");
  const filesStore = transaction.objectStore(FILES_STORE);
  const records = await requestAsPromise(filesStore.getAll());

  let removedCount = 0;
  for (const record of records) {
    if (validIds.has(record.id)) {
      continue;
    }

    removedCount += 1;
    filesStore.delete(record.id);
  }

  await transactionDone(transaction);
  return removedCount;
}
