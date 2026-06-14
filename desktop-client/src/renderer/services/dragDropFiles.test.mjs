import assert from "node:assert/strict";
import test from "node:test";

import { collectDroppedFiles } from "./dragDropFiles.js";

function createMockFile(name, relativePath = "") {
  return {
    name,
    webkitRelativePath: relativePath
  };
}

function createFileEntry(name, file = createMockFile(name)) {
  return {
    name,
    isFile: true,
    isDirectory: false,
    file(resolve) {
      resolve(file);
    }
  };
}

function createDirectoryEntry(name, childEntries = []) {
  return {
    name,
    isFile: false,
    isDirectory: true,
    createReader() {
      let consumed = false;

      return {
        readEntries(resolve) {
          if (consumed) {
            resolve([]);
            return;
          }

          consumed = true;
          resolve(childEntries);
        }
      };
    }
  };
}

test("collectDroppedFiles falls back to DataTransfer.files when no item metadata exists", async () => {
  const files = [
    createMockFile("notes.txt"),
    createMockFile("photo.jpg", "album/photo.jpg")
  ];

  const result = await collectDroppedFiles({
    files
  });

  assert.deepEqual(result, [
    {
      file: files[0],
      relativePath: "notes.txt"
    },
    {
      file: files[1],
      relativePath: "album/photo.jpg"
    }
  ]);
});

test("collectDroppedFiles expands dropped directories through the WebKit entry API", async () => {
  const coverFile = createMockFile("cover.png");
  const dayOneFile = createMockFile("day1.mov");
  const rootDirectory = createDirectoryEntry("trip", [
    createFileEntry("cover.png", coverFile),
    createDirectoryEntry("videos", [createFileEntry("day1.mov", dayOneFile)])
  ]);

  const result = await collectDroppedFiles({
    items: [
      {
        kind: "file",
        webkitGetAsEntry() {
          return rootDirectory;
        }
      }
    ]
  });

  assert.deepEqual(result, [
    {
      file: coverFile,
      relativePath: "trip/cover.png"
    },
    {
      file: dayOneFile,
      relativePath: "trip/videos/day1.mov"
    }
  ]);
});

test("collectDroppedFiles uses getAsFile when a dropped item has no entry API", async () => {
  const file = createMockFile("archive.zip");

  const result = await collectDroppedFiles({
    items: [
      {
        kind: "file",
        getAsFile() {
          return file;
        }
      }
    ]
  });

  assert.deepEqual(result, [
    {
      file,
      relativePath: "archive.zip"
    }
  ]);
});
