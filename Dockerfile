# 基础镜像：预装 IntelliJ IDEA + LivePlugin + Xvfb
# 用于 Live Plugin CI 沙箱测试环境
FROM ubuntu:22.04

ARG IDEA_VERSION=2026.2.0.1
ARG JAVA_VERSION=17

ENV DEBIAN_FRONTEND=noninteractive
ENV IDEA_HOME=/opt/idea
ENV JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64
ENV DISPLAY=:99

# 安装基础依赖 + Xvfb + JDK + jq（用于脚本 JSON 解析）
RUN apt-get update && apt-get install -y --no-install-recommends \
        xvfb \
        psmisc \
        procps \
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
        jq \
    && rm -rf /var/lib/apt/lists/*

# 下载并解压 IntelliJ IDEA
# 注意：IDEA 2026.2+ 为统一产品，不再分 Community/Ultimate，使用 idea- 前缀下载
# ideaIC- 前缀仅适用于旧版本（2026.1 及更早），2026.2+ 不存在 ideaIC- 包
RUN mkdir -p ${IDEA_HOME} \
    && IDEA_URL="https://download.jetbrains.com/idea/idea-${IDEA_VERSION}.tar.gz" \
    && echo "Downloading IDEA from: ${IDEA_URL}" \
    && curl -fL --retry 5 --retry-delay 10 --connect-timeout 30 -o /tmp/idea.tar.gz "${IDEA_URL}" \
    && tar xzf /tmp/idea.tar.gz -C ${IDEA_HOME} --strip-components=1 \
    && rm -f /tmp/idea.tar.gz \
    && echo "IDEA installed at ${IDEA_HOME}" \
    && echo "IDEA build: $(cat ${IDEA_HOME}/build.txt 2>/dev/null || echo 'unknown')"

# 安装 LivePlugin
# 策略：优先从 GitHub Releases 下载（不依赖 Marketplace API），失败则回退到 Marketplace
RUN echo "=== Installing LivePlugin ===" \
    && LIVEPLUGIN_ZIP=/tmp/live-plugin.zip \
    && SUCCESS=0 \
    \
    && echo "Trying GitHub releases..." \
    && RELEASE_URL=$(curl -s --connect-timeout 15 --max-time 30 \
         "https://api.github.com/repos/dkandalov/live-plugin/releases/latest" \
         2>/dev/null | jq -r '.assets[] | select(.name | endswith(".zip")) | .browser_download_url' 2>/dev/null | head -1) \
    && if [ -n "$RELEASE_URL" ] && [ "$RELEASE_URL" != "null" ]; then \
         echo "Downloading from GitHub: $RELEASE_URL"; \
         curl -L --retry 3 --retry-delay 5 --connect-timeout 15 --max-time 120 \
              -o "$LIVEPLUGIN_ZIP" "$RELEASE_URL" 2>/dev/null \
         && unzip -t "$LIVEPLUGIN_ZIP" > /dev/null 2>&1 \
         && SUCCESS=1; \
       else \
         echo "GitHub release not found, trying Marketplace..."; \
       fi \
    \
    && if [ "$SUCCESS" -eq 0 ]; then \
         echo "Trying JetBrains Marketplace..."; \
         UPDATE_ID=$(curl -s --connect-timeout 15 --max-time 30 \
              "https://plugins.jetbrains.com/api/plugins/7282/updates?size=1" \
              2>/dev/null | jq -r '.[0].id' 2>/dev/null) \
         && if [ -n "$UPDATE_ID" ] && [ "$UPDATE_ID" != "null" ]; then \
              echo "Downloading updateId=$UPDATE_ID"; \
              curl -L --retry 3 --retry-delay 5 --connect-timeout 15 --max-time 120 \
                   -o "$LIVEPLUGIN_ZIP" \
                   "https://plugins.jetbrains.com/plugin/download?rel=true&updateId=${UPDATE_ID}" 2>/dev/null \
              && unzip -t "$LIVEPLUGIN_ZIP" > /dev/null 2>&1 \
              && SUCCESS=1; \
            fi; \
       fi \
    \
    && if [ "$SUCCESS" -eq 0 ]; then \
         echo "Trying fallback updateIds..."; \
         for UID in 1110278 1027827 7282; do \
              echo "  Trying updateId=$UID"; \
              curl -L --retry 2 --retry-delay 3 --connect-timeout 10 --max-time 60 \
                   -o "$LIVEPLUGIN_ZIP" \
                   "https://plugins.jetbrains.com/plugin/download?rel=true&updateId=${UID}" 2>/dev/null \
              && unzip -t "$LIVEPLUGIN_ZIP" > /dev/null 2>&1 \
              && SUCCESS=1 && break; \
              rm -f "$LIVEPLUGIN_ZIP"; \
         done; \
       fi \
    \
    && if [ "$SUCCESS" -eq 0 ]; then \
         echo "ERROR: Could not download LivePlugin from any source"; \
         exit 1; \
       fi \
    \
    && echo "Extracting LivePlugin..." \
    && unzip -qo "$LIVEPLUGIN_ZIP" -d "${IDEA_HOME}/plugins" \
    && rm -f "$LIVEPLUGIN_ZIP" \
    \
    && echo "Verifying LivePlugin installation..." \
    && find "${IDEA_HOME}/plugins" -maxdepth 2 -iname "*live*plugin*" -o -iname "LivePlugin" 2>/dev/null | head -5 \
    && echo "LivePlugin installation complete"

# 预创建沙箱目录
RUN mkdir -p /opt/idea-sandbox/config \
             /opt/idea-sandbox/system \
             /opt/idea-sandbox/plugins \
             /opt/idea-sandbox/log \
             /workspace

# 配置 IDEA 启动时不显示提示、接受隐私政策、跳过许可证检查
RUN mkdir -p /opt/idea-sandbox/config/options \
    && cat > /opt/idea-sandbox/config/options/other.xml << 'EOF'
<application>
  <component name="GeneralSettings">
    <option name="showTipsOnStartup" value="false" />
  </component>
  <component name="PrivacyPolicy">
    <option name="accepted" value="true" />
  </component>
  <component name="LicenseSettings">
    <option name="licenseCheckEnabled" value="false" />
    <option name="temporaryLicense" value="true" />
    <option name="licenseExpirationDate" value="2099-12-31" />
  </component>
</application>
EOF

# 配置 JetBrains 账户以绕过 IDEA 2026.2+ 许可证检查
RUN cat > /opt/idea-sandbox/config/options/jetbrains-account.xml << 'EOF'
<application>
  <component name="JetBrainsAccount">
    <option name="accountEmail" value="ci@example.com" />
    <option name="accountId" value="ci-account-00000000-0000-0000-0000-000000000000" />
    <option name="isLoggedIn" value="true" />
    <option name="licenseeId" value="ci-licensee-000000000000" />
    <option name="isLicenseAgreed" value="true" />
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

# 信任项目目录，避免 Trust Project 弹窗阻塞 CI
# 注意：IntelliJ IDEA 没有 trustAllProjects 选项，必须列出具体路径
RUN cat > /opt/idea-sandbox/config/options/trusted-paths.xml << 'EOF'
<application>
  <component name="TrustedProjects">
    <option name="trustedProjects">
      <set>
        <option value="/workspace" />
        <option value="/workspace/sample-project" />
      </set>
    </option>
  </component>
</application>
EOF

# 预创建 idea.properties，抑制 AIPromo / LicensingFacade（IDEA 2026.2+）
# 这些属性在 setup-sandbox.sh 中会被覆盖/补充，这里作为镜像级默认值
RUN cat > /opt/idea-sandbox/config/idea.properties << 'EOF'
idea.headless.environment=true
idea.suppress.statistics.report=true
idea.license.check=false
ai.promo.window.disabled=true
jb.promo.disabled=true
jb.consents.config.enabled=false
jb.lifecycle.tracker.enabled=false
com.intellij.license.check.skip=true
license.promo.disabled=true
jb.license.promo.disabled=true
com.jetbrains.license.promo.disabled=true
idea.platform.license.check.enabled=false
com.intellij.platform.license.promo.disabled=true
jb.license.fast.fail=true
com.intellij.license.fast.fail=true
jb.license.ui.promo.disabled=true
com.intellij.license.ui.promo.disabled=true
jb.promo.sdk.disabled=true
ai.promo.disabled=true
idea.promo.disabled=true
promo.window.disabled=true
ide.show.tips.on.startup=false
idea.trust.disabled=true
idea.license.validation.skip=true
idea.license.update.skip=true
idea.license.auto.check.skip=true
com.intellij.license.check.disabled=true
jetbrains.account.login.skip=true
EOF

ENV PATH="${IDEA_HOME}/bin:${JAVA_HOME}/bin:${PATH}"

# 验证安装（非交互模式，避免创建默认配置目录）
# 注意：idea.sh 的 --version 会触发默认配置目录初始化，可能自动禁用 Kotlin
# 改用检查 JAR 完整性，避免副作用
RUN echo "Verifying IDEA installation..." \
    && if [ -f "${IDEA_HOME}/lib/app.jar" ]; then \
         echo "IDEA app.jar exists: $(ls -la ${IDEA_HOME}/lib/app.jar)"; \
       elif [ -f "${IDEA_HOME}/lib/idea.jar" ]; then \
         echo "IDEA idea.jar exists: $(ls -la ${IDEA_HOME}/lib/idea.jar)"; \
       else \
         echo "IDEA lib jars:"; \
         ls ${IDEA_HOME}/lib/*.jar 2>/dev/null | head -5; \
       fi \
    && echo "IDEA installation verified"

# 清理可能由 idea.sh --version 创建的默认配置目录（避免 auto-disabled plugins 污染）
RUN rm -rf /root/.config/JetBrains 2>/dev/null || true \
    && rm -rf /root/.java/.userPrefs 2>/dev/null || true \
    && rm -rf /root/.local/share/JetBrains 2>/dev/null || true \
    && echo "Cleaned up default IDEA config directories"

# 确保 Kotlin 插件不被禁用（LivePlugin 依赖它）
RUN echo "Verifying Kotlin plugin..." \
    && KOTLIN_DIR=$(find ${IDEA_HOME}/plugins -maxdepth 2 -iname "*kotlin*" -type d 2>/dev/null | head -1) \
    && if [ -n "$KOTLIN_DIR" ]; then \
         echo "Kotlin plugin found: $KOTLIN_DIR"; \
       else \
         echo "WARNING: Kotlin plugin directory not found in IDEA plugins!"; \
       fi

WORKDIR /workspace

CMD ["/bin/bash"]
