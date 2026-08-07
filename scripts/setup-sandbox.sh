#!/bin/bash
set -euo pipefail

# =========================================================================
# 日志埋点工具函数
# =========================================================================
ts() { date '+%Y-%m-%d %H:%M:%S'; }
log_step()  { echo "[$(ts)] [SETUP] === $1 ==="; }
log_info()  { echo "[$(ts)] [SETUP]   $1"; }
log_warn()  { echo "[$(ts)] [SETUP]   ⚠️  $1" >&2; }
log_error() { echo "[$(ts)] [SETUP]   ❌ $1" >&2; }
log_dump_file() {
    local label="$1" file="$2"
    if [ -f "$file" ]; then
        log_info "$label: $(wc -c < "$file") bytes, $(wc -l < "$file") lines"
    else
        log_warn "$label: file not found ($file)"
    fi
}
log_dump_dir() {
    local label="$1" dir="$2"
    if [ -d "$dir" ]; then
        log_info "$label: $(find "$dir" -maxdepth 1 | wc -l) entries"
    else
        log_warn "$label: directory not found ($dir)"
    fi
}

log_step "Setting up IDEA sandbox"

IDEA_HOME="${IDEA_HOME:-$HOME/idea}"
PLUGIN_PATH="${PLUGIN_PATH:-$(pwd)/concurrency-analyzer}"
SAMPLE_PROJECT="${SAMPLE_PROJECT:-$(pwd)/sample-project}"
SANDBOX_DIR="${SANDBOX_DIR:-$HOME/idea-sandbox}"

log_info "IDEA_HOME     = $IDEA_HOME"
log_info "PLUGIN_PATH   = $PLUGIN_PATH"
log_info "SAMPLE_PROJECT= $SAMPLE_PROJECT"
log_info "SANDBOX_DIR   = $SANDBOX_DIR"
log_info "GITHUB_WORKSPACE = ${GITHUB_WORKSPACE:-<not set>}"
log_info "HOME           = $HOME"
log_info "USER           = $(whoami)"
log_info "PWD            = $(pwd)"

# ---- 磁盘空间诊断 ----
log_step "Disk space before setup"
df -h / /opt /tmp 2>/dev/null || true
log_info "Memory: $(free -m 2>/dev/null | head -2 | tail -1 || true)"

# ---- 关键路径存在性检查 ----
log_step "Checking key paths"
for p in "$IDEA_HOME" "$IDEA_HOME/bin" "$PLUGIN_PATH" "$SAMPLE_PROJECT"; do
    if [ -e "$p" ]; then
        log_info "EXISTS: $p"
    else
        log_warn "MISSING: $p"
    fi
done

# ---- IDEA 安装目录内容 ----
if [ -d "$IDEA_HOME" ]; then
    log_info "IDEA_HOME contents:"
    ls -la "$IDEA_HOME/" 2>/dev/null | head -20 || true
    log_info "IDEA_HOME/bin contents:"
    ls -la "$IDEA_HOME/bin/" 2>/dev/null | head -20 || true
    log_info "IDEA_HOME/plugins contents:"
    ls -la "$IDEA_HOME/plugins/" 2>/dev/null | head -30 || true
fi

# ---- 创建 sandbox 目录 ----
log_step "Creating sandbox directories"
mkdir -p "$SANDBOX_DIR/config/options"
mkdir -p "$SANDBOX_DIR/config/live-plugins"
mkdir -p "$SANDBOX_DIR/system"
mkdir -p "$SANDBOX_DIR/plugins"
mkdir -p "$SANDBOX_DIR/log"
log_info "Sandbox directories created"

# 将 LivePlugin 从 IDEA 安装目录复制到 sandbox plugins 目录
# IDEA 通过 -Didea.plugins.path 指向 sandbox，需要在此处能找到 LivePlugin
log_step "Copying LivePlugin to sandbox plugins"
if [ -d "$IDEA_HOME/plugins" ]; then
    for plugin_dir in "$IDEA_HOME/plugins"/*; do
        plugin_name=$(basename "$plugin_dir")
        if echo "$plugin_name" | grep -qi "live.*plugin\|liveplugin"; then
            log_info "Found LivePlugin: $plugin_dir"
            cp -r "$plugin_dir" "$SANDBOX_DIR/plugins/"
            log_info "Copied to sandbox: $SANDBOX_DIR/plugins/$plugin_name"
        fi
    done
else
    log_warn "IDEA_HOME/plugins not found, skipping LivePlugin copy"
fi

# 验证 LivePlugin 已复制到 sandbox
log_info "Verifying LivePlugin in sandbox plugins..."
if ls "$SANDBOX_DIR/plugins"/*/META-INF/plugin.xml 2>/dev/null | grep -qi live; then
    log_info "✅ LivePlugin found in sandbox"
