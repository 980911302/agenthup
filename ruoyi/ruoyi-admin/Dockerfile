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
# 构建期代理(默认不要用,留作应急)
#
# 本 Dockerfile 已把 apt / npm / Playwright / pip 全指向国内源,构建**不需要代理**。
# 反而要注意:一旦设了 HTTP_PROXY,apt 打 mirrors.aliyun.com 也会被 Clash 绕到境外
# 再回来 —— 实测同一个 fonts-noto-cjk 包,直连 6.35 MB/s,走代理后整层要 530s。
# 所以下面的代理参数默认不传;只在需要访问境外(如 GitHub)时才用,
# 且务必把国内镜像加进 NO_PROXY:
#   docker build --build-arg HTTP_PROXY=http://host.docker.internal:7897 \
#                --build-arg HTTPS_PROXY=http://host.docker.internal:7897 \
#                --build-arg NO_PROXY=localhost,127.0.0.1,::1,mirrors.aliyun.com,registry.npmmirror.com,pypi.tuna.tsinghua.edu.cn ...
# Docker 会自动补齐 http_proxy/https_proxy 小写形式(BuildKit 对这几个
# 预定义 ARG 特殊处理,不会写进镜像 config)。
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

# 换国内 apt 源 + 修 Docker Desktop 的 DNS/IPv6 超时 + 基础工具 + 中文字体。
#
# 两个都必须做,否则 apt 会慢到离谱(实测 apt-get update 单独就要 195s):
#  1) 换源:base 是 arm64,默认指向 ports.ubuntu.com,单线程仅 66 kB/s。
#  2) ForceIPv4:容器带宽其实有 20 MB/s,但 apt 每个请求要等 ~10s ——
#     典型的 IPv6 可达性探测超时后回退 IPv4。apt 一条链上要做几百次请求,
#     乘以 10s 就是几十分钟。强制 IPv4 后请求回到毫秒级。
#     同时把索引源收敛到 4 条(原来 10 条 = 20 个索引文件),并关掉
#     Acquire::Languages(那条也会多拉一堆索引)。
#
# 字体同样不是可选项:缺 CJK 字体时 chromium 截图和 LibreOffice 渲染出的中文
# 全是方框,「渲染检查」等于没做。
RUN set -eux; \
    printf 'Acquire::ForceIPv4 "true";\nAcquire::Retries "3";\nAcquire::http::Timeout "30";\nAcquire::https::Timeout "30";\nAcquire::Languages "none";\n' > /etc/apt/apt.conf.d/99network; \
    printf '%s\n' \
      'deb https://mirrors.aliyun.com/ubuntu-ports jammy main universe' \
      'deb https://mirrors.aliyun.com/ubuntu-ports jammy-updates main universe' \
      'deb https://mirrors.aliyun.com/ubuntu-ports jammy-security main universe' \
      'deb https://mirrors.aliyun.com/ubuntu-ports jammy-backports main universe' \
      > /etc/apt/sources.list; \
    rm -f /etc/apt/sources.list.d/*; \
    apt-get update; \
    apt-get install -y --no-install-recommends \
      ca-certificates curl wget gnupg git unzip zip xz-utils file \
      fonts-noto-cjk fonts-noto-color-emoji; \
    rm -rf /var/lib/apt/lists/*

# Node.js 22 + pnpm。
#
# 应用模板 app-templates/react-app 要求 Node >= 20.19,自检脚本 check.sh 走 pnpm。
# 用阿里云的 nodejs-release 发行包直装,不再引 NodeSource 的 apt 源
# (那是境外主机,装了还得为它单开一条代理路径)。
#
# 装在 /opt/nodejs 并靠顶部的 ENV PATH 暴露,不做逐个软链 ——
# 只软链 node/npm/npx 的话,`npm i -g pnpm` 装出来的 pnpm 落在 /opt/nodejs/bin
# 而那个目录不在 PATH 上,下一步 `pnpm -v` 直接 exit 127。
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

# Chromium。
#
# 用 Playwright 自带的构建:产物节点是 arm64,google-chrome-stable 没有 Linux arm64 版,
# 而 Ubuntu 22.04 的 chromium-browser 只是个 snap 壳,容器内不可用。
# 浏览器包走 npmmirror(见 PLAYWRIGHT_DOWNLOAD_HOST),不然要下 190MB+。
# 软链成 chromium 挂上 PATH,供 ScreenshotToolCallback.resolveBrowser() 的 which 命中
# (也可用 CHROMIUM_PATH 指定,这里两者都给上做双保险)。
#
# 注意找的是 `*/chrome-linux/chrome`(完整 chromium),不是 `chromium_headless_shell-*`
# 里的 `headless_shell`:ScreenshotToolCallback 传的是 `--headless=new`,需要完整版。
# Playwright 升级会改目录名,所以不做硬编码,找不到就打印目录树直接失败,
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
#
# 该技能的规程写明「不安装依赖…除非用户已授权」,所以这些必须预装进镜像,
# 否则技能里那张工具对照表整列都落空:
#   python-docx / openpyxl / python-pptx  Office 三件套读写
#   PyMuPDF / pdfplumber / poppler-utils  文本型 PDF 读取
#   markitdown                            HTML/EPUB/邮件/音频统一转 Markdown
#   libreoffice --headless                版式保真转换 + 版式敏感文件的渲染检查
#   tesseract-ocr + chi-sim               扫描件 OCR(含简体中文)
# 刻意不装 Docling / Marker:会拉入 torch,镜像再涨 2~3GB,
# 而该技能的降级规则允许用 PyMuPDF / pdfplumber 顶上。
RUN apt-get update \
 && apt-get install -y --no-install-recommends \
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
