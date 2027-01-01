#!/usr/bin/env bash
# Builds the Rust core for Swift: the library of each target in one XCFramework, and the Swift
# that calls it. Brings in the texts and map styles of the Android app too.
# Usage: build_core.sh [--release] TARGET...
#   TARGET: aarch64-apple-darwin (this Mac, for the tests), aarch64-apple-ios (a phone) or
#   aarch64-apple-ios-sim (the simulator). A Mac is needed, Xcode only for what runs on iOS.
set -euo pipefail

profile=dev folder=debug
if [[ "${1:-}" == --release ]]; then
  profile=release folder=release
  shift
fi
if [[ $# -eq 0 ]]; then
  echo "Name at least one target, such as aarch64-apple-darwin" >&2
  exit 2
fi
# Looked at before anything is taken away.
for target in "$@"; do
  case "$target" in
    aarch64-apple-darwin | aarch64-apple-ios | aarch64-apple-ios-sim) ;;
    *)
      echo "Not a target of this app: $target" >&2
      exit 2
      ;;
  esac
done
if [[ -n "$(printf '%s\n' "$@" | sort | uniq -d)" ]]; then
  echo "Name each target once" >&2
  exit 2
fi

package="$(cd "$(dirname "$0")/../Core" && pwd)"
core="$(cd "$package/../../../core" && pwd)"
made="$package/build"
framework="$made/DrawnwayCoreFFI.xcframework"
export CARGO_TARGET_DIR="$core/target"
export IPHONEOS_DEPLOYMENT_TARGET=17.0 MACOSX_DEPLOYMENT_TARGET=14.0

"$package/../tools/share_resources.py"
cd "$core"
# The interface is read from a library for this machine, whatever the targets are.
cargo build --locked -p dw-ffi
rm -rf "$made"
mkdir -p "$made/headers" "$framework" "$package/Sources/DrawnwayCore"
cargo run --locked -p uniffi-bindgen -- generate target/debug/libdw_ffi.dylib \
  --language swift --no-format --out-dir "$made/swift"
mv "$made/swift/DrawnwayCore.swift" "$package/Sources/DrawnwayCore/"
mv "$made/swift/DrawnwayCoreFFI.h" "$made/headers/"
mv "$made/swift/DrawnwayCoreFFI.modulemap" "$made/headers/module.modulemap"

libraries=""
for target in "$@"; do
  variant=""
  case "$target" in
    aarch64-apple-darwin) platform=macos id=macos-arm64 ;;
    aarch64-apple-ios) platform=ios id=ios-arm64 ;;
    aarch64-apple-ios-sim)
      platform=ios id=ios-arm64-simulator
      variant="<key>SupportedPlatformVariant</key><string>simulator</string>"
      ;;
  esac
  # A static library is asked for here only, so that Android does not pay for one.
  cargo rustc --locked -p dw-ffi --lib --crate-type staticlib --profile "$profile" --target "$target"
  mkdir -p "$framework/$id"
  cp "target/$target/$folder/libdw_ffi.a" "$framework/$id/"
  cp -R "$made/headers" "$framework/$id/Headers"
  libraries+="<dict><key>LibraryIdentifier</key><string>$id</string>
<key>LibraryPath</key><string>libdw_ffi.a</string><key>HeadersPath</key><string>Headers</string>
<key>SupportedArchitectures</key><array><string>arm64</string></array>
<key>SupportedPlatform</key><string>$platform</string>$variant</dict>"
done

cat > "$framework/Info.plist" <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
<key>AvailableLibraries</key><array>$libraries</array>
<key>CFBundlePackageType</key><string>XFWK</string>
<key>XCFrameworkFormatVersion</key><string>1.0</string>
</dict></plist>
PLIST
plutil -lint -s "$framework/Info.plist"
echo "Built $framework"
