# ---------------------------------------------------------------------------
# StockDesk 构建入口
#
#   make sync-html   把 Download 下的单文件 HTML 复制进 app/src/main/assets
#   make debug       构建 debug APK，复制到 release/stockdesk-debug.apk
#   make release     构建 release APK → zipalign → apksigner 签名
#   make sign        只做对齐 + 签名（未签名 APK 已存在时）
#   make keystore    生成 release.keystore 与 keystore.properties
#   make clean       清构建目录与 release 产物
#   make dist        打 tar.gz 交付包
# ---------------------------------------------------------------------------

SHELL := /bin/bash
ROOT  := $(CURDIR)

# 源单文件工作台（改这个文件后必须 make sync-html 才会进包）
HTML_SRC ?= /storage/emulated/0/Download/stockdesk-inline.html
HTML_DST := app/src/main/assets/index.html

UNSIGNED  := app/build/outputs/apk/release/app-release-unsigned.apk
SIGNED    := release/stockdesk-signed.apk
DEBUG_APK := app/build/outputs/apk/debug/app-debug.apk
DEBUG_OUT := release/stockdesk-debug.apk

GRADLE := ./gradlew

.PHONY: all help sync-html debug release sign keystore clean dist check

all: release

help:
	@echo "make sync-html : 复制 $(HTML_SRC) -> $(HTML_DST) 并打印 md5"
	@echo "make debug     : ./gradlew assembleDebug -> $(DEBUG_OUT)"
	@echo "make release   : ./gradlew assembleRelease -> zipalign -> apksigner -> $(SIGNED)"
	@echo "make sign      : 只签名（跳过 Gradle）"
	@echo "make keystore  : 生成签名用 keystore"
	@echo "make clean     : 清理 app/build 与 release/"
	@echo "make dist      : tar -czf stockdesk-android.zip"

# ---------------------------------------------------------------------------
# HTML 同步：assets 是编译期打包，不 sync 就不会更新
# ---------------------------------------------------------------------------
sync-html:
	@if [ ! -f "$(HTML_SRC)" ]; then \
	  echo "错误：找不到源文件 $(HTML_SRC)"; \
	  exit 1; \
	fi
	@mkdir -p app/src/main/assets
	@cp -f "$(HTML_SRC)" "$(HTML_DST)"
	@echo "已复制：$(HTML_SRC)"
	@echo "     -> $(HTML_DST)"
	@if command -v md5sum >/dev/null 2>&1; then \
	  echo "md5 src: $$(md5sum "$(HTML_SRC)" | cut -d' ' -f1)"; \
	  echo "md5 dst: $$(md5sum "$(HTML_DST)" | cut -d' ' -f1)"; \
	elif command -v md5 >/dev/null 2>&1; then \
	  echo "md5 src: $$(md5 -q "$(HTML_SRC)")"; \
	  echo "md5 dst: $$(md5 -q "$(HTML_DST)")"; \
	else \
	  echo "（系统无 md5sum / md5，改用字节数校验）"; \
	fi
	@echo "src bytes: $$(wc -c < "$(HTML_SRC)")"
	@echo "dst bytes: $$(wc -c < "$(HTML_DST)")"

# ---------------------------------------------------------------------------
# Debug 构建
# ---------------------------------------------------------------------------
debug: sync-html
	$(GRADLE) assembleDebug
	@mkdir -p release
	@cp -f "$(DEBUG_APK)" "$(DEBUG_OUT)"
	@ls -l "$(DEBUG_OUT)"

# ---------------------------------------------------------------------------
# Release 构建 + 签名
# ---------------------------------------------------------------------------
release: sync-html
	$(GRADLE) assembleRelease
	@if [ ! -f keystore.properties ]; then \
	  echo "未找到 keystore.properties，自动生成……"; \
	  $(MAKE) keystore; \
	fi
	@$(MAKE) sign

sign:
	@bash scripts/sign-apk.sh "$(UNSIGNED)" "$(SIGNED)"

keystore:
	@bash scripts/make-keystore.sh

# ---------------------------------------------------------------------------
# 清理与打包
# ---------------------------------------------------------------------------
clean:
	@$(GRADLE) clean 2>/dev/null || true
	@rm -rf release app/build build .gradle

dist:
	@rm -f stockdesk-android.zip
	@cd .. && tar -czf stockdesk-android.zip stockdesk-android \
	  --exclude='stockdesk-android/.gradle' \
	  --exclude='stockdesk-android/build' \
	  --exclude='stockdesk-android/app/build' \
	  --exclude='stockdesk-android/release' \
	  --exclude='stockdesk-android/keystore.properties' \
	  --exclude='stockdesk-android/*.keystore'
	@ls -l ../stockdesk-android.zip

check:
	@echo "文件清单："
	@find . -type f -not -path './.gradle/*' -not -path './app/build/*' | sort
	@echo "---- assets 体积 ----"
	@wc -c "$(HTML_DST)" 2>/dev/null || echo "assets 缺失，请 make sync-html"