#!/bin/bash
# 让浏览器窗口正好放得下:Xvnc 默认屏(814x644)比窗口(1280x800)小,
# 窗口会被裁掉一截,面板「窗口」档只能看到左上角。
export DISPLAY=:1
sleep 4
xrandr --output VNC-0 --mode 1280x800 >/dev/null 2>&1 || true
id=$(xdotool search --onlyvisible --class chromium 2>/dev/null | head -1)
if [ -n "$id" ]; then
  xdotool windowmove "$id" 0 0 >/dev/null 2>&1 || true
  xdotool windowsize "$id" 1280 773 >/dev/null 2>&1 || true
fi
exit 0
