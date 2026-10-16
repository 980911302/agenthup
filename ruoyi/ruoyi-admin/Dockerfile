# 若依 AI 后端 Dockerfile
# Build context: 仓库根目录(需要 COPY ruoyi/ruoyi-admin/target/ruoyi-admin.jar)
# 构建示例:
#   docker build \
#     --build-arg HTTP_PROXY=http://host.docker.internal:7897 \
#     --build-arg HTTPS_PROXY=http://host.docker.internal:7897 \
#     --build-arg NO_PROXY=localhost,127.0.0.1,::1 \
#     -f ruoyi/ruoyi-admin/Dockerfile -t ruoyi-ai-backend:latest .

FROM eclipse-temurin:17-jre-jammy

LABEL maintainer="ruoyi-ai-agent"

ENV TZ=Asia/Shanghai \
    LANG=C.UTF-8 \
    JAVA_OPTS="-Xms512m -Xmx1024m -XX:+UseG1GC -Djava.security.egd=file:/dev/./urandom" \
    SPRING_PROFILES_ACTIVE="druid,prod" \
    PATH="/opt/nodejs/bin:$PATH" \
    PLAYWRIGHT_BROWSERS_PATH=/opt/ms-playwright \
    PLAYWRIGHT_DOWNLOAD_HOST=https://registry.npmmirror.com/-/binary/playwright \
    CHROMIUM_PATH=/usr/local/bin/chromium \
    PIP_NO_CACHE_DIR=1 \
    PIP_INDEX_URL=https://pypi.tuna.tsinghua.edu.cn/simple \
    NPM_CONFIG_REGISTRY=https://registry.npmmirror.com \
    DEBIAN_FRONTEND=noninteractive

WORKDIR /app

# ------------------------------------------------------------
# 构建期代理(必须传,原因见下)
#
# 这台机器 macOS 系统代理开在 127.0.0.1:7897(Clash),但 Docker Desktop
# **没有**配代理(settings-store.json 无 proxy 键),所以:
#   - daemon 拉镜像/MCR 是裸连,MCR 直接 TLS handshake timeout;
#   - 构建容器的 apt 也是裸连,实测 apt-get update 单独要 195s。
# 构建时把代理注入进去后 apt-get update 降到 51s,且 MCR/GitHub 可达。
# Docker 会自动补齐 http_proxy/https_proxy 小写形式(BuildKit 对这几个预定义
# ARG 特殊处理,不会写进镜像 config)。
# NO_PROXY 一定要带上 ::1/localhost,否则容器内的健康检查会绕代理。
# ------------------------------------------------------------
ARG HTTP_PROXY
ARG HTTPS_PROXY
ARG NO_PROXY
ARG ALL_PROXY

# ============================================================
# 执行工具链
#
# ruoyi.ai.tool.exec-tools-mode=local 时,bash / 文件 / 截图工具跑在**本容器内**
# (mcp 模式才整体交给远端 tool-mcp-server)。所以本镜像必须自带工具链,
# 否则症状是:AI 找不到 node 只能往 /tmp 下 Node 硬扛,
# captureScreenshot 十几毫秒就报「沙箱未安装无头浏览器(chromium/chrome)」。
#
# ⚠️ 不要再挂一个与内置**同名**的远端 MCP server:ai_tool.tool_code 唯一键 +
#    last-write-wins 会把本地工具行改写成 MCP 行(tool_type=1 → 2),
#    工具于是悄悄跑到别的机器上执行,而工作区抽屉仍读本地 ——
#    两边看到的根本不是同一个工作区。详见 ai/tool-mcp-server/README.md §集成主应用。
# ============================================================

