# 本地 Docker 版云电脑节点说明
#
# 一台容器里同时跑:Xvfb(:1, 1280x800)、openbox、Chromium(CDP 9222)、cloudbox-server(8091)。
# 面板直接指过来就能用(开发态见 desktop/vite.config.js 的 CLOUDBOX_ORIGIN):
#
#   cd desktop && CLOUDBOX_ORIGIN=http://localhost:8091 npm run dev
#
# 或者让 8280 那套 nginx 指过来:proxy_pass http://host.docker.internal:8091/;
#
# 和远端节点唯一的差别:这里没有 instabox 的桌面,display :1 就是一块干净的 Xvfb,
# 所以「窗口」档看到的是浏览器窗口本身,「桌面」档看到的是同一块屏(没有别的应用)。
