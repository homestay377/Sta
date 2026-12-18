#!/usr/bin/env bash
# ---------------------------------------------------------------------------
# 生成 release keystore 并写出 keystore.properties
#
# 用法：
#   bash scripts/make-keystore.sh                       # 默认 release.keystore / stockdesk
#   bash scripts/make-keystore.sh my.keystore myalias    # 自定义文件名与别名
#   STORE_PASS=xxx KEY_PASS=yyy bash scripts/make-keystore.sh
#
# 输密码时可改用环境变量，脚本里的默认值仅用于本地自测。
# ---------------------------------------------------------------------------
set -euo pipefail

KS=${1:-release.keystore}
ALIAS=${2:-stockdesk}

[ -f "$KS" ] && { echo "keystore 已存在：$KS"; exit 0; }

keytool -genkeypair -v -keystore "$KS" -alias "$ALIAS" \
  -keyalg RSA -keysize 2048 -validity 10000 \
  -storepass "${STORE_PASS:-changeit}" -keypass "${KEY_PASS:-changeit}" \
  -dname "CN=StockDesk, OU=Personal, O=Local, L=Local, ST=Local, C=CN"

cat > keystore.properties <<EOF
storeFile=$(pwd)/$KS
storePassword=${STORE_PASS:-changeit}
keyAlias=$ALIAS
keyPassword=${KEY_PASS:-changeit}
EOF

chmod 600 "$KS" keystore.properties 2>/dev/null || true
echo "已生成 $KS 与 keystore.properties"
echo "请把这两个文件备份到工程之外，丢失后将无法覆盖安装。"