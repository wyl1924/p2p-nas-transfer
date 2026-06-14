const FORMAT_INFO_GENERATOR = 0x537;
const FORMAT_INFO_MASK = 0x5412;
const VERSION_INFO_GENERATOR = 0x1f25;
const PAD_CODEWORDS = [0xec, 0x11];
const PENALTY_N1 = 3;
const PENALTY_N2 = 3;
const PENALTY_N3 = 40;
const PENALTY_N4 = 10;
const LOW_ERROR_CORRECTION_FORMAT_BITS = 0x01;
const textEncoder = new TextEncoder();

const VERSION_CONFIGS = [
  null,
  {
    version: 1,
    dataCodewords: 19,
    eccCodewordsPerBlock: 7,
    numBlocks: 1,
    alignmentPatternCenters: [],
    byteCapacity: 17
  },
  {
    version: 2,
    dataCodewords: 34,
    eccCodewordsPerBlock: 10,
    numBlocks: 1,
    alignmentPatternCenters: [6, 18],
    byteCapacity: 32
  },
  {
    version: 3,
    dataCodewords: 55,
    eccCodewordsPerBlock: 15,
    numBlocks: 1,
    alignmentPatternCenters: [6, 22],
    byteCapacity: 53
  },
  {
    version: 4,
    dataCodewords: 80,
    eccCodewordsPerBlock: 20,
    numBlocks: 1,
    alignmentPatternCenters: [6, 26],
    byteCapacity: 78
  },
  {
    version: 5,
    dataCodewords: 108,
    eccCodewordsPerBlock: 26,
    numBlocks: 1,
    alignmentPatternCenters: [6, 30],
    byteCapacity: 106
  },
  {
    version: 6,
    dataCodewords: 136,
    eccCodewordsPerBlock: 18,
    numBlocks: 2,
    alignmentPatternCenters: [6, 34],
    byteCapacity: 134
  },
  {
    version: 7,
    dataCodewords: 156,
    eccCodewordsPerBlock: 20,
    numBlocks: 2,
    alignmentPatternCenters: [6, 22, 38],
    byteCapacity: 154
  },
  {
    version: 8,
    dataCodewords: 194,
    eccCodewordsPerBlock: 24,
    numBlocks: 2,
    alignmentPatternCenters: [6, 24, 42],
    byteCapacity: 192
  },
  {
    version: 9,
    dataCodewords: 232,
    eccCodewordsPerBlock: 30,
    numBlocks: 2,
    alignmentPatternCenters: [6, 26, 46],
    byteCapacity: 230
  },
  {
    version: 10,
    dataCodewords: 274,
    eccCodewordsPerBlock: 18,
    numBlocks: 4,
    alignmentPatternCenters: [6, 28, 50],
    byteCapacity: 271
  }
];

export const MAX_QR_PAYLOAD_BYTES =
  VERSION_CONFIGS[VERSION_CONFIGS.length - 1]?.byteCapacity ?? 0;

export function createQrCodeMatrix(text) {
  const bytes = textEncoder.encode(String(text ?? ""));
  if (bytes.length === 0) {
    throw new Error("二维码内容不能为空");
  }

  const versionConfig = selectVersionConfig(bytes.length);
  const dataCodewords = encodeBytesToCodewords(bytes, versionConfig);
  const allCodewords = addErrorCorrection(dataCodewords, versionConfig);

  return buildMaskedMatrix(versionConfig, allCodewords);
}

export function createQrCodeSvg(text, options = {}) {
  const {
    scale = 6,
    border = 3,
    darkColor = "#402d18",
    lightColor = "#fffdf8"
  } = options;

  const matrix = createQrCodeMatrix(text);
  const size = matrix.length;
  const viewBoxSize = size + border * 2;
  const path = buildSvgPath(matrix, border);

  return [
    `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 ${viewBoxSize} ${viewBoxSize}" width="${viewBoxSize * scale}" height="${viewBoxSize * scale}" shape-rendering="crispEdges">`,
    `<rect width="${viewBoxSize}" height="${viewBoxSize}" fill="${lightColor}"/>`,
    `<path d="${path}" fill="${darkColor}"/>`,
    "</svg>"
  ].join("");
}