else
    log_warn "LivePlugin may not be in sandbox plugins directory"
    ls -la "$SANDBOX_DIR/plugins/" 2>/dev/null || log_warn "(sandbox plugins dir is empty)"
fi

# LivePlugin 配置：启动时自动运行所有插件
log_step "Writing IDEA config files"
cat > "$SANDBOX_DIR/config/options/other.xml" << 'EOF'
<application>
  <component name="GeneralSettings">
    <option name="showTipsOnStartup" value="false" />
  </component>
  <component name="PrivacyPolicy">
    <option name="accepted" value="true" />
  </component>
</application>
EOF
log_dump_file "other.xml" "$SANDBOX_DIR/config/options/other.xml"

# ============================================================
# LivePlugin Settings: auto-run plugins on startup
# ============================================================
cat > "$SANDBOX_DIR/config/options/live-plugin-settings.xml" << 'EOF'
<application>
  <component name="LivePluginSettings">
    <option name="runAllPluginsOnStartup" value="true" />
    <option name="addLivePluginAndKotlinToClasspathOfAllPlugins" value="true" />
  </component>
</application>
EOF
log_dump_file "live-plugin-settings.xml" "$SANDBOX_DIR/config/options/live-plugin-settings.xml"

# ============================================================
# Deploy concurrency-analyzer plugin to sandbox
# ============================================================
log_step "Deploying concurrency-analyzer to sandbox"
PLUGIN_NAME="concurrency-analyzer"
TARGET_PLUGIN_DIR="$SANDBOX_DIR/config/live-plugins/$PLUGIN_NAME"
rm -rf "$TARGET_PLUGIN_DIR"
mkdir -p "$TARGET_PLUGIN_DIR"

