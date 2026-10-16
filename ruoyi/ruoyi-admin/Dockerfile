# 若依 AI 后端 Dockerfile
# Build context: 仓库根目录(需要 COPY ruoyi/ruoyi-admin/target/ruoyi-admin.jar)
#
# 构建示例(ALIYUN_IP 用于把镜像域名钉进 /etc/hosts,见下方说明):
#   ALIYUN_IP=$(dscacheutil -q host -a name mirrors.aliyun.com | awk '/ip_address/{print $2; exit}')
#   docker build --build-arg ALIYUN_IP=$ALIYUN_IP \
#     -f ruoyi/ruoyi-admin/Dockerfile -t ruoyi-ai-backend:latest .

FROM eclipse-temurin:17-jre-jammy

LABEL maintainer="ruoyi-ai-agent"

ENV TZ=Asia/Shanghai \
    LANG=C.UTF-8 \
    JAVA_OPTS="-Xms512m -Xmx1024m -XX:+UseG1GC -Djava.security.egd=file:/dev/./urandom" \
    SPRING_PROFILES_ACTIVE="druid,prod" \
    PATH="/opt/nodejs/bin:$PATH" \
    PIP_NO_CACHE_DIR=1 \
    PIP_INDEX_URL=https://pypi.tuna.tsinghua.edu.cn/simple \
    NPM_CONFIG_REGISTRY=https://registry.npmmirror.com \
    PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD=1 \
    DEBIAN_FRONTEND=noninteractive

WORKDIR /app

# ============================================================
# 执行工具链
#
# ruoyi.ai.tool.exec-tools-mode=local 时,bash / 文件工具跑在**本容器内**
# (mcp 模式才整体交给远端 tool-mcp-server),所以镜像必须自带工具链。
#
# 不装 Chromium/Playwright:截图工具 captureScreenshot 已由
# ruoyi.ai.tool.screenshot-enabled=false 关闭(见 AgentContextFactory),
# 这个环境不需要无头浏览器。
#
# ⚠️ 不要再挂一个与内置**同名**的远端 MCP server:ai_tool.tool_code 唯一键 +
#    last-write-wins 会把本地工具行改写成 MCP 行(tool_type=1 → 2),
#    工具于是悄悄跑到别的机器上执行,而工作区抽屉仍读本地 ——
#    两边看到的根本不是同一个工作区。详见 ai/tool-mcp-server/README.md §集成主应用。
# ============================================================