function selectVersionConfig(byteLength) {
  for (const versionConfig of VERSION_CONFIGS.slice(1)) {
    if (byteLength <= versionConfig.byteCapacity) {
      return versionConfig;
    }
  }

  throw new Error(`邀请串过长，当前二维码仅支持最多 ${MAX_QR_PAYLOAD_BYTES} 字节的载荷`);
}

function encodeBytesToCodewords(bytes, versionConfig) {
  const bits = [];
  const charCountBitLength = versionConfig.version <= 9 ? 8 : 16;
  const totalBitLength = versionConfig.dataCodewords * 8;

  appendBits(bits, 0x4, 4);
  appendBits(bits, bytes.length, charCountBitLength);
  for (const byte of bytes) {
    appendBits(bits, byte, 8);
  }

  const terminatorBitLength = Math.min(4, Math.max(0, totalBitLength - bits.length));
  for (let i = 0; i < terminatorBitLength; i += 1) {
    bits.push(0);
  }

  while (bits.length % 8 !== 0) {
    bits.push(0);
  }

  let padIndex = 0;
  while (bits.length < totalBitLength) {
    appendBits(bits, PAD_CODEWORDS[padIndex % PAD_CODEWORDS.length], 8);
    padIndex += 1;
  }

  return bitsToCodewords(bits);
}

function addErrorCorrection(dataCodewords, versionConfig) {
  const eccCodewordsPerBlock = versionConfig.eccCodewordsPerBlock;
  const totalCodewords = versionConfig.dataCodewords + eccCodewordsPerBlock * versionConfig.numBlocks;
  const shortBlockLength = Math.floor(totalCodewords / versionConfig.numBlocks);
  const numLongBlocks = totalCodewords % versionConfig.numBlocks;
  const numShortBlocks = versionConfig.numBlocks - numLongBlocks;
  const shortDataLength = shortBlockLength - eccCodewordsPerBlock;
  const generator = computeReedSolomonGenerator(eccCodewordsPerBlock);
  const blocks = [];
  let offset = 0;

  for (let index = 0; index < versionConfig.numBlocks; index += 1) {
    const isLongBlock = index >= numShortBlocks;
    const dataLength = shortDataLength + (isLongBlock ? 1 : 0);
    const blockData = dataCodewords.slice(offset, offset + dataLength);
    const eccCodewords = computeReedSolomonRemainder(blockData, generator);
    blocks.push({
      data: blockData,
      ecc: eccCodewords
    });
    offset += dataLength;
  }

  const interleaved = [];
  const maxDataLength = Math.max(...blocks.map((block) => block.data.length));
  for (let index = 0; index < maxDataLength; index += 1) {
    for (const block of blocks) {
      if (index < block.data.length) {
        interleaved.push(block.data[index]);
      }
    }
  }

  for (let index = 0; index < eccCodewordsPerBlock; index += 1) {
    for (const block of blocks) {
      interleaved.push(block.ecc[index]);
    }
  }

  return interleaved;
}

function buildMaskedMatrix(versionConfig, codewords) {
  const size = versionConfig.version * 4 + 17;
  const base = createSquareMatrix(size, false);
  const isFunction = createSquareMatrix(size, false);

  drawFunctionPatterns(base, isFunction, versionConfig);
  drawCodewords(base, isFunction, codewords);
  if (versionConfig.version >= 7) {
    drawVersionInformation(base, isFunction, versionConfig.version);
  }

  let bestMask = 0;
  let bestPenalty = Number.POSITIVE_INFINITY;
  let bestMatrix = null;

  for (let mask = 0; mask < 8; mask += 1) {
    const candidate = cloneMatrix(base);
    applyMask(candidate, isFunction, mask);
    drawFormatInformation(candidate, isFunction, mask);

    const penalty = calculatePenalty(candidate);
    if (penalty < bestPenalty) {
      bestPenalty = penalty;
      bestMask = mask;
      bestMatrix = candidate;
    }
  }

  if (!bestMatrix) {
    throw new Error("二维码生成失败");
  }

  if (bestMask < 0) {
    throw new Error("二维码掩码选择失败");
  }

  return bestMatrix;
}

