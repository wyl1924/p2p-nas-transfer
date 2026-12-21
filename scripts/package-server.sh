#!/bin/sh
# Run pnpm build:web first, then VERSION=0.1.3 sh scripts/package-server.sh [output-directory]
# For the separate Server 2008 R2 package, use Go 1.20.14 and --windows-2008r2.
set -eu

root=$(CDPATH='' cd "$(dirname "$0")/.." && pwd)
web="$root/desktop-client/dist"
targets="linux/amd64 linux/arm64 darwin/amd64 darwin/arm64 windows/amd64"
windows_platform=windows
guide="$root/docs/web-quickstart.md"
if [ "${1:-}" = "--windows-2008r2" ]; then
  shift
  # Pin only this opt-in build. A newer runtime can crash before main on NT 6.1.
  export GOWORK=off GOTOOLCHAIN=local GOAMD64=v1
  if [ "$(go env GOVERSION)" != "go1.20.14" ]; then
    echo "Server 2008 R2 requires Go 1.20.14 on PATH for this build." >&2
    exit 1
  fi
  targets=windows/amd64
  windows_platform=windows-2008r2
  guide="$root/docs/windows-2008r2.md"
fi
out=${1:-"$root/dist/release"}
version=${VERSION:-dev}
set --
if [ "$windows_platform" = windows-2008r2 ]; then
  set -- -modfile=windows-2008r2.mod
fi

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
for target in $targets; do
  os=${target%/*}
  arch=${target#*/}
  platform=$os
  binary=signal-server
  case "$os" in
    darwin) platform=macos ;;
    windows) platform=$windows_platform; binary=signal-server.exe ;;
  esac

  name="mohe-web-$platform-$arch"
  mkdir "$work/$name"
  cp "$guide" "$work/$name/README.md"
  if [ "$os" = windows ]; then
    awk '{ sub(/\r$/, ""); printf "%s\r\n", $0 }' "$root/scripts/start-windows.cmd" > "$work/$name/start.cmd"
  fi
  mv "$work/web" "$work/$name/web"
  CGO_ENABLED=0 GOOS="$os" GOARCH="$arch" go build "$@" -trimpath -buildvcs=false \
    -ldflags "-s -w -X main.version=$version" -o "$work/$name/$binary" ./cmd/server
  (cd "$work" && zip -Xqr "$name.zip" "$name" -x '*/.DS_Store' '*/._*')
  mv "$work/$name/web" "$work/web"
  mv "$work/$name.zip" "$out/"
  echo "$out/$name.zip"
done
