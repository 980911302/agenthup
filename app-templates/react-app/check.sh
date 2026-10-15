#!/bin/sh
# 应用自检(平台文件,请勿修改)。
#
# 用法:
#   sh check.sh              静态自检(不需要安装依赖)
#   sh check.sh install      安装依赖(pnpm;有锁文件时按锁文件安装)
#   sh check.sh build [out]  静态自检 + 类型检查 + 构建(默认输出 dist/)
set -u

cd "$(dirname "$0")" || exit 1

fail() { printf '✗ %s\n' "$1" >&2; exit 1; }
pass() { printf '✓ %s\n' "$1"; }
has_node() { command -v node >/dev/null 2>&1; }
has_pnpm() { command -v pnpm >/dev/null 2>&1; }

static_check() {
  # 1) 必需文件
  [ -f index.html ] || fail "缺少 index.html(应用入口)"
  [ -f version.json ] || fail "缺少 version.json(每轮更新应用版本)"
  [ -f agenthub.app.json ] || fail "缺少 agenthub.app.json(平台运行期配置,不要删除)"
  [ -f package.json ] || fail "缺少 package.json"
  [ -f src/main.tsx ] || fail "缺少 src/main.tsx(Vite 入口)"
  pass "必需文件齐全"

  # 2) version.json 格式
  if has_node; then
    node -e '
      const fs = require("fs");
      const v = JSON.parse(fs.readFileSync("version.json", "utf8"));
      if (!v.name) throw new Error("缺少 name");
      if (!/^v?\d+\.\d+\.\d+$/.test(v.version || "")) throw new Error("version 需形如 1.0.0");
      if (!/^\d{4}-\d{2}-\d{2}$/.test(v.date || "")) throw new Error("date 需形如 2026-10-14");
    ' || fail "version.json 不合法:每轮交付前递增 version 并把 date 改为当天"
  else
    grep -Eq '"version"[[:space:]]*:[[:space:]]*"v?[0-9]+\.[0-9]+\.[0-9]+"' version.json \
      || fail "version.json 的 version 需形如 1.0.0(当前环境没有 node,只做粗验)"
  fi
  pass "version.json 合法"

  # 3) 禁止浏览器存储 API(运行环境不提供;排除依赖与产物目录)
  hits=$(grep -RnE 'localStorage|sessionStorage|indexedDB|document\.cookie' \
    --include='*.ts' --include='*.tsx' --include='*.html' \
    --exclude-dir=node_modules --exclude-dir=dist . 2>/dev/null || true)
  if [ -n "$hits" ]; then
    fail "禁止使用浏览器存储(localStorage/sessionStorage/indexedDB/cookie):
$hits"
  fi

  # 4) 禁止 / 开头的绝对路径资源(应用部署在子路径下)
  hits=$(grep -RnE '(src|href|action)="/|url\(/' --include='*.html' --include='*.css' \
    --exclude-dir=node_modules --exclude-dir=dist . 2>/dev/null || true)
  if [ -n "$hits" ]; then
    fail "禁止 / 开头的绝对路径,请改相对路径:
$hits"
  fi

  pass "静态检查通过"
}

case "${1:-}" in
  "")
    static_check
    printf '\n✓ 自检通过(未覆盖类型检查与构建,交付前请执行: sh check.sh build)\n'
    ;;
  install)
    has_pnpm || fail "未找到 pnpm,请先安装(pnpm 10)"
    pnpm install --frozen-lockfile 2>/dev/null || pnpm install
    pass "依赖安装完成"
    ;;
  build)
    static_check
    has_pnpm || fail "未找到 pnpm,请先执行: sh check.sh install"
    out="${2:-dist}"
    pnpm exec tsc --noEmit || fail "类型检查未通过,先修复类型错误"
    pnpm exec vite build --outDir "$out" || fail "构建失败"
    pass "构建完成: $out"
    ;;
  *)
    fail "未知参数: $1(用法: sh check.sh | sh check.sh install | sh check.sh build [out])"
    ;;
esac
