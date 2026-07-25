# 基础镜像：预装 IntelliJ IDEA + LivePlugin + Xvfb
# 用于 Live Plugin CI 沙箱测试环境
FROM ubuntu:22.04

ARG IDEA_VERSION=2024.1.4
ARG IDEA_TYPE=IC
ARG JAVA_VERSION=17
ARG LIVEPLUGIN_VERSION=0.9.0

ENV DEBIAN_FRONTEND=noninteractive
ENV IDEA_HOME=/opt/idea
ENV JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64
ENV DISPLAY=:99

# 安装基础依赖 + Xvfb + JDK
RUN apt-get update && apt-get install -y --no-install-recommends \
        xvfb \
        libxtst6 \
        libxrender1 \
        libxi6 \
        libfreetype6 \
        libxext6 \
        libxss1 \
        libgtk-3-0 \
        libgbm1 \
        libasound2 \
        openjdk-17-jdk \
        curl \
        unzip \
        ca-certificates \
        git \
    && rm -rf /var/lib/apt/lists/*

# 下载并解压 IntelliJ IDEA Community Edition
RUN mkdir -p ${IDEA_HOME} \
    && IDEA_URL="https://download.jetbrains.com/idea/idea${IDEA_TYPE}-${IDEA_VERSION}.tar.gz" \
    && curl -L --retry 3 --retry-delay 5 -o /tmp/idea.tar.gz "${IDEA_URL}" \
    && tar xzf /tmp/idea.tar.gz -C ${IDEA_HOME} --strip-components=1 \
    && rm -f /tmp/idea.tar.gz

# 安装 LivePlugin（从 JetBrains Marketplace，先通过 API 获取最新版本再下载）
RUN LIVEPLUGIN_UPDATE_ID=$(curl -s "https://plugins.jetbrains.com/api/plugins/7282/updates?size=1" | python3 -c "import sys,json; d=json.load(sys.stdin); print(d[0]['id'] if isinstance(d,list) and d else '')") \
    && echo "LivePlugin updateId: $LIVEPLUGIN_UPDATE_ID" \
    && curl -L --retry 3 --retry-delay 5 -o /tmp/live-plugin.zip "https://plugins.jetbrains.com/plugin/download?rel=true&updateId=${LIVEPLUGIN_UPDATE_ID}" \
    && unzip -q /tmp/live-plugin.zip -d ${IDEA_HOME}/plugins \
    && rm -f /tmp/live-plugin.zip

# 预创建沙箱目录
RUN mkdir -p /opt/idea-sandbox/config \
             /opt/idea-sandbox/system \
             /opt/idea-sandbox/plugins \
             /opt/idea-sandbox/log \
             /workspace

# 配置 LivePlugin 启动时自动运行所有插件
RUN mkdir -p /opt/idea-sandbox/config/options \
    && cat > /opt/idea-sandbox/config/options/other.xml << 'EOF'
<application>
  <component name="GeneralSettings">
    <option name="showTipsOnStartup" value="false" />
  </component>
  <component name="PrivacyPolicy">
    <option name="accepted" value="true" />
  </component>
  <component name="LivePluginSettings">
    <option name="runAllPluginsOnStartup" value="true" />
  </component>
</application>
EOF

ENV PATH="${IDEA_HOME}/bin:${JAVA_HOME}/bin:${PATH}"

# 验证安装
RUN ${IDEA_HOME}/bin/idea.sh --version || true

WORKDIR /workspace

CMD ["/bin/bash"]