function drawFunctionPatterns(modules, isFunction, versionConfig) {
  const size = modules.length;
  drawFinderPattern(modules, isFunction, 0, 0);
  drawFinderPattern(modules, isFunction, size - 7, 0);
  drawFinderPattern(modules, isFunction, 0, size - 7);

  for (let index = 8; index < size - 8; index += 1) {
    const dark = index % 2 === 0;
    setFunctionModule(modules, isFunction, 6, index, dark);
    setFunctionModule(modules, isFunction, index, 6, dark);
  }

  for (const centerY of versionConfig.alignmentPatternCenters) {
    for (const centerX of versionConfig.alignmentPatternCenters) {
      const touchesTop = centerY === 6 && (centerX === 6 || centerX === size - 7);
      const touchesLeft = centerX === 6 && centerY === size - 7;
      if (touchesTop || touchesLeft) {
        continue;
      }
      drawAlignmentPattern(modules, isFunction, centerX, centerY);
    }
  }

  for (let index = 0; index <= 5; index += 1) {
    setFunctionModule(modules, isFunction, 8, index, false);
    setFunctionModule(modules, isFunction, index, 8, false);
  }
  setFunctionModule(modules, isFunction, 8, 7, false);
  setFunctionModule(modules, isFunction, 8, 8, false);
  setFunctionModule(modules, isFunction, 7, 8, false);
  for (let index = 9; index < 15; index += 1) {
    setFunctionModule(modules, isFunction, 14 - index, 8, false);
  }
  for (let index = 0; index < 8; index += 1) {
    setFunctionModule(modules, isFunction, size - 1 - index, 8, false);
  }
  for (let index = 8; index < 15; index += 1) {
    setFunctionModule(modules, isFunction, 8, size - 15 + index, false);
  }

  setFunctionModule(modules, isFunction, 8, size - 8, true);
}

function drawFinderPattern(modules, isFunction, startX, startY) {
  for (let y = -1; y <= 7; y += 1) {
    for (let x = -1; x <= 7; x += 1) {
      const targetX = startX + x;
      const targetY = startY + y;
      if (
        targetX < 0 ||
        targetX >= modules.length ||
        targetY < 0 ||
        targetY >= modules.length
      ) {
        continue;
      }

      const inOuter = x >= 0 && x <= 6 && y >= 0 && y <= 6;
      const onOuterRing = x === 0 || x === 6 || y === 0 || y === 6;
      const inInner = x >= 2 && x <= 4 && y >= 2 && y <= 4;
      setFunctionModule(modules, isFunction, targetX, targetY, inOuter && (onOuterRing || inInner));
    }
  }
}

function drawAlignmentPattern(modules, isFunction, centerX, centerY) {
  for (let y = -2; y <= 2; y += 1) {
    for (let x = -2; x <= 2; x += 1) {
      const distance = Math.max(Math.abs(x), Math.abs(y));
      setFunctionModule(
        modules,
        isFunction,
        centerX + x,
        centerY + y,
        distance !== 1
      );
    }
  }
}

function drawVersionInformation(modules, isFunction, version) {
  const size = modules.length;
  const bits = getVersionBits(version);

  for (let bitIndex = 0; bitIndex < 18; bitIndex += 1) {
    const bit = getBit(bits, bitIndex);
    const row = Math.floor(bitIndex / 3);
    const column = size - 11 + (bitIndex % 3);
    setFunctionModule(modules, isFunction, column, row, bit);
    setFunctionModule(modules, isFunction, row, column, bit);
  }
}

function drawCodewords(modules, isFunction, codewords) {
  const bits = [];
  for (const codeword of codewords) {
    appendBits(bits, codeword, 8);
  }

  let bitIndex = 0;
  let upward = true;

  for (let right = modules.length - 1; right >= 1; right -= 2) {
    if (right === 6) {
      right -= 1;
    }

    for (let offset = 0; offset < modules.length; offset += 1) {
      const y = upward ? modules.length - 1 - offset : offset;
      for (let dx = 0; dx < 2; dx += 1) {
        const x = right - dx;
        if (isFunction[y][x]) {
          continue;
        }

        modules[y][x] = bitIndex < bits.length ? bits[bitIndex] === 1 : false;
        bitIndex += 1;
      }
    }

    upward = !upward;
  }
}

