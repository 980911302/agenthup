# 若依 AI 后端 Dockerfile
# Build context: 仓库根目录(需要 COPY ruoyi/ruoyi-admin/target/ruoyi-admin.jar)
# 构建示例:
#   docker build -f ruoyi/ruoyi-admin/Dockerfile -t ruoyi-ai-backend:latest .

# ============================================================
# 为什么用官方 Playwright 镜像做基座
#
# ruoyi.ai.tool.exec-tools-mode=local 时,bash / 文件 / 截图工具跑在**本容器内**
# (mcp 模式才整体交给远端 tool-mcp-server),所以镜像必须自带
# Node + 无头浏览器 + 浏览器系统依赖 + CJK 字体。
#
# 这些用 apt 手搓是错的路子,两个坑:
#  1) Ubuntu 22.04 的 chromium-browser 只是 snap 壳,容器里装不起来;
#     google-chrome-stable 没有 linux/arm64 版;
#  2) 本机 apt 取数实测只有 ~260 kB/s(同一台机器 curl 直连是 20 MB/s),
#     手搓 chromium 的 --with-deps + LibreOffice 光下载就要半小时以上。
#
# 官方 Playwright 镜像已经把 Chromium + 全部系统依赖 + Node.js + CJK 字体
# 在上游构建好了,直接当基座用;JRE 用多阶段从 temurin 原样拷过来。
# 结果:**整个镜像零 apt 下载**。
#
# ⚠️ 不要再挂一个与内置**同名**的远端 MCP server:ai_tool.tool_code 唯一键 +
#    last-write-wins 会把本地工具行改写成 MCP 行(tool_type=1 → 2),
#    工具于是悄悄跑到别的机器上执行,而工作区抽屉仍读本地 ——
#    两边看到的根本不是同一个工作区。详见 ai/tool-mcp-server/README.md §集成主应用。
# ============================================================

# 阶段一:只为了拿一份 JRE,不在这里做任何安装
FROM eclipse-temurin:17-jre-jammy AS jre

# 阶段二:官方 Playwright 镜像 = Node + Chromium + 系统依赖 + 字体
FROM mcr.microsoft.com/playwright:v1.49.1-jammy

LABEL maintainer="ruoyi-ai-agent"

COPY --from=jre /opt/java/openjdk /opt/java/openjdk

ENV TZ=Asia/Shanghai \
    LANG=C.UTF-8 \
    JAVA_HOME=/opt/java/openjdk \
    JAVA_OPTS="-Xms512m -Xmx1024m -XX:+UseG1GC -Djava.security.egd=file:/dev/./urandom" \
    SPRING_PROFILES_ACTIVE="druid,prod" \
    PLAYWRIGHT_BROWSERS_PATH=/ms-playwright \
    CHROMIUM_PATH=/usr/local/bin/chromium \
    NPM_CONFIG_REGISTRY=https://registry.npmmirror.com

ENV PATH="/opt/java/openjdk/bin:$PATH"

# pnpm:应用模板 app-templates/react-app 要求 Node >= 20.19,自检脚本 check.sh 走 pnpm。
# 走 npmmirror,registry.npmjs.org 直连会超时。
RUN npm i -g pnpm@10 && node -v && pnpm -v && rm -rf /root/.npm

# ScreenshotToolCallback.resolveBrowser() 用 CHROMIUM_PATH,再兜底 `which chromium`。
# Playwright 镜像把浏览器放在 /ms-playwright 但没有叫 chromium 的可执行文件在 PATH 上,
# 所以软链一个。注意取的是完整版 chromium 的 chrome(不是 headless_shell)——
# 调用方传的是 --headless=new。
RUN CHROME_BIN="$(find "$PLAYWRIGHT_BROWSERS_PATH" -type f -path '*/chrome-linux/chrome' | head -1)"; \
    if [ -z "$CHROME_BIN" ]; then \
      echo "✗ 未找到 chromium 可执行文件,实际安装内容:"; \
      find "$PLAYWRIGHT_BROWSERS_PATH" -maxdepth 3; \
      exit 1; \
    fi; \
    ln -sf "$CHROME_BIN" /usr/local/bin/chromium; \
    chromium --version; \
    echo "--- 中文字体检查(截图/LibreOffice 渲染都依赖)---"; \
    fc-list :lang=zh | head -3; \
    echo "zh 字体数: $(fc-list :lang=zh | wc -l)"

WORKDIR /app

# Spring Boot fat jar(由 mvn package 在 ruoyi/ruoyi-admin/target/ 下产出)
COPY ruoyi/ruoyi-admin/target/ruoyi-admin.jar /app/app.jar

EXPOSE 8080

# 用 sh -c 包裹,允许通过环境变量覆盖 JVM 参数和 profile
ENTRYPOINT ["sh", "-c", "java $JAVA_OPTS -jar /app/app.jar --spring.profiles.active=${SPRING_PROFILES_ACTIVE:-druid,prod}"]
