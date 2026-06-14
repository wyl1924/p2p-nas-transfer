import { buildTransferFingerprint } from "./fileTransfer.js";

const DB_NAME = "p2p-transfer-resume";
const DB_VERSION = 1;
const TRANSFERS_STORE = "incoming_transfers";
const CHUNKS_STORE = "incoming_chunks";
const RESUME_STORE_MAX_AGE_MS = 7 * 24 * 60 * 60 * 1000;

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

function createChunkId(fingerprint, chunkIndex) {
  return `${fingerprint}:${chunkIndex}`;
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

async function openResumeDatabase() {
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

      if (!database.objectStoreNames.contains(TRANSFERS_STORE)) {
        database.createObjectStore(TRANSFERS_STORE, {
          keyPath: "fingerprint"
        });
      }

      if (!database.objectStoreNames.contains(CHUNKS_STORE)) {
        const chunksStore = database.createObjectStore(CHUNKS_STORE, {
          keyPath: "id"
        });
        chunksStore.createIndex("fingerprint", "fingerprint", {
          unique: false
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

function toTransferRecord(manifest) {
  return {
    fingerprint: buildTransferFingerprint(manifest),
    name: manifest.name,
    size: manifest.size,
    mimeType: manifest.mimeType || "application/octet-stream",
    chunkSize: manifest.chunkSize,
    totalChunks: manifest.totalChunks,
    sha256: manifest.sha256,
    updatedAt: Date.now()
  };
}

export async function persistIncomingChunk(manifest, chunkIndex, buffer) {
  const database = await openResumeDatabase();
  if (!database) {
    return false;
  }

  const transferRecord = toTransferRecord(manifest);
  const transaction = database.transaction([TRANSFERS_STORE, CHUNKS_STORE], "readwrite");
  const transfersStore = transaction.objectStore(TRANSFERS_STORE);
  const chunksStore = transaction.objectStore(CHUNKS_STORE);

  transfersStore.put(transferRecord);
  chunksStore.put({
    id: createChunkId(transferRecord.fingerprint, chunkIndex),
    fingerprint: transferRecord.fingerprint,
    chunkIndex,
    buffer: cloneArrayBuffer(buffer),
    byteLength: buffer?.byteLength ?? 0,
    updatedAt: Date.now()
  });

  await transactionDone(transaction);
  return true;
}

export async function truncatePersistedIncomingTransfer(manifest, keepChunkCount = 0) {
  const database = await openResumeDatabase();
  if (!database) {
    return false;
  }

  const fingerprint = buildTransferFingerprint(manifest);
  const transaction = database.transaction([TRANSFERS_STORE, CHUNKS_STORE], "readwrite");
  const transfersStore = transaction.objectStore(TRANSFERS_STORE);
  const chunksStore = transaction.objectStore(CHUNKS_STORE);
  const index = chunksStore.index("fingerprint");
  const chunkRecords = await requestAsPromise(index.getAll(fingerprint));

  for (const chunkRecord of chunkRecords) {
    if (chunkRecord.chunkIndex >= keepChunkCount) {
      chunksStore.delete(chunkRecord.id);
    }
  }

  const transferRecord = await requestAsPromise(transfersStore.get(fingerprint));
  if (transferRecord) {
    transfersStore.put({
      ...transferRecord,
      updatedAt: Date.now()
    });
  }

  await transactionDone(transaction);
  return true;
}

export async function deletePersistedIncomingTransfer(manifest) {
  const database = await openResumeDatabase();
  if (!database) {
    return false;
  }

  const fingerprint = buildTransferFingerprint(manifest);
  const transaction = database.transaction([TRANSFERS_STORE, CHUNKS_STORE], "readwrite");
  const transfersStore = transaction.objectStore(TRANSFERS_STORE);
  const chunksStore = transaction.objectStore(CHUNKS_STORE);
  const index = chunksStore.index("fingerprint");
  const chunkRecords = await requestAsPromise(index.getAll(fingerprint));

  transfersStore.delete(fingerprint);
  for (const chunkRecord of chunkRecords) {
    chunksStore.delete(chunkRecord.id);
  }

  await transactionDone(transaction);
  return true;
}

export async function loadPersistedIncomingTransfer(manifest) {
  const database = await openResumeDatabase();
  if (!database) {
    return null;
  }

  const fingerprint = buildTransferFingerprint(manifest);
  const transaction = database.transaction([TRANSFERS_STORE, CHUNKS_STORE], "readonly");
  const transfersStore = transaction.objectStore(TRANSFERS_STORE);
  const chunksStore = transaction.objectStore(CHUNKS_STORE);
  const transferRecord = await requestAsPromise(transfersStore.get(fingerprint));

  if (!transferRecord) {
    await transactionDone(transaction);
    return null;
  }

  if (
    transferRecord.name !== manifest.name ||
    transferRecord.size !== manifest.size ||
    transferRecord.sha256 !== manifest.sha256
  ) {
    await transactionDone(transaction);
    return null;
  }

  const chunkRecords = await requestAsPromise(chunksStore.index("fingerprint").getAll(fingerprint));
  await transactionDone(transaction);

  const sortedChunks = chunkRecords.sort((left, right) => left.chunkIndex - right.chunkIndex);
  const receivedChunks = [];
  let expectedChunkIndex = 0;
  let receivedBytes = 0;

  for (const chunkRecord of sortedChunks) {
    if (chunkRecord.chunkIndex !== expectedChunkIndex) {
      break;
    }

    const buffer = cloneArrayBuffer(chunkRecord.buffer);
    receivedChunks.push(buffer);
    receivedBytes += buffer.byteLength;
    expectedChunkIndex += 1;
  }

  if (receivedChunks.length === 0) {
    return null;
  }

  return {
    fingerprint,
    receivedChunks,
    receivedBytes,
    resumeFromChunk: receivedChunks.length,
    updatedAt: transferRecord.updatedAt ?? 0
  };
}

export async function pruneStalePersistedTransfers(maxAgeMs = RESUME_STORE_MAX_AGE_MS) {
  const database = await openResumeDatabase();
  if (!database) {
    return 0;
  }

  const cutoff = Date.now() - maxAgeMs;
  const transaction = database.transaction([TRANSFERS_STORE, CHUNKS_STORE], "readwrite");
  const transfersStore = transaction.objectStore(TRANSFERS_STORE);
  const chunksStore = transaction.objectStore(CHUNKS_STORE);
  const transferRecords = await requestAsPromise(transfersStore.getAll());

  let removedCount = 0;
  for (const transferRecord of transferRecords) {
    if ((transferRecord.updatedAt ?? 0) >= cutoff) {
      continue;
    }

    removedCount += 1;
    transfersStore.delete(transferRecord.fingerprint);
    const chunkRecords = await requestAsPromise(chunksStore.index("fingerprint").getAll(transferRecord.fingerprint));
    for (const chunkRecord of chunkRecords) {
      chunksStore.delete(chunkRecord.id);
    }
  }

  await transactionDone(transaction);
  return removedCount;
}