function drawFormatInformation(modules, isFunction, mask) {
  const bits = getFormatBits(mask);
  const size = modules.length;

  for (let index = 0; index <= 5; index += 1) {
    setFunctionModule(modules, isFunction, 8, index, getBit(bits, index));
  }
  setFunctionModule(modules, isFunction, 8, 7, getBit(bits, 6));
  setFunctionModule(modules, isFunction, 8, 8, getBit(bits, 7));
  setFunctionModule(modules, isFunction, 7, 8, getBit(bits, 8));
  for (let index = 9; index < 15; index += 1) {
    setFunctionModule(modules, isFunction, 14 - index, 8, getBit(bits, index));
  }

  for (let index = 0; index < 8; index += 1) {
    setFunctionModule(modules, isFunction, size - 1 - index, 8, getBit(bits, index));
  }
  for (let index = 8; index < 15; index += 1) {
    setFunctionModule(modules, isFunction, 8, size - 15 + index, getBit(bits, index));
  }

  setFunctionModule(modules, isFunction, 8, size - 8, true);
}

function applyMask(modules, isFunction, mask) {
  for (let y = 0; y < modules.length; y += 1) {
    for (let x = 0; x < modules.length; x += 1) {
      if (!isFunction[y][x] && shouldInvertWithMask(mask, x, y)) {
        modules[y][x] = !modules[y][x];
      }
    }
  }
}

function shouldInvertWithMask(mask, x, y) {
  switch (mask) {
    case 0:
      return (x + y) % 2 === 0;
    case 1:
      return y % 2 === 0;
    case 2:
      return x % 3 === 0;
    case 3:
      return (x + y) % 3 === 0;
    case 4:
      return (Math.floor(y / 2) + Math.floor(x / 3)) % 2 === 0;
    case 5:
      return ((x * y) % 2) + ((x * y) % 3) === 0;
    case 6:
      return (((x * y) % 2) + ((x * y) % 3)) % 2 === 0;
    case 7:
      return ((((x + y) % 2) + ((x * y) % 3)) % 2) === 0;
    default:
      throw new Error(`unsupported QR mask ${mask}`);
  }
}

function calculatePenalty(modules) {
  const size = modules.length;
  let penalty = 0;

  for (let y = 0; y < size; y += 1) {
    penalty += calculateRunPenalty(modules[y]);
    penalty += calculateFinderPatternPenalty(modules[y]);
  }

  for (let x = 0; x < size; x += 1) {
    const column = [];
    for (let y = 0; y < size; y += 1) {
      column.push(modules[y][x]);
    }
    penalty += calculateRunPenalty(column);
    penalty += calculateFinderPatternPenalty(column);
  }

  for (let y = 0; y < size - 1; y += 1) {
    for (let x = 0; x < size - 1; x += 1) {
      const color = modules[y][x];
      if (
        color === modules[y][x + 1] &&
        color === modules[y + 1][x] &&
        color === modules[y + 1][x + 1]
      ) {
        penalty += PENALTY_N2;
      }
    }
  }

  let darkCount = 0;
  for (const row of modules) {
    for (const dark of row) {
      if (dark) {
        darkCount += 1;
      }
    }
  }

  const totalModules = size * size;
  const darkPercent = (darkCount * 100) / totalModules;
  penalty += Math.floor(Math.abs(darkPercent - 50) / 5) * PENALTY_N4;

  return penalty;
}

function calculateRunPenalty(values) {
  let penalty = 0;
  let current = values[0];
  let runLength = 1;

  for (let index = 1; index < values.length; index += 1) {
    if (values[index] === current) {
      runLength += 1;
      continue;
    }

    if (runLength >= 5) {
      penalty += PENALTY_N1 + runLength - 5;
    }

    current = values[index];
    runLength = 1;
  }

  if (runLength >= 5) {
    penalty += PENALTY_N1 + runLength - 5;
  }

  return penalty;
}