log_info "Copying plugin files from $PLUGIN_PATH to $TARGET_PLUGIN_DIR"
if [ -d "$PLUGIN_PATH" ]; then
    log_dump_dir "Plugin source" "$PLUGIN_PATH"
    log_info "Plugin source files:"
    ls -la "$PLUGIN_PATH/"
    cp -r "$PLUGIN_PATH"/* "$TARGET_PLUGIN_DIR/"
    log_info "Plugin files copied to $TARGET_PLUGIN_DIR"
    log_dump_dir "Target plugin dir" "$TARGET_PLUGIN_DIR"
    ls -la "$TARGET_PLUGIN_DIR"
else
    log_error "Plugin path not found: $PLUGIN_PATH"
    exit 1
fi

# ---- 验证 plugin.kts ----
if [ -f "$TARGET_PLUGIN_DIR/plugin.kts" ]; then
    log_dump_file "plugin.kts" "$TARGET_PLUGIN_DIR/plugin.kts"
    log_info "plugin.kts first 10 lines:"
    head -10 "$TARGET_PLUGIN_DIR/plugin.kts" || true
else
    log_error "plugin.kts not found in $TARGET_PLUGIN_DIR"
    exit 1
fi

# ============================================================
# Create IDEA properties file for sandbox isolation
# ============================================================
log_step "Creating idea.properties"
cat > "$SANDBOX_DIR/config/idea.properties" << EOF
idea.config.path=$SANDBOX_DIR/config
idea.system.path=$SANDBOX_DIR/system
idea.plugins.path=$SANDBOX_DIR/plugins
idea.log.path=$SANDBOX_DIR/log

# Suppress AIPromo / LicensingFacade in headless CI (IDEA 2026.2+)
# These match the -D JVM arguments passed in run-headless-test.sh / run-integration-test.sh
idea.headless.environment=true
idea.suppress.statistics.report=true
idea.license.check=false
idea.trust.disabled=true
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
idea.license.validation.skip=true
idea.license.update.skip=true
idea.license.auto.check.skip=true
com.intellij.license.check.disabled=true
jetbrains.account.login.skip=true
EOF
log_info "idea.properties written:"
cat "$SANDBOX_DIR/config/idea.properties"

# ============================================================
# Disable non-essential plugins to speed up startup
# ============================================================
log_step "Disabling non-essential plugins"
mkdir -p "$SANDBOX_DIR/config"
cat > "$SANDBOX_DIR/config/disabled_plugins.txt" << 'EOF'
# Disable plugins that are not needed for CI testing to speed up startup
# NOTE: Kotlin is REQUIRED by LivePlugin to compile .kts plugin scripts
#       Maven is REQUIRED to import the sample-project for integration tests
org.jetbrains.plugins.github
org.jetbrains.plugins.gitlab
com.intellij.tasks
org.jetbrains.plugins.gradle
# Disable AI/ML-related plugins to prevent AIPromoWindowAdvisor from running
# (it blocks on LicensingFacade.getInstance() and causes test timeouts)
com.intellij.ml
com.intellij.ml.llm
com.jetbrains.ai
com.intellij.aibot
com.intellij.ai
# Disable License/Promo plugins (IDEA 2026.2+ moved AIPromoWindowStatistics
# and LicensingFacade into the license plugin, causing CI hangs)
com.intellij.license
com.jetbrains.license
com.intellij.licensing
# Disable consent/lifecycle trackers (network waits in headless CI)
com.intellij.jb.consents
com.intellij.consents
com.intellij.lifecycle.tracker
EOF

# ============================================================
# 自动扫描并禁用 AI / Assistant / Promo / License 相关插件
# 原因：headless 沙箱无许可证，AIPromoWindowAdvisor 会 await
#       LicensingFacade.getInstance() 长达 30s+，重试 5 次后
#       才放弃，把 180s 超时吃光，LivePlugin 没机会加载完成。
# 两步检测：
#   1) 目录名/id/name 关键字匹配（ai/assistant/promo/license/grazie/llm/fullline ...）
#   2) JAR 级扫描：直接检测包含 AIPromoWindowAdvisor / AIPromoUtil /
#      LicensingFacade 类的 JAR，定位其所属插件并禁用。这是 IDEA 2026.2+
#      最可靠的方式——AIPromo 类从 license 插件迁移到了 fullLine 等
#      插件的 llmInstaller.ui.promo2 包下，仅靠名字匹配会漏判。
# ============================================================
log_step "Auto-detecting AI/Assistant/Promo/License plugins to disable"

is_protected_plugin() {
    local pid="$1"
    echo "$pid" | grep -qiE "^(org\.jetbrains\.kotlin|org\.jetbrains\.maven|org\.jetbrains\.gradle|.*liveplugin.*|com\.intellij\.maven\.errorProne\.compiler|com\.intellij\.java|com\.intellij\.javascript|com\.intellij\.platform|com\.intellij\.ui)$"
}

is_already_disabled() {
    local pid="$1"
    grep -q "^${pid}$" "$SANDBOX_DIR/config/disabled_plugins.txt" 2>/dev/null
}

disable_plugin_by_id() {
    local pid="$1" reason="$2"
    if [ -z "$pid" ]; then return; fi
    if is_protected_plugin "$pid"; then
        log_info "  skip (protected): id=$pid reason=$reason"
        return
    fi
    if is_already_disabled "$pid"; then
        log_info "  already disabled: id=$pid ($reason)"
        return
    fi
    log_info "  disable: id=$pid ($reason)"
    echo "$pid" >> "$SANDBOX_DIR/config/disabled_plugins.txt"
    AI_HIT_COUNT=$((AI_HIT_COUNT + 1))
}

# ---- Pass 1: 关键字匹配 plugin.xml 的 <id>/<name> ----
AI_HIT_COUNT=0
KEYWORD_REGEX="(^|[._-])(ai|assistant|promo|grazie|code-with-me|license|llm|fullline|featuresTrainer)([._-]|$)|aiassistant|aipromo|licensingfacade|llminstaller"
while IFS= read -r xml; do
    [ -z "$xml" ] && continue
    plugin_id=$(grep -oE '<id>[^<]+</id>' "$xml" 2>/dev/null | head -1 | sed -E 's/<\/?id>//g')
    plugin_name=$(grep -oE '<name>[^<]+</name>' "$xml" 2>/dev/null | head -1 | sed -E 's/<\/?name>//g')
    plugin_dir_name=$(basename "$(dirname "$(dirname "$xml")")")
    combined="$plugin_id $plugin_name $plugin_dir_name"
    if echo "$combined" | grep -qiE "$KEYWORD_REGEX"; then
        disable_plugin_by_id "$plugin_id" "keyword-match(dir=$plugin_dir_name)"
    fi
done < <(find "$IDEA_HOME/plugins" -maxdepth 3 -name "plugin.xml" -path "*/META-INF/*" 2>/dev/null)

# ---- Pass 2: JAR 级扫描 — 直接按类定位包含阻塞类的插件 ----
# 这是 IDEA 2026.2+ 中最可靠的检测方式：
#   AIPromoWindowAdvisor / AIPromoUtil 可能位于 fullLine、featuresTrainer、
#   license 等不同插件中（不同版本包路径不同，如 llmInstaller.ui.promo2）。
# 通过扫描 JAR 中的类，直接定位所属插件并禁用。
# 注意：IDEA 2026.2+ 的 plugin.xml 可能嵌在 JAR 内部（META-INF/plugin.xml），
# 而不是作为独立文件存在。需要用 unzip -p 提取。
log_info "Scanning plugin JARs for AIPromo / LicensingFacade blocker classes..."
JAR_SCAN_HIT=0
# 要检测的"危险类"关键字（小写匹配）
BLOCKER_CLASS_PATTERN="aipromowindowadvisor|aipromowindowstatistics|aipromoutil|aipromolicensestatelistener|licensingfacade"
for jar in $(find "$IDEA_HOME/plugins" -name "*.jar" 2>/dev/null); do
    if unzip -l "$jar" 2>/dev/null | grep -qiE "$BLOCKER_CLASS_PATTERN"; then
        plugin_dir=$(basename "$(dirname "$(dirname "$jar")")")
        pid=""
        # 先尝试作为独立文件查找
        plugin_xml=$(find "$IDEA_HOME/plugins/$plugin_dir" -name "plugin.xml" -path "*/META-INF/*" 2>/dev/null | head -1)
        if [ -n "$plugin_xml" ] && [ -f "$plugin_xml" ]; then
            pid=$(grep -oE '<id>[^<]+</id>' "$plugin_xml" 2>/dev/null | head -1 | sed -E 's/<\/?id>//g')
        fi
        # 如果没找到，尝试从 JAR 内部提取 META-INF/plugin.xml
        if [ -z "$pid" ]; then
            plugin_xml_content=$(unzip -p "$jar" META-INF/plugin.xml 2>/dev/null)
            if [ -n "$plugin_xml_content" ]; then
                pid=$(echo "$plugin_xml_content" | grep -oE '<id>[^<]+</id>' 2>/dev/null | head -1 | sed -E 's/<\/?id>//g')
                if [ -n "$pid" ]; then
                    log_info "  Extracted plugin.xml from JAR: $jar  →  plugin_id=$pid"
                fi
            fi
        fi
        if [ -n "$pid" ]; then
            log_info "  HIT JAR: $jar  →  plugin_dir=$plugin_dir  plugin_id=$pid"
            disable_plugin_by_id "$pid" "jar-scan($plugin_dir)"
            JAR_SCAN_HIT=$((JAR_SCAN_HIT + 1))
        else
            log_warn "  HIT JAR but no plugin.xml found (external or inside JAR): $jar (plugin_dir=$plugin_dir)"
        fi
    fi
done
log_info "Pass1 keyword-disabled=$AI_HIT_COUNT  Pass2 jar-scan-disabled=$JAR_SCAN_HIT"

# 兜底：常见 AI / License / Promo 插件 id（防止扫描漏掉）
# IDEA 2026.2+ 把 AIPromo/LicensingFacade 分散在 com.intellij.license、
# fullLine、featuresTrainer 等插件中（不同版本路径不同）。
for fallback_id in \
    com.intellij.ai \
    com.intellij.aiAssistant \
    org.jetbrains.plugins.ai \
    com.jetbrains.ai \
    com.intellij.ml \
    com.intellij.ml.llm \
    com.intellij.aibot \
    com.intellij.license \
    com.jetbrains.license \
    com.intellij.licensing \
    com.intellij.license.ui.promo \
    com.intellij.platform.license \
    com.jetbrains.promo \
    com.intellij.promo \
    com.intellij.ai.promo \
    com.intellij.jb.consents \
    com.intellij.consents \
    com.intellij.lifecycle.tracker \
    com.intellij.fullLine \
    com.intellij.full.line \
    com.intellij.llmInstaller \
    com.intellij.featuresTrainer \
    com.intellij.features.trainer \
    com.jetbrains.grazie \
    com.intellij.grazie \
    com.intellij.codeWithMe \
    com.intellij.remote-dev-server; do
    if ! grep -q "^${fallback_id}$" "$SANDBOX_DIR/config/disabled_plugins.txt" 2>/dev/null; then
        echo "$fallback_id" >> "$SANDBOX_DIR/config/disabled_plugins.txt"
        log_info "  added fallback: $fallback_id"
    fi
done

log_dump_file "disabled_plugins.txt" "$SANDBOX_DIR/config/disabled_plugins.txt"

# ============================================================
# CRITICAL: Ensure Kotlin is NOT disabled from any source.
# IDEA may auto-disable plugins from previous runs or from the
# default config directory (~/.config/JetBrains). We explicitly
# clean all possible sources of disabled plugins.
# ============================================================
log_step "Ensuring Kotlin plugin is NOT disabled"
# Remove any Kotlin-related entries from disabled_plugins.txt
sed -i '/org\.jetbrains\.kotlin/d' "$SANDBOX_DIR/config/disabled_plugins.txt" 2>/dev/null || true
# Remove any auto-disabled plugins in the system directory
rm -f "$SANDBOX_DIR/system/disabled_plugins.txt" 2>/dev/null || true
# Clean any default IDEA config that might have auto-disabled plugins
rm -rf /root/.config/JetBrains 2>/dev/null || true
rm -rf /root/.java/.userPrefs 2>/dev/null || true
# Verify
log_info "Final disabled_plugins.txt content:"
cat "$SANDBOX_DIR/config/disabled_plugins.txt"
if grep -qi "^org\.jetbrains\.kotlin" "$SANDBOX_DIR/config/disabled_plugins.txt" 2>/dev/null; then
    log_error "Kotlin is still in disabled_plugins.txt!"
    exit 1
else
    log_info "OK: Kotlin is NOT in disabled_plugins.txt"
fi

# ============================================================
# Trust project directories to avoid "Trust Project" dialog blocking CI
# NOTE: IntelliJ IDEA does NOT have a "trustAllProjects" option.
# We must list specific paths. The -Didea.trust.disabled=true JVM arg
# is also passed at runtime as a fallback.
# ============================================================
log_step "Writing trusted-paths.xml"
cat > "$SANDBOX_DIR/config/options/trusted-paths.xml" << 'EOF'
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
log_dump_file "trusted-paths.xml" "$SANDBOX_DIR/config/options/trusted-paths.xml"

# ---- 配置 JetBrains 账户/许可证以绕过许可证检查 ----
# IDEA 2026.2+ 在打开项目时会检查许可证，如果没有有效许可证会触发 AIPromo。
# 通过创建一个最小化的 JetBrains 账户配置，可能绕过或跳过许可证检查。
log_step "Writing JetBrains account configuration"
mkdir -p "$SANDBOX_DIR/config/options"
cat > "$SANDBOX_DIR/config/options/jetbrains-account.xml" << 'XMLEOF'
<application>
  <component name="JetBrainsAccount">
    <option name="accountEmail" value="ci@example.com" />
    <option name="accountId" value="ci-account-00000000-0000-0000-0000-000000000000" />
    <option name="isLoggedIn" value="true" />
    <option name="licenseeId" value="ci-licensee-000000000000" />
    <option name="isLicenseAgreed" value="true" />
  </component>
</application>
XMLEOF

# 同时更新 other.xml 中的许可证相关设置
if [ -f "$SANDBOX_DIR/config/options/other.xml" ]; then
    log_info "Updating existing other.xml with license suppression settings"
else
    log_info "Creating new other.xml with license suppression settings"
fi
cat > "$SANDBOX_DIR/config/options/other.xml" << 'XMLEOF'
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
XMLEOF
log_dump_file "jetbrains-account.xml" "$SANDBOX_DIR/config/options/jetbrains-account.xml"
log_dump_file "other.xml" "$SANDBOX_DIR/config/options/other.xml"

# ---- 磁盘空间后诊断 ----
log_step "Disk space after setup"
df -h / /opt /tmp 2>/dev/null || true

log_step "Sandbox setup complete"
if [ -n "${GITHUB_ENV:-}" ]; then
    echo "SANDBOX_DIR=$SANDBOX_DIR" >> "$GITHUB_ENV"
    log_info "Wrote SANDBOX_DIR to GITHUB_ENV"
fi

log_step "Sandbox structure overview"
find "$SANDBOX_DIR" -maxdepth 4 -type f 2>/dev/null | sort | head -40 || true
log_info "Total files in sandbox: $(find "$SANDBOX_DIR" -type f 2>/dev/null | wc -l)"
log_info "Total dirs in sandbox:  $(find "$SANDBOX_DIR" -type d 2>/dev/null | wc -l)"
log_info "Sandbox disk usage: $(du -sh "$SANDBOX_DIR" 2>/dev/null | cut -f1 || true)"