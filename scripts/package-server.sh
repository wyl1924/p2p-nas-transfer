#!/bin/sh
# Run pnpm build:web first, then VERSION=0.1.3 sh scripts/package-server.sh [output-directory]
set -eu

root=$(CDPATH='' cd "$(dirname "$0")/.." && pwd)
web="$root/desktop-client/dist"
out=${1:-"$root/dist/release"}
version=${VERSION:-dev}

if [ ! -f "$web/index.html" ]; then
  echo "Missing $web/index.html. Run pnpm build:web first." >&2
  exit 1
fi

mkdir -p "$out"
out=$(CDPATH='' cd "$out" && pwd)
work=$(mktemp -d "$out/.mohe-web.XXXXXXXX")
trap 'rm -rf "$work"' EXIT
trap 'exit 1' HUP INT TERM

# Stage one snapshot so all platforms serve the same web build.
export COPYFILE_DISABLE=1
cp -R "$web" "$work/web"
cd "$root/signal-server"
for target in linux/amd64 linux/arm64 darwin/amd64 darwin/arm64 windows/amd64; do
  os=${target%/*}
  arch=${target#*/}
  platform=$os
  binary=signal-server
  case "$os" in
    darwin) platform=macos ;;
    windows) binary=signal-server.exe ;;
  esac

  name="mohe-web-$platform-$arch"
  mkdir "$work/$name"
  cp "$root/docs/web-quickstart.md" "$work/$name/README.md"
  mv "$work/web" "$work/$name/web"
  CGO_ENABLED=0 GOOS="$os" GOARCH="$arch" go build -trimpath -buildvcs=false \
    -ldflags "-s -w -X main.version=$version" -o "$work/$name/$binary" ./cmd/server
  (cd "$work" && zip -Xqr "$name.zip" "$name" -x '*/.DS_Store' '*/._*')
  mv "$work/$name/web" "$work/web"
  mv "$work/$name.zip" "$out/"
  echo "$out/$name.zip"
done
