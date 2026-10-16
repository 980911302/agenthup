# 若依 AI 后端应用镜像
#
# JDK / Node / LibreOffice / tesseract / 中文字体 / Python 解析器 全部继承自
# ruoyi-ai-backend-base(见同目录 Dockerfile.base),这里只剩业务 jar。
# 这个文件每次提交都会重建,所以要尽量薄。
#
# 构建:
#   docker build -f ruoyi/ruoyi-admin/Dockerfile -t ruoyi-ai-backend:latest .
# 前置:ruoyi-ai-backend-base:1 已存在(见 Dockerfile.base 头部说明)。

ARG BASE_IMAGE=ruoyi-ai-backend-base:1
FROM ${BASE_IMAGE}

# Spring Boot fat jar(由 mvn package 在 ruoyi/ruoyi-admin/target/ 下产出)
COPY ruoyi/ruoyi-admin/target/ruoyi-admin.jar /app/app.jar

EXPOSE 8080

# 用 sh -c 包裹,允许通过环境变量覆盖 JVM 参数和 profile
ENTRYPOINT ["sh", "-c", "java $JAVA_OPTS -jar /app/app.jar --spring.profiles.active=${SPRING_PROFILES_ACTIVE:-druid,prod}"]