# ------------------------------------------------------------
# 基础包 + 中文字体 + 「通用文件处理」技能的全部解析器
#
# 关键做法:**不用 apt 自己的下载器**。
# 本机实测 apt 下载只有 ~330 kB/s,而同一容器里 curl 单连接有 20 MB/s ——
# 差距来自 apt 每个包新建连接、各做一次 DNS。所以这里:
#   1) apt-get install --print-uris 只解析依赖闭包(纯本地计算,不下载);
#   2) 把拿到的 URL 交给 curl 并发下载(20 MB/s);
#   3) 最后 apt-get install 本地 .deb 完成安装(离线,apt 负责排序与校验)。
# 另外把镜像域名钉进 /etc/hosts:不钉的话 apt-get update 单独就要 195 秒。
# 注意 BuildKit 里 /etc/hosts 是**只读挂载**,不能在 RUN 里写,必须由构建命令传:
#   docker build --add-host mirrors.aliyun.com:$(dscacheutil -q host -a name mirrors.aliyun.com | awk '/ip_address/{print $2; exit}') ...
#
# 装的东西对应 ai_skill.skill_code='code'(通用文件处理)那张工具对照表:
#   python-docx / openpyxl / python-pptx  Office 三件套读写
#   PyMuPDF / pdfplumber / poppler-utils  文本型 PDF 读取
#   markitdown                            HTML/EPUB/邮件/音频转 Markdown
#   libreoffice --headless                版式保真转换 + 版式敏感文件渲染检查
#   tesseract-ocr + chi-sim               扫描件 OCR(含简体中文)
#   fonts-noto-cjk                        中文字体:缺了渲染检查全是方框
# ------------------------------------------------------------
RUN set -eux; \
    printf '%s\n' \
      'deb http://mirrors.aliyun.com/ubuntu-ports jammy main universe' \
      'deb http://mirrors.aliyun.com/ubuntu-ports jammy-updates main universe' \
      'deb http://mirrors.aliyun.com/ubuntu-ports jammy-security main universe' \
      > /etc/apt/sources.list; \
    rm -f /etc/apt/sources.list.d/*; \
    printf 'Acquire::Retries "3";\nAcquire::http::Timeout "120";\nAcquire::https::Timeout "120";\nAcquire::Languages "none";\n' > /etc/apt/apt.conf.d/99network; \
    apt-get update; \
    apt-get install -y --no-install-recommends --print-uris \
      ca-certificates curl wget gnupg git unzip zip xz-utils file \
      fonts-noto-cjk fonts-noto-color-emoji \
      python3 python3-pip python3-venv poppler-utils \
      tesseract-ocr tesseract-ocr-chi-sim tesseract-ocr-eng \
      libreoffice-writer libreoffice-calc libreoffice-impress pandoc \
      | grep -oE "'https?://[^']+'" | tr -d "'" > /tmp/urls; \
    echo "待下载 .deb 数量: $(wc -l < /tmp/urls)"; \
    mkdir -p /tmp/debs && cd /tmp/debs; \
    xargs -a /tmp/urls -n1 -P8 curl -fsSLO; \
    echo "已下载 .deb 体积: $(du -sh /tmp/debs | cut -f1)"; \
    apt-get install -y --no-install-recommends /tmp/debs/*.deb; \
    rm -rf /tmp/debs /tmp/urls /var/lib/apt/lists/*; \
    ln -sf /usr/bin/python3 /usr/local/bin/python; \
    python3 -V

# Node.js 22 + pnpm。
# 应用模板 app-templates/react-app 要求 Node >= 20.19,自检脚本 check.sh 走 pnpm。
# 发行包直接取 tarball(实测 7.7 秒),不引 NodeSource 的 apt 源。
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

# Python 侧解析器(走清华 PyPI,实测 20 MB/s)。
#
# 刻意排除两个包,不是漏装:它们的**原生扩展在本机的 Docker Desktop arm64 VM 上
# 会直接 SIGILL(退出码 132)**,Python 层连堆栈都来不及打。
# 根因是 VM 的 /proc/cpuinfo 报 `CPU part: 0x000`(未知 CPU),原生扩展做
# CPU 特性探测时拿到垃圾值,随后执行了本机不支持的指令:
#   markitdown → magika → onnxruntime          (报 Unknown CPU vendor 后崩)
#   pdfplumber → pdfminer.six → cryptography.hazmat.bindings
# 替代方案(技能规程本身允许缺失时降级):
#   HTML / EPUB / 邮件 → Markdown  用 pandoc(已装 2.9.2.1)
#   PDF 文本提取                    用 PyMuPDF,或 poppler 的 pdftotext(已装)
RUN pip3 install --no-cache-dir \
      python-docx openpyxl python-pptx PyMuPDF; \
    echo "--- 解析器自检 ---"; \
    for m in docx openpyxl pptx pymupdf; do \
      if python3 -c "import $m" 2>/dev/null; then echo "  ✓ $m"; else echo "  ✗ $m"; fi; \
    done; \
    for c in soffice tesseract pdftotext pandoc node pnpm; do \
      if command -v $c >/dev/null 2>&1; then echo "  ✓ $c"; else echo "  ✗ $c"; fi; \
    done; \
    echo "  中文字体数: $(fc-list :lang=zh | wc -l)"

# Spring Boot fat jar(由 mvn package 在 ruoyi/ruoyi-admin/target/ 下产出)
COPY ruoyi/ruoyi-admin/target/ruoyi-admin.jar /app/app.jar

EXPOSE 8080

# 用 sh -c 包裹,允许通过环境变量覆盖 JVM 参数和 profile
ENTRYPOINT ["sh", "-c", "java $JAVA_OPTS -jar /app/app.jar --spring.profiles.active=${SPRING_PROFILES_ACTIVE:-druid,prod}"]
