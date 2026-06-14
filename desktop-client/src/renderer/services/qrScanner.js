let detectorSupportPromise = null;

export async function isQrCodeDetectionSupported() {
  return Boolean(await createQrCodeDetector());
}

export async function detectQrCode(source) {
  const detector = await createQrCodeDetector();
  if (!detector) {
    throw new Error("当前运行环境不支持二维码识别");
  }

  const results = await detector.detect(source);
  const payload = String(results?.[0]?.rawValue ?? "").trim();

  if (!payload) {
    throw new Error("未识别到二维码");
  }

  return payload;
}

export async function loadQrDetectableImage(file) {
  if (!(file instanceof Blob)) {
    throw new Error("无效的二维码图片文件");
  }

  if (typeof createImageBitmap === "function") {
    return createImageBitmap(file);
  }

  return loadImageElement(file);
}

async function createQrCodeDetector() {
  if (typeof window === "undefined" || typeof window.BarcodeDetector !== "function") {
    return null;
  }

  if (!detectorSupportPromise) {
    detectorSupportPromise = Promise.resolve()
      .then(async () => {
        if (typeof window.BarcodeDetector.getSupportedFormats === "function") {
          const formats = await window.BarcodeDetector.getSupportedFormats();
          if (!formats.includes("qr_code")) {
            return false;
          }
        }
        return true;
      })
      .catch(() => false);
  }

  const supported = await detectorSupportPromise;
  return supported ? new window.BarcodeDetector({ formats: ["qr_code"] }) : null;
}

function loadImageElement(file) {
  return new Promise((resolve, reject) => {
    const objectUrl = URL.createObjectURL(file);
    const image = new Image();

    image.onload = () => {
      URL.revokeObjectURL(objectUrl);
      resolve(image);
    };
    image.onerror = () => {
      URL.revokeObjectURL(objectUrl);
      reject(new Error("二维码图片加载失败"));
    };
    image.src = objectUrl;
  });
}
