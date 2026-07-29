# 基础镜像：预装 IntelliJ IDEA + LivePlugin + Xvfb
# 用于 Live Plugin CI 沙箱测试环境
FROM ubuntu:22.04

ARG IDEA_VERSION=2024.1.4
ARG IDEA_TYPE=IC
ARG JAVA_VERSION=17

ENV DEBIAN_FRONTEND=noninteractive
ENV IDEA_HOME=/opt/idea
ENV JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64
ENV DISPLAY=:99

# 安装基础依赖 + Xvfb + JDK + python3（用于脚本工具）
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
        python3 \
        python3-requests \
    && rm -rf /var/lib/apt/lists/*

# 下载并解压 IntelliJ IDEA Community Edition
RUN mkdir -p ${IDEA_HOME} \
    && IDEA_URL="https://download.jetbrains.com/idea/idea${IDEA_TYPE}-${IDEA_VERSION}.tar.gz" \
    && echo "Downloading IDEA from: ${IDEA_URL}" \
    && curl -L --retry 5 --retry-delay 10 --connect-timeout 30 -o /tmp/idea.tar.gz "${IDEA_URL}" \
    && tar xzf /tmp/idea.tar.gz -C ${IDEA_HOME} --strip-components=1 \
    && rm -f /tmp/idea.tar.gz \
    && echo "IDEA installed at ${IDEA_HOME}"

# 安装 LivePlugin
# 策略：尝试从 JetBrains Marketplace 获取最新版本，失败则使用 GitHub releases
COPY scripts/install-live-plugin.sh /tmp/install-live-plugin.sh
RUN chmod +x /tmp/install-live-plugin.sh \
    && /tmp/install-live-plugin.sh "${IDEA_HOME}" \
    && rm -f /tmp/install-live-plugin.sh

# 验证 LivePlugin 安装
RUN echo "Verifying LivePlugin installation..." \
    && find "${IDEA_HOME}/plugins" -maxdepth 2 -iname "*live*plugin*" -o -iname "LivePlugin" 2>/dev/null | head -5 \
    && echo "LivePlugin installation check complete"

# 预创建沙箱目录
RUN mkdir -p /opt/idea-sandbox/config \
             /opt/idea-sandbox/system \
             /opt/idea-sandbox/plugins \
             /opt/idea-sandbox/log \
             /workspace

# 配置 IDEA 启动时不显示提示、接受隐私政策
RUN mkdir -p /opt/idea-sandbox/config/options \
    && cat > /opt/idea-sandbox/config/options/other.xml << 'EOF'
<application>
  <component name="GeneralSettings">
    <option name="showTipsOnStartup" value="false" />
  </component>
  <component name="PrivacyPolicy">
    <option name="accepted" value="true" />
  </component>
</application>
EOF

# 配置 LivePlugin 启动时自动运行所有插件
RUN cat > /opt/idea-sandbox/config/options/live-plugin-settings.xml << 'EOF'
<application>
  <component name="LivePluginSettings">
    <option name="runAllPluginsOnStartup" value="true" />
    <option name="addLivePluginAndKotlinToClasspathOfAllPlugins" value="true" />
  </component>
</application>
EOF

ENV PATH="${IDEA_HOME}/bin:${JAVA_HOME}/bin:${PATH}"

# 验证安装：尝试获取 IDEA 版本信息
RUN ${IDEA_HOME}/bin/idea.sh --version || echo "IDEA version check (non-fatal): $(ls ${IDEA_HOME}/bin/)"

WORKDIR /workspace

CMD ["/bin/bash"]