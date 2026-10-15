#!/bin/sh
# 应用模版打包:读清单 code/version → 跑 check.sh → 输出 zip(用于管理端上传)。
# 用法:sh app-templates/pack.sh [模版目录,默认 app-templates/react-app]
set -eu

ROOT_DIR=$(cd "$(dirname "$0")" && pwd)
TPL_DIR=${1:-"$ROOT_DIR/react-app"}
TPL_DIR=$(cd "$TPL_DIR" && pwd)

MANIFEST="$TPL_DIR/agenthub.template.json"
[ -f "$MANIFEST" ] || { echo "缺少清单: $MANIFEST" >&2; exit 1; }

CODE=$(sed -n 's/.*"code"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' "$MANIFEST" | head -1)
VERSION=$(sed -n 's/.*"version"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' "$MANIFEST" | head -1)
if [ -z "$CODE" ] || [ -z "$VERSION" ]; then
  echo "无法从清单解析 code/version: $MANIFEST" >&2
  exit 1
fi

echo "== 自检 =="
(cd "$TPL_DIR" && sh check.sh)

OUT_DIR="$ROOT_DIR/dist"
mkdir -p "$OUT_DIR"
OUT="$OUT_DIR/agenthub-template-$CODE-$VERSION.zip"
rm -f "$OUT"

# 在模版目录内打包,保证清单在 zip 根目录;排除本地产物(工作区不需要 .gitignore)
(cd "$TPL_DIR" && zip -rq "$OUT" . -x '*.DS_Store' '*.log' 'dist/*' 'node_modules/*' '.gitignore')

echo "== 打包完成 =="
echo "$OUT"
