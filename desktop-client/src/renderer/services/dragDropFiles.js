import { normalizeTransferRelativePath } from "@p2p/shared-protocol";

function createFileDescriptor(file, relativePath = "") {
  if (!file || typeof file.name !== "string" || file.name.length === 0) {
    return null;
  }

  return {
    file,
    relativePath: normalizeTransferRelativePath(relativePath || file.webkitRelativePath, file.name)
  };
}

function readFileEntry(entry) {
  return new Promise((resolve, reject) => {
    entry.file(resolve, reject);
  });
}

function readDirectoryBatch(reader) {
  return new Promise((resolve, reject) => {
    reader.readEntries(resolve, reject);
  });
}

async function readAllDirectoryEntries(reader) {
  const entries = [];

  while (true) {
    const batch = await readDirectoryBatch(reader);
    if (batch.length === 0) {
      return entries;
    }

    entries.push(...batch);
  }
}

async function collectEntryFiles(entry, parentPath = "") {
  if (!entry) {
    return [];
  }

  const entryPath = normalizeTransferRelativePath(parentPath ? `${parentPath}/${entry.name}` : entry.name, entry.name);

  if (entry.isFile) {
    const file = await readFileEntry(entry);
    const descriptor = createFileDescriptor(file, entryPath);
    return descriptor ? [descriptor] : [];
  }

  if (!entry.isDirectory || typeof entry.createReader !== "function") {
    return [];
  }

  const childEntries = await readAllDirectoryEntries(entry.createReader());
  const descriptors = [];

  for (const childEntry of childEntries) {
    descriptors.push(...(await collectEntryFiles(childEntry, entryPath)));
  }

  return descriptors;
}

export async function collectDroppedFiles(dataTransfer) {
  if (!dataTransfer) {
    return [];
  }

  const items = Array.from(dataTransfer.items ?? []).filter((item) => item?.kind === "file");

  if (items.length > 0) {
    const descriptors = [];
    let usedEntryApi = false;

    for (const item of items) {
      const entry = item.webkitGetAsEntry?.();
      if (entry) {
        usedEntryApi = true;
        descriptors.push(...(await collectEntryFiles(entry)));
        continue;
      }

      const descriptor = createFileDescriptor(item.getAsFile?.());
      if (descriptor) {
        descriptors.push(descriptor);
      }
    }

    if (usedEntryApi || descriptors.length > 0) {
      return descriptors;
    }
  }

  return Array.from(dataTransfer.files ?? [])
    .map((file) => createFileDescriptor(file))
    .filter(Boolean);
}
