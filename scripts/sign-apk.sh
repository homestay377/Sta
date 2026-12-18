#!/usr/bin/env bash
# ---------------------------------------------------------------------------
# 对 release APK 做 zipalign + apksigner 签名 + 自检
#
# 用法：
#   bash scripts/sign-apk.sh
#   bash scripts/sign-apk.sh <unsigned.apk> <out.apk>
#
# 依赖：
#   $ANDROID_HOME/build-tools/<ver>/zipalign
#   $ANDROID_HOME/build-tools/<ver>/apksigner
#   keystore.properties（由 scripts/make-keystore.sh 生成）
# ---------------------------------------------------------------------------
set -euo pipefail

ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
cd "$ROOT"

UNSIGNED="${1:-app/build/outputs/apk/release/app-release-unsigned.apk}"
OUT="${2:-release/stockdesk-signed.apk}"
ALIGNED="app/build/outputs/apk/release/app-release-aligned.apk"

# ---- 定位 SDK -------------------------------------------------------------
if [ -z "${ANDROID_HOME:-}" ]; then
  if [ -n "${ANDROID_SDK_ROOT:-}" ]; then
    ANDROID_HOME="$ANDROID_SDK_ROOT"
  else
    for cand in "$HOME/Android/Sdk" "$HOME/Library/Android/sdk" "$HOME/Android/sdk" "/usr/lib/android-sdk" "/opt/android-sdk"; do
      if [ -d "$cand" ]; then ANDROID_HOME="$cand"; break; fi
    done
  fi
fi
if [ -z "${ANDROID_HOME:-}" ] || [ ! -d "$ANDROID_HOME" ]; then
  echo "错误：找不到 Android SDK，请设置 ANDROID_HOME" >&2
  exit 1
fi
export ANDROID_HOME

BT=$(ls -d "$ANDROID_HOME"/build-tools/* 2>/dev/null | sort -V | tail -n 1 || true)
if [ -z "$BT" ]; then
  echo "错误：$ANDROID_HOME/build-tools 下没有版本目录，请先安装 build-tools;35.0.0" >&2
  exit 1
fi

ZIPALIGN="$BT/zipalign"
APKSIGNER="$BT/apksigner"
[ -x "$ZIPALIGN" ] || { echo "错误：缺少 $ZIPALIGN" >&2; exit 1; }
[ -x "$APKSIGNER" ] || { echo "错误：缺少 $APKSIGNER" >&2; exit 1; }

# ---- 入参检查 -------------------------------------------------------------
if [ ! -f "$UNSIGNED" ]; then
  echo "错误：找不到未签名 APK：$UNSIGNED" >&2
  echo "先执行 ./gradlew assembleRelease 或 make release" >&2
  exit 1
fi

if [ ! -f keystore.properties ]; then
  echo "错误：缺少 keystore.properties" >&2
  echo "执行 bash scripts/make-keystore.sh 生成" >&2
  exit 1
fi

read_prop() {
  # 取 key=value 的 value 部分，允许值里含 = 与空格
  grep -E "^$1=" keystore.properties | head -n 1 | cut -d= -f2-
}

KS=$(read_prop storeFile)
STORE_PASS=$(read_prop storePassword)
ALIAS=$(read_prop keyAlias)
KEY_PASS=$(read_prop keyPassword)

if [ -z "$KS" ] || [ -z "$ALIAS" ] || [ -z "$STORE_PASS" ] || [ -z "$KEY_PASS" ]; then
  echo "错误：keystore.properties 字段不完整（storeFile/storePassword/keyAlias/keyPassword）" >&2
  exit 1
fi
[ -f "$KS" ] || { echo "错误：keystore 文件不存在：$KS" >&2; exit 1; }

mkdir -p release "$(dirname "$ALIGNED")"

# ---- 1. 对齐 --------------------------------------------------------------
echo "==> zipalign -p 4"
"$ZIPALIGN" -p -f 4 "$UNSIGNED" "$ALIGNED"
"$ZIPALIGN" -c -p 4 "$ALIGNED"
echo "    对齐校验通过"

# ---- 2. 签名 --------------------------------------------------------------
echo "==> apksigner sign"
"$APKSIGNER" sign \
  --ks "$KS" \
  --ks-key-alias "$ALIAS" \
  --ks-pass "pass:$STORE_PASS" \
  --key-pass "pass:$KEY_PASS" \
  --min-sdk-version 24 \
  --out "$OUT" \
  "$ALIGNED"

# ---- 3. 自检 --------------------------------------------------------------
echo "==> apksigner verify --print-certs"
"$APKSIGNER" verify --print-certs "$OUT"

echo ""
echo "签名完成：$OUT"
ls -l "$OUT"