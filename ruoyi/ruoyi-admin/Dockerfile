# 若依 AI 后端 Dockerfile
# Build context: 仓库根目录(需要 COPY ruoyi/ruoyi-admin/target/ruoyi-admin.jar)
# 构建示例:
#   docker build -f ruoyi/ruoyi-admin/Dockerfile -t ruoyi-ai-backend:latest .

FROM eclipse-temurin:17-jre-jammy

LABEL maintainer="ruoyi-ai-agent"

ENV TZ=Asia/Shanghai \
    LANG=C.UTF-8 \
    JAVA_OPTS="-Xms512m -Xmx1024m -XX:+UseG1GC -Djava.security.egd=file:/dev/./urandom" \
    SPRING_PROFILES_ACTIVE="druid,prod" \
    PLAYWRIGHT_BROWSERS_PATH=/opt/ms-playwright \
    CHROMIUM_PATH=/usr/local/bin/chromium \
    PIP_NO_CACHE_DIR=1

WORKDIR /app

# ------------------------------------------------------------
# 构建期代理(可选,只在 build 阶段生效,不进运行镜像)
#
# 构建机直连 registry.npmjs.org 会超时(实测 20s 无响应),
# ports.ubuntu.com 也只有 ~46 kB/s。走宿主机的 Clash/mihomo:
#   docker build --build-arg HTTP_PROXY=http://host.docker.internal:7897 \
#                --build-arg HTTPS_PROXY=http://host.docker.internal:7897 \
#                --build-arg NO_PROXY=localhost,127.0.0.1,::1 ...
# BuildKit 对这几个预定义 ARG 有特殊处理,不会留在镜像 config 里。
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

# 基础工具 + 中文字体。
# 字体不是可选项:缺 CJK 字体时 chromium 截图和 LibreOffice 渲染出的中文全是方框,
# 「渲染检查」等于没做。
RUN apt-get update && apt-get install -y --no-install-recommends \
      ca-certificates curl wget gnupg git unzip zip xz-utils file \
      fonts-noto-cjk fonts-noto-color-emoji \
    && rm -rf /var/lib/apt/lists/*

# Node.js 22 + pnpm。
# 应用模板 app-templates/react-app 要求 Node >= 20.19,自检脚本 check.sh 走 pnpm。
RUN curl -fsSL https://deb.nodesource.com/setup_22.x | bash - \
 && apt-get install -y --no-install-recommends nodejs \
 && npm i -g pnpm@10 \
 && rm -rf /var/lib/apt/lists/* /root/.npm

# Chromium。
# 用 Playwright 自带的构建:产物节点是 arm64,google-chrome-stable 没有 Linux arm64 版,
# 而 Ubuntu 22.04 的 chromium-browser 只是个 snap 壳,容器内不可用。
# 软链成 chromium 挂上 PATH,供 ScreenshotToolCallback.resolveBrowser() 的 which 命中
# (也可用 CHROMIUM_PATH 指定,这里两者都给上做双保险)。
#
# 注意找的是 `*/chrome-linux/chrome`(完整 chromium),不是 `chromium_headless_shell-*`
# 里的 `headless_shell`:ScreenshotToolCallback 传的是 `--headless=new`,需要完整版。
# Playwright 版本升级会改目录名,所以这里不做硬编码,找不到就打印目录树直接失败,
# 而不是留个空软链到运行时才炸。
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

# 「通用文件处理」技能(ai_skill.skill_code='code')所需的解析器与渲染器。
# 该技能的规程写明「不安装依赖…除非用户已授权」,所以这些必须预装进镜像,
# 否则技能里那张工具对照表整列都落空:
#   python-docx / openpyxl / python-pptx  Office 三件套读写
#   PyMuPDF / pdfplumber / poppler-utils  文本型 PDF 读取
#   markitdown                            HTML/EPUB/邮件/音频统一转 Markdown
#   libreoffice --headless                版式保真转换 + 版式敏感文件的渲染检查
#   tesseract-ocr + chi-sim               扫描件 OCR(含简体中文)
# 刻意不装 Docling / Marker:会拉入 torch,镜像再涨 2~3GB,
# 而该技能的降级规则允许用 PyMuPDF / pdfplumber 顶上。
RUN apt-get update && apt-get install -y --no-install-recommends \
      python3 python3-pip python3-venv \
      poppler-utils pandoc \
      libreoffice-writer libreoffice-calc libreoffice-impress \
      tesseract-ocr tesseract-ocr-chi-sim tesseract-ocr-eng \
    && rm -rf /var/lib/apt/lists/* \
    && pip3 install --no-cache-dir \
         python-docx openpyxl python-pptx PyMuPDF pdfplumber \
         "markitdown[docx,pptx,xlsx,pdf]" \
    && ln -sf /usr/bin/python3 /usr/local/bin/python

# Spring Boot fat jar(由 mvn package 在 ruoyi/ruoyi-admin/target/ 下产出)
COPY ruoyi/ruoyi-admin/target/ruoyi-admin.jar /app/app.jar

EXPOSE 8080

# 用 sh -c 包裹,允许通过环境变量覆盖 JVM 参数和 profile
ENTRYPOINT ["sh", "-c", "java $JAVA_OPTS -jar /app/app.jar --spring.profiles.active=${SPRING_PROFILES_ACTIVE:-druid,prod}"]