function calculateFinderPatternPenalty(values) {
  const patternA = "10111010000";
  const patternB = "00001011101";
  const bitString = values.map((value) => (value ? "1" : "0")).join("");
  let penalty = 0;

  for (let index = 0; index <= bitString.length - 11; index += 1) {
    const window = bitString.slice(index, index + 11);
    if (window === patternA || window === patternB) {
      penalty += PENALTY_N3;
    }
  }

  return penalty;
}

function getFormatBits(mask) {
  const data = (LOW_ERROR_CORRECTION_FORMAT_BITS << 3) | mask;
  let remainder = data;

  for (let index = 0; index < 10; index += 1) {
    remainder = (remainder << 1) ^ (((remainder >>> 9) & 1) * FORMAT_INFO_GENERATOR);
  }

  return ((data << 10) | remainder) ^ FORMAT_INFO_MASK;
}

function getVersionBits(version) {
  let remainder = version;

  for (let index = 0; index < 12; index += 1) {
    remainder = (remainder << 1) ^ (((remainder >>> 11) & 1) * VERSION_INFO_GENERATOR);
  }

  return (version << 12) | remainder;
}

function computeReedSolomonGenerator(degree) {
  let generator = [1];
  let root = 1;

  for (let index = 0; index < degree; index += 1) {
    generator = multiplyPolynomials(generator, [1, root]);
    root = multiplyInGf256(root, 0x02);
  }

  return generator;
}

function computeReedSolomonRemainder(data, generator) {
  const remainder = new Array(generator.length - 1).fill(0);

  for (const codeword of data) {
    const factor = codeword ^ remainder[0];
    remainder.shift();
    remainder.push(0);

    for (let index = 0; index < remainder.length; index += 1) {
      remainder[index] ^= multiplyInGf256(generator[index + 1], factor);
    }
  }

  return remainder;
}

function multiplyPolynomials(left, right) {
  const result = new Array(left.length + right.length - 1).fill(0);

  for (let leftIndex = 0; leftIndex < left.length; leftIndex += 1) {
    for (let rightIndex = 0; rightIndex < right.length; rightIndex += 1) {
      result[leftIndex + rightIndex] ^= multiplyInGf256(left[leftIndex], right[rightIndex]);
    }
  }

  return result;
}

function multiplyInGf256(left, right) {
  let result = 0;
  let x = left;
  let y = right;

  while (y > 0) {
    if ((y & 1) !== 0) {
      result ^= x;
    }

    x <<= 1;
    if ((x & 0x100) !== 0) {
      x ^= 0x11d;
    }

    y >>>= 1;
  }

  return result;
}

function buildSvgPath(modules, border) {
  const commands = [];

  for (let y = 0; y < modules.length; y += 1) {
    let start = -1;
    for (let x = 0; x <= modules.length; x += 1) {
      const dark = x < modules.length && modules[y][x];
      if (dark && start < 0) {
        start = x;
      }
      if (!dark && start >= 0) {
        commands.push(`M${start + border},${y + border}h${x - start}v1H${start + border}z`);
        start = -1;
      }
    }
  }

  return commands.join("");
}

function appendBits(bits, value, length) {
  for (let shift = length - 1; shift >= 0; shift -= 1) {
    bits.push((value >>> shift) & 1);
  }
}

function bitsToCodewords(bits) {
  const codewords = [];

  for (let offset = 0; offset < bits.length; offset += 8) {
    let value = 0;
    for (let bitIndex = 0; bitIndex < 8; bitIndex += 1) {
      value = (value << 1) | bits[offset + bitIndex];
    }
    codewords.push(value);
  }

  return codewords;
}

function setFunctionModule(modules, isFunction, x, y, dark) {
  modules[y][x] = Boolean(dark);
  isFunction[y][x] = true;
}

function getBit(value, bitIndex) {
  return ((value >>> bitIndex) & 1) !== 0;
}

function cloneMatrix(matrix) {
  return matrix.map((row) => row.slice());
}

function createSquareMatrix(size, value) {
  return Array.from({ length: size }, () => Array.from({ length: size }, () => value));
}
