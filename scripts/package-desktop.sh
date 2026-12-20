#!/usr/bin/env bash
# Run on macOS after pnpm install and pnpm build:web. Requires Node >= 22.12.
set -euo pipefail
cd "$(dirname "$0")/.."
if [[ $(uname -s) != Darwin ]]; then
  echo "Build on macOS for iconutil and codesign." >&2
  exit 1
fi
if ! grep -Fq 'src="./assets/' desktop-client/dist/index.html; then
  echo "Build the renderer first with pnpm build:web." >&2
  exit 1
fi

out=${1:-dist/release}
mkdir -p "$out"
out=$(cd "$out" && pwd)
work=$(mktemp -d "${TMPDIR:-/tmp}/mohe-desktop.XXXXXXXX")
trap 'rm -rf "$work"' EXIT

# Only the Electron main process imports the workspace package at runtime.
app="$work/app"
protocol="$app/node_modules/@p2p/shared-protocol"
mkdir -p "$protocol"
cp -R desktop-client/{dist,electron,package.json} "$app/"
cp -R packages/shared-protocol/{src,package.json} "$protocol/"

icon="$app/dist/logo-mohe-bear.png"
mkdir "$work/bear.iconset"
for size in 16 32 128 256 512; do
  base="$work/bear.iconset/icon_${size}x${size}"
  sips -Z "$size" "$icon" --out "$base.png" >/dev/null
  sips -Z "$((size * 2))" "$icon" --out "$base@2x.png" >/dev/null
done
iconutil -c icns "$work/bear.iconset" -o "$work/bear.icns"
pnpm --silent dlx png-to-ico@3.0.1 "$work/bear.iconset/icon_256x256.png" > "$work/bear.ico"

electron=$(node -p 'require("./desktop-client/node_modules/electron/package.json").version')
cache=${ELECTRON_ZIP_DIR:-"$HOME/Library/Caches/mohe-transfer"}
mkdir -p "$cache"
cache=$(cd "$cache" && pwd)
for target in darwin-arm64 darwin-x64 win32-x64 linux-x64; do
  file="electron-v$electron-$target.zip"
  sha=$(node -p 'require("./desktop-client/node_modules/electron/checksums.json")[process.argv[1]]' "$file")
  if [[ ! -f "$cache/$file" ]] || ! printf '%s  %s\n' "$sha" "$cache/$file" | shasum -a 256 -c -; then
    curl --fail --location --retry 3 --silent --show-error --output "$work/$file" \
      "https://github.com/electron/electron/releases/download/v$electron/$file"
    printf '%s  %s\n' "$sha" "$work/$file" | shasum -a 256 -c -
    mv "$work/$file" "$cache/$file"
  fi
done

package_app() {
  pnpm --package=@electron/packager@20.3.1 dlx electron-packager "$app" "$@" \
    --electron-version="$electron" --electron-zip-dir="$cache" \
    --out="$work/apps" --no-prune --asar
}
name=$(node -p 'require("./desktop-client/package.json").productName')
package_app --platform=darwin --arch=arm64,x64 --icon="$work/bear.icns" \
  --app-bundle-id=com.wyl1924.mohetransfer --app-category-type=public.app-category.utilities \
  --usage-description.Camera="使用摄像头扫描房间二维码。" \
  --usage-description.LocalNetwork="发现局域网内的设备并传输文件。"
package_app MoheTransfer --platform=win32,linux --arch=x64 --icon="$work/bear.ico" \
  --win32metadata.ProductName="$name" --win32metadata.FileDescription="$name" \
  --win32metadata.CompanyName=wyl1924

# macOS bsdtar preserves framework symlinks, executable bits and UTF-8 names.
archive() {
  local zipfile="mohe-desktop-$1.zip"
  (cd "$2" && /usr/bin/tar --no-mac-metadata -acf "$work/$zipfile" *)
  unzip -tq "$work/$zipfile"
  mv -f "$work/$zipfile" "$out/$zipfile"
}
for arch in arm64 x64; do
  dir="$work/apps/$name-darwin-$arch"
  codesign --force --deep --sign - "$dir/$name.app"
  codesign --verify --deep --strict "$dir/$name.app"
  archive "macos-$arch" "$dir"
done
archive windows-x64 "$work/apps/MoheTransfer-win32-x64"
archive linux-x64 "$work/apps/MoheTransfer-linux-x64"
