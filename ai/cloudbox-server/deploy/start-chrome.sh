#!/bin/bash
# 云电脑的 Chromium(带 CDP 调试端口)。
#
# 关键:必须直接调 /usr/lib/chromium/chromium。Debian 的 /usr/bin/chromium 是一个
# shell 启动器,会把 --remote-debugging-port 吞掉 —— 浏览器能起、DevToolsActivePort
# 不生成,表现是 cloudbox 报「连不上调试端口」。
#
# profile 放 /data/home/cloudbox/chrome-profile(持久盘),不要放工作区:
# 一个 profile 几十 MB,混进会话目录会把工作区抽屉搞得没法看。
export DISPLAY=:1
exec /usr/lib/chromium/chromium \
  --remote-debugging-port=9222 \
  --remote-allow-origins=* \
  --no-first-run --no-default-browser-check --disable-gpu \
  --user-data-dir=/data/home/cloudbox/chrome-profile \
  --window-size=1280,800 about:blank
