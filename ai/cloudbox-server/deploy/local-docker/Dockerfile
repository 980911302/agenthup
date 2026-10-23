# 云电脑节点的本地 Docker 版(一台机器 = Xvfb + Chromium + cloudbox-server)
#
# 用途:不想连远端 VM、只想在本机验证面板(悬停/选中/真右键)时用。
# 构建上下文是 ai/cloudbox-server(要先 mvn package 出 jar):
#
#   mvn -pl ai/cloudbox-server -am package -DskipTests   # 仓库根
#   cd ai/cloudbox-server
#   docker build -f deploy/local-docker/Dockerfile -t cloudbox-server:local .
#   docker run -d --name cloudbox-local --restart unless-stopped \
#     -p 8091:8091 -p 9223:9222 cloudbox-server:local
#
# 基础镜像用 Debian 而不是 Ubuntu:eclipse-temurin 现在指向 Ubuntu 26.04,那里的
# chromium 是 snap 壳,--remote-debugging-port 会被吞掉(DevToolsActivePort 不生成)。
FROM debian:bookworm-slim

ENV DEBIAN_FRONTEND=noninteractive
RUN apt-get update && apt-get install -y --no-install-recommends \
        openjdk-17-jre-headless \
        chromium xvfb xdotool scrot x11-utils openbox \
        fonts-noto-cjk ca-certificates curl \
    && rm -rf /var/lib/apt/lists/*

# Debian 的 /usr/bin/chromium 是启动器,会把 --remote-debugging-port 吞掉 —— 必须用真实二进制
RUN test -x /usr/lib/chromium/chromium

COPY target/cloudbox-server.jar /opt/cloudbox/app.jar
COPY deploy/local-docker/entrypoint.sh /opt/cloudbox/entrypoint.sh
RUN chmod +x /opt/cloudbox/entrypoint.sh

ENV CLOUDBOX_WORKSPACE_ROOT=/data/workspace \
    CLOUDBOX_DISPLAY=:1 \
    CLOUDBOX_CDP_URL=http://127.0.0.1:9222

EXPOSE 8091 9222
ENTRYPOINT ["/opt/cloudbox/entrypoint.sh"]
