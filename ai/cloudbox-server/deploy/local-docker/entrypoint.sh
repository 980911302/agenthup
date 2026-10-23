#!/bin/bash
# 本地 Docker 版云电脑节点:Xvfb + openbox + Chromium(CDP 9222) + cloudbox-server(8091)
set -e

export DISPLAY=:1
mkdir -p /data/chrome-profile /data/workspace

# 容器重启后 /tmp 里的旧锁还在,不清掉 Xvfb 会拒绝启动(表现:chromium 报 Missing X server)
rm -f /tmp/.X1-lock /tmp/.X11-unix/X1

Xvfb :1 -screen 0 1280x800x24 -nolisten tcp >/tmp/xvfb.log 2>&1 &
for i in $(seq 1 50); do
  xdpyinfo -display :1 >/dev/null 2>&1 && break
  sleep 0.1
done

openbox >/tmp/openbox.log 2>&1 &
sleep 0.5

/usr/lib/chromium/chromium \
  --remote-debugging-port=9222 \
  --remote-debugging-address=0.0.0.0 \
  --remote-allow-origins=* \
  --no-sandbox --no-first-run --no-default-browser-check --disable-gpu \
  --user-data-dir=/data/chrome-profile \
  --window-size=1280,800 about:blank >/tmp/chromium.log 2>&1 &

for i in $(seq 1 100); do
  curl -sf http://127.0.0.1:9222/json/version >/dev/null && break
  sleep 0.2
done

exec java -jar /opt/cloudbox/app.jar