# apt 走国内源 + 强制 IPv4。
# 换源:base 是 arm64,默认 ports.ubuntu.com 单线程仅 66 kB/s。
# ForceIPv4:容器带宽其实有 20 MB/s,但每条请求要等 ~10s(IPv6 探测超时后回退),
# apt 全链几百次请求,叠加起来就是几十分钟。同时收敛索引源到 4 条。
RUN set -eux; \
    printf 'Acquire::ForceIPv4 "true";\nAcquire::Retries "3";\nAcquire::http::Timeout "60";\nAcquire::https::Timeout "60";\nAcquire::Languages "none";\n' > /etc/apt/apt.conf.d/99network; \
    printf '%s\n' \
      'deb https://mirrors.aliyun.com/ubuntu-ports jammy main universe' \
      'deb https://mirrors.aliyun.com/ubuntu-ports jammy-updates main universe' \
      'deb https://mirrors.aliyun.com/ubuntu-ports jammy-security main universe' \
      > /etc/apt/sources.list; \
    rm -f /etc/apt/sources.list.d/*; \
    apt-get update; \
    apt-get install -y --no-install-recommends \
      ca-certificates curl wget gnupg git unzip zip xz-utils file \
      fonts-noto-cjk fonts-noto-color-emoji \
      python3 python3-pip python3-venv poppler-utils \
      tesseract-ocr tesseract-ocr-chi-sim tesseract-ocr-eng; \
    rm -rf /var/lib/apt/lists/*

# Node.js 22 + pnpm。
# 应用模板 app-templates/react-app 要求 Node >= 20.19,自检脚本 check.sh 走 pnpm。
# 走阿里云的 nodejs-release 发行包,不引 NodeSource 的境外 apt 源。
ARG NODE_VERSION=22.11.0
RUN set -eux; \
    arch="$(dpkg --print-architecture)"; \
    case "$arch" in \
      amd64) narch=x64 ;; \
      arm64) narch=arm64 ;; \
      *) echo "✗ 不支持的架构: $arch"; exit 1 ;; \
    esac; \
    curl -fsSL "https://mirrors.aliyun.com/nodejs-release/v${NODE_VERSION}/node-v${NODE_VERSION}-linux-${narch}.tar.xz" -o /tmp/node.tar.xz; \
    mkdir -p /opt/nodejs; \
    tar -xJf /tmp/node.tar.xz -C /opt/nodejs --strip-components=1; \
    rm -f /tmp/node.tar.xz; \
    node -v; \
    npm i -g pnpm@10; \
    pnpm -v; \
    rm -rf /root/.npm

# Chromium + 浏览器系统依赖。
# Ubuntu 22.04 的 chromium-browser 只是 snap 壳,容器里装不起来;
# google-chrome-stable 没有 linux/arm64 版。所以用 Playwright 自带的 arm64 构建,
# 浏览器包走 npmmirror,系统依赖由 --with-deps 装。
# 软链成 chromium 挂上 PATH,供 ScreenshotToolCallback.resolveBrowser() 的 which 命中
# (同时保留 CHROMIUM_PATH 做双保险)。
# 注意取的是完整版 chrome(不是 headless_shell):调用方传 --headless=new。
RUN npm i -g playwright@latest \
 && playwright install --with-deps chromium \
 && CHROME_BIN="$(find "$PLAYWRIGHT_BROWSERS_PATH" -type f -path '*/chrome-linux/chrome' | head -1)" \
 && if [ -z "$CHROME_BIN" ]; then \
      echo "✗ 未找到 chromium 可执行文件,实际安装内容:"; \
      find "$PLAYWRIGHT_BROWSERS_PATH" -maxdepth 3; \
      exit 1; \
    fi \
 && ln -sf "$CHROME_BIN" /usr/local/bin/chromium \
 && chromium --version \
 && rm -rf /root/.npm

# 「通用文件处理」技能(ai_skill.skill_code='code')所需。
# 该技能规程写明「不安装依赖…除非用户已授权」,所以解析器必须预装进镜像:
#   python-docx / openpyxl / python-pptx  Office 三件套读写
#   PyMuPDF / pdfplumber / poppler-utils  文本型 PDF 读取
#   markitdown                            HTML/EPUB/邮件/音频转 Markdown
#   tesseract-ocr + chi-sim               扫描件 OCR(含简体中文)
# pip 走清华源(实测 20 MB/s),不走境外 PyPI。
#
# TODO(体积/时间):LibreOffice(--headless,版式保真转换 + 渲染检查)与 pandoc
# 未装,共约 350MB,本机 apt 取数只有 ~260 kB/s,单独补装要十几分钟。
# 技能里的「版式敏感文件渲染检查」在补装前无法完全满足。
RUN pip3 install --no-cache-dir \
      python-docx openpyxl python-pptx PyMuPDF pdfplumber \
      "markitdown[docx,pptx,xlsx,pdf]" \
 && ln -sf /usr/bin/python3 /usr/local/bin/python

# Spring Boot fat jar(由 mvn package 在 ruoyi/ruoyi-admin/target/ 下产出)
COPY ruoyi/ruoyi-admin/target/ruoyi-admin.jar /app/app.jar

EXPOSE 8080

# 用 sh -c 包裹,允许通过环境变量覆盖 JVM 参数和 profile
ENTRYPOINT ["sh", "-c", "java $JAVA_OPTS -jar /app/app.jar --spring.profiles.active=${SPRING_PROFILES_ACTIVE:-druid,prod}"]
