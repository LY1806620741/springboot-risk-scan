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

# ============================================================
# LivePlugin Settings: auto-run plugins on startup
# ============================================================
cat > "$SANDBOX_DIR/config/options/live-plugin-settings.xml" << 'EOF'
<application>
  <component name="LivePluginSettings">
    <!-- LivePlugin 0.11.0 使用 runAllPluginsOnIDEStartup（不是 runAllPluginsOnStartup）。
         该选项控制在 IDE 启动时自动执行 config/live-plugins 下的所有 plugin.kts。
         拼写错误会被静默忽略，导致 plugin.kts 从不执行，CI 必然超时。 -->
    <option name="runAllPluginsOnIDEStartup" value="true" />
    <option name="runProjectSpecificPlugins" value="true" />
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

# Verified properties known to work with IDEA headless mode:
idea.headless.environment=true
idea.suppress.statistics.report=true
idea.trust.disabled=true
ide.show.tips.on.startup=false
# License check suppression (may or may not be recognized, harmless if ignored):
idea.license.check=false
EOF
log_info "idea.properties written:"
cat "$SANDBOX_DIR/config/idea.properties"

# ============================================================
# Create idea.vmoptions for JVM-level headless configuration
# IDEA reads vmoptions at JVM startup, before idea.properties
# ============================================================
log_step "Creating idea.vmoptions"
cat > "$SANDBOX_DIR/config/idea.vmoptions" << EOF
-Didea.headless.environment=true
-Didea.suppress.statistics.report=true
-Didea.trust.disabled=true
-Dide.show.tips.on.startup=false
-Didea.license.check=false
-Djava.awt.headless=false
-Dfile.encoding=UTF-8
-XX:MaxHeapSize=2048m
-XX:SoftRefLRUPolicyMSPerMB=0
-Dsun.awt.disablegrab=true
# 禁用包含 AIPromo/LicensingFacade 的插件（即使 disabled_plugins.txt 不生效也能阻止加载）
# 同时禁用 trialPromotion.common 模块，避免 LicensingFacade 类加载导致 ClassNotFoundException
-Didea.plugins.disable=intellij.platform.trialPromotion.common,org.jetbrains.completion.full.line,org.jetbrains.completion.full.line.ja,org.jetbrains.completion.full.line.ko,org.jetbrains.completion.full.line.zh
EOF
log_dump_file "idea.vmoptions (sandbox)" "$SANDBOX_DIR/config/idea.vmoptions"

# 关键：idea.vmoptions 必须放在 JetBrains 配置目录下才能被 IDEA 自动读取
# 因为 -D 命令行参数在某些版本中可能被 idea.sh 过滤
# 这里将 vmoptions 也复制到 IDEA 已知的配置路径
JETBRAINS_CONFIG_DIR="$HOME/.config/JetBrains"
IDEA_CONFIG_VMOPTIONS=""
# 查找可能的 IDEA 配置目录（2026.2 版本号可能不同）
for candidate in "$JETBRAINS_CONFIG_DIR"/IntelliJIdea* "$JETBRAINS_CONFIG_DIR"/idea*; do
    if [ -d "$candidate" ]; then
        IDEA_CONFIG_VMOPTIONS="$candidate/idea.vmoptions"
        break
    fi
done
# 如果没有找到，创建通用位置
if [ -z "$IDEA_CONFIG_VMOPTIONS" ]; then
    mkdir -p "$JETBRAINS_CONFIG_DIR/IntelliJIdea2026.2"
    IDEA_CONFIG_VMOPTIONS="$JETBRAINS_CONFIG_DIR/IntelliJIdea2026.2/idea.vmoptions"
fi
cp "$SANDBOX_DIR/config/idea.vmoptions" "$IDEA_CONFIG_VMOPTIONS" 2>/dev/null || true
log_info "idea.vmoptions also placed at: $IDEA_CONFIG_VMOPTIONS"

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
    com.intellij.remote-dev-server \
    org.jetbrains.completion.full.line \
    org.jetbrains.completion.full.line.ja \
    org.jetbrains.completion.full.line.ko \
    org.jetbrains.completion.full.line.zh; do
    if ! grep -q "^${fallback_id}$" "$SANDBOX_DIR/config/disabled_plugins.txt" 2>/dev/null; then
        echo "$fallback_id" >> "$SANDBOX_DIR/config/disabled_plugins.txt"
        log_info "  added fallback: $fallback_id"
    fi
done

log_dump_file "disabled_plugins.txt" "$SANDBOX_DIR/config/disabled_plugins.txt"

# ============================================================
# CRITICAL: Patch JARs to remove AIPromo / LicensingFacade blocking classes
#
# Bug 修复记录：
#   1. META-INF/MANIFEST.MF 未从临时目录删除 → 导致 jar 重复 manifest 损坏
#   2. jar 命令未检查可用性 → CI 环境可能没有 JDK bin 在 PATH
#   3. 未处理嵌套 JAR → blocking classes 可能在 JAR 内部的 JAR 中
#   4. mktemp 模板错误 → SANDBOX_DIR 可能不存在导致 mktemp 失败
#   5. 无 fallback 机制 → jar 命令失败时直接放弃
# ============================================================
log_step "Patching JARs to remove blocking AIPromo/LicensingFacade classes"

# ---- 检查 JAR 处理工具可用性 ----
JAR_TOOL=""
if command -v jar >/dev/null 2>&1; then
    JAR_TOOL="jar"
    log_info "jar command found: $(which jar)"
elif [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/jar" ]; then
    JAR_TOOL="$JAVA_HOME/bin/jar"
    log_info "Using jar from JAVA_HOME: $JAR_TOOL"
else
    log_warn "jar command not found — will use zip if available"
fi

ZIP_TOOL=""
if command -v zip >/dev/null 2>&1; then
    ZIP_TOOL="zip"
    log_info "zip command found: $(which zip)"
fi

UNZIP_TOOL=""
if command -v unzip >/dev/null 2>&1; then
    UNZIP_TOOL="unzip"
    log_info "unzip command found: $(which unzip)"
fi

TIMEOUT_CMD=""
if command -v timeout >/dev/null 2>&1; then
    TIMEOUT_CMD="timeout"
    log_info "timeout command found: $(which timeout)"
fi

# 超时包装：如果 timeout 可用则使用，否则直接执行
run_with_timeout() {
    local sec="$1"; shift
    if [ -n "$TIMEOUT_CMD" ]; then
        "$TIMEOUT_CMD" "$sec" "$@"
    else
        "$@"
    fi
}

# ---- Pre-flight: 检查写权限和工具可用性 ----
log_info "Pre-flight checks for JAR patching..."
if [ ! -w "$IDEA_HOME" ]; then
    log_error "No write permission on IDEA_HOME ($IDEA_HOME) — cannot patch JARs"
    log_error "This is critical: without JAR patching, AIPromo will block IDEA startup"
    exit 1
fi

if [ -z "$JAR_TOOL" ] && [ -z "$ZIP_TOOL" ]; then
    log_error "Neither jar nor zip command is available — cannot patch JARs"
    log_error "Please ensure either JDK (jar) or zip is installed in the Docker image"
    exit 1
fi

log_info "Pre-flight OK: write access confirmed, tools available"
PATCH_COUNT=0
PATCH_DIR="$SANDBOX_DIR/patched-jars"
mkdir -p "$PATCH_DIR"

# 阻塞类关键字（小写匹配 JAR 内部的 .class 路径）
BLOCKER_PATTERNS=(
    "aipromowindowadvisor"
    "aipromowindowstatistics"
    "aipromoutil"
    "aipromolicensestatelistener"
    "licensingfacade"
    "licensefacade"
    "aipromowindowadvisorpreheat"
    "promo2"
    "llminstaller"
)

# 直接按已知类路径检查（比 grep 列表更快）
BLOCKER_CLASS_PATHS=(
    "com/intellij/license/ui/promo/AIPromoWindowAdvisor.class"
    "com/intellij/license/ui/promo/AIPromoWindowStatistics.class"
    "com/intellij/license/ui/promo/AIPromoUtil.class"
    "com/intellij/license/ui/promo/AIPromoLicenseStateListener.class"
    "com/intellij/license/LicensingFacade.class"
    "com/intellij/license/LicenseFacade.class"
    "com/intellij/ui/LicensingFacade.class"
    "com/intellij/llmInstaller/ui/promo2/AIPromoWindowAdvisorPreheat.class"
    "com/intellij/llmInstaller/pluginSync/LlmInstallerBackendApiProvider.class"
)

# 用于移除内部类的前缀列表（移除与此前缀匹配的所有文件）
BLOCKER_CLASS_PREFIXES=(
    "com/intellij/license/ui/promo/AIPromoWindowAdvisor"
    "com/intellij/license/ui/promo/AIPromoWindowStatistics"
    "com/intellij/license/ui/promo/AIPromoUtil"
    "com/intellij/license/ui/promo/AIPromoLicenseStateListener"
    "com/intellij/license/LicensingFacade"
    "com/intellij/license/LicenseFacade"
    "com/intellij/ui/LicensingFacade"
    "com/intellij/llmInstaller/ui/promo2/AIPromoWindowAdvisorPreheat"
    # 包级别前缀：移除整个包下的所有类（包括嵌套类）
    # 这些包中包含大量 blocker 类，仅列举部分类不够
    "com/intellij/llmInstaller"
    "com/intellij/license/ui/promo"
    "com/intellij/license/LicensingFacade"
)

# 搜索所有可能的 JAR 位置（含 IDEA 根目录和 boot 目录）
JAR_SEARCH_PATHS=(
    "$IDEA_HOME"
    "$IDEA_HOME/lib"
    "$IDEA_HOME/lib/boot"
    "$IDEA_HOME/plugins"
    "$IDEA_HOME/modules"
)

# ---- 诊断：列出所有 JAR 及其大小 ----
log_info "=== JAR inventory ==="
set +e
ALL_JARS=$(find "${JAR_SEARCH_PATHS[@]}" -maxdepth 3 -name "*.jar" 2>/dev/null | sort -u || true)
JAR_COUNT=0
LARGEST_JAR=""
LARGEST_SIZE=0
for j in $ALL_JARS; do
    JAR_COUNT=$((JAR_COUNT + 1))
    SIZE=$(wc -c < "$j" 2>/dev/null | tr -d '[:space:]' || echo "0")
    SIZE=${SIZE:-0}
    if ! [[ "$SIZE" =~ ^[0-9]+$ ]]; then
        SIZE=0
    fi
    SIZE_MB=$((SIZE / 1048576))
    if [ "$SIZE" -gt "$LARGEST_SIZE" ] 2>/dev/null; then
        LARGEST_SIZE=$SIZE
        LARGEST_JAR=$j
    fi
    if [ "$SIZE_MB" -gt 10 ] 2>/dev/null; then
        log_info "  LARGE JAR (${SIZE_MB} MB): $j"
    fi
done
log_info "Total JARs found: $JAR_COUNT"
if [ -n "$LARGEST_JAR" ]; then
    log_info "Largest JAR: $LARGEST_JAR ($((LARGEST_SIZE / 1048576)) MB)"
fi
set -e

# 辅助函数：检测 JAR 是否包含阻塞类
# 优先使用 unzip -p 直接检查特定路径（快），回退到列表 grep（慢）
jar_contains_blockers() {
    local jar="$1"
    local timeout_sec="${2:-30}"
    local jar_size
    jar_size=$(wc -c < "$jar" 2>/dev/null | tr -d '[:space:]' || true)
    jar_size=${jar_size:-0}
    if ! [[ "$jar_size" =~ ^[0-9]+$ ]]; then
        jar_size=0
    fi
    local jar_size_mb=$((jar_size / 1048576))

    # 大 JAR (>50MB)：先用直接路径检查
    if [ "$jar_size_mb" -gt 50 ] 2>/dev/null && [ -n "$UNZIP_TOOL" ]; then
        for class_path in "${BLOCKER_CLASS_PATHS[@]}"; do
            if run_with_timeout "$timeout_sec" "$UNZIP_TOOL" -p "$jar" "$class_path" > /dev/null 2>&1; then
                return 0
            fi
        done
        # 如果直接路径没找到，回退到列表 grep（加超时）
        for pattern in "${BLOCKER_PATTERNS[@]}"; do
            if run_with_timeout "$timeout_sec" sh -c "$UNZIP_TOOL -l '$jar' 2>/dev/null | grep -qi '$pattern'" 2>/dev/null; then
                return 0
            fi
        done
    else
        # 普通 JAR：直接用 grep 列表
        for pattern in "${BLOCKER_PATTERNS[@]}"; do
            if run_with_timeout "$timeout_sec" sh -c "$UNZIP_TOOL -l '$jar' 2>/dev/null | grep -qi '$pattern'" 2>/dev/null; then
                return 0
            fi
        done
    fi
    return 1
}

# 辅助函数：从 JAR 中移除匹配的类文件
patch_single_jar() {
    set +u
    local jar="$1"
    local jar_size
    jar_size=$(wc -c < "$jar" 2>/dev/null | tr -d '[:space:]' || true)
    jar_size=${jar_size:-0}
    if ! [[ "$jar_size" =~ ^[0-9]+$ ]]; then
        jar_size=0
    fi
    local jar_size_mb=$((jar_size / 1048576))
    local jar_basename
    jar_basename=$(basename "$jar")
    local backup_path="$PATCH_DIR/${jar_basename}.bak"
    local temp_dir
    temp_dir=$(mktemp -d /tmp/idea-jar-patch-XXXXXX) || return 1

    log_info "  Patching $jar (${jar_size_mb} MB)..."

    # 备份原始 JAR
    cp "$jar" "$backup_path" 2>/dev/null || { rm -rf "$temp_dir"; return 1; }

    # 解压 JAR（大 JAR 加超时）
    local extract_timeout=60
    [ "$jar_size_mb" -gt 100 ] 2>/dev/null && extract_timeout=120
    if ! run_with_timeout "$extract_timeout" $UNZIP_TOOL -qo "$jar" -d "$temp_dir" 2>/dev/null; then
        log_error "  Failed to extract $jar (timeout or corrupt)"
        cp "$backup_path" "$jar" 2>/dev/null || true
        rm -rf "$temp_dir"
        return 1
    fi

    # 收集要移除的类文件路径
    declare -A to_remove

    # 方式1: 通过 grep pattern 匹配
    for pattern in "${BLOCKER_PATTERNS[@]}"; do
        while IFS= read -r fs_entry; do
            [ -z "$fs_entry" ] && continue
            if [ -f "$temp_dir/$fs_entry" ]; then
                to_remove["$fs_entry"]=1
            fi
        done < <(run_with_timeout 30 $UNZIP_TOOL -l "$jar" 2>/dev/null | grep -i "$pattern" | awk '{print $NF}' || true)
    done

    # 方式2: 通过直接路径匹配
    for class_path in "${BLOCKER_CLASS_PATHS[@]}"; do
        local fs_entry="${class_path#/}"
        if [ -f "$temp_dir/$fs_entry" ]; then
            to_remove["$fs_entry"]=1
        fi
    done

    # 方式3: 通过前缀匹配（捕获内部类 $xxx.class）
    for prefix in "${BLOCKER_CLASS_PREFIXES[@]}"; do
        local prefix_dir
        prefix_dir=$(dirname "$temp_dir/$prefix")
        if [ -d "$prefix_dir" ]; then
            while IFS= read -r fs_entry; do
                [ -z "$fs_entry" ] && continue
                if [ -f "$temp_dir/$fs_entry" ]; then
                    to_remove["$fs_entry"]=1
                fi
            done < <(find "$temp_dir" -name "*.class" 2>/dev/null | grep "^${temp_dir}/${prefix}" | sed "s|$temp_dir/||" || true)
        fi
    done

    # 核心 JAR 保护：对 $IDEA_HOME/lib/ 和 $IDEA_HOME/modules/ 下的核心 JAR，
    # 不移除 LicensingFacade 及其内部类，因为 IDEA 核心（如 trialPromotion.common）
    # 依赖这些类，移除会导致 ClassNotFoundException 并使集成测试失败
    local is_core_jar=0
    local filtered_count=0
    case "$jar" in
        "$IDEA_HOME/lib/"*|"$IDEA_HOME/modules/"*) is_core_jar=1 ;;
    esac

    local removed_count=0
    for fs_entry in "${!to_remove[@]}"; do
        # 核心 JAR 保护：跳过 LicensingFacade 相关类
        if [ "$is_core_jar" -eq 1 ]; then
            if echo "$fs_entry" | grep -qi "licensingfacade\|licensefacade"; then
                filtered_count=$((filtered_count + 1))
                continue
            fi
        fi
        rm -f "$temp_dir/$fs_entry"
        removed_count=$((removed_count + 1))
    done

    if [ "$filtered_count" -gt 0 ]; then
        log_info "  Core JAR protection: kept $filtered_count LicensingFacade-related entries"
    fi

    if [ "$removed_count" -eq 0 ]; then
        log_info "  No blocking classes actually removed from $jar"
        rm -f "$backup_path" 2>/dev/null || true
        rm -rf "$temp_dir"
        return 0
    fi

    # --- 重新打包 ---
    local orig_manifest=""
    if [ -f "$temp_dir/META-INF/MANIFEST.MF" ]; then
        orig_manifest=$(mktemp /tmp/idea-manifest-XXXXXX)
        cp "$temp_dir/META-INF/MANIFEST.MF" "$orig_manifest"
        rm -f "$temp_dir/META-INF/MANIFEST.MF"
    fi

    local repack_success=0
    if [ -n "$JAR_TOOL" ] && [ -n "$orig_manifest" ] and [ -f "$orig_manifest" ]; then
        if "$JAR_TOOL" cfm "$jar" "$orig_manifest" -C "$temp_dir" . 2>/dev/null; then
            if "$JAR_TOOL" tf "$jar" > /dev/null 2>&1; then
                repack_success=1
                log_info "  Patched $jar: removed $removed_count classes (jar+manifest)"
            fi
        fi
    elif [ -n "$JAR_TOOL" ]; then
        if "$JAR_TOOL" cf "$jar" -C "$temp_dir" . 2>/dev/null; then
            if "$JAR_TOOL" tf "$jar" > /dev/null 2>&1; then
                repack_success=1
                log_info "  Patched $jar: removed $removed_count classes (jar, no manifest)"
            fi
        fi
    elif [ -n "$ZIP_TOOL" ]; then
        (cd "$temp_dir" && "$ZIP_TOOL" -r "$jar" . > /dev/null 2>&1)
        if [ $? -eq 0 ]; then
            repack_success=1
            log_info "  Patched $jar: removed $removed_count classes (zip fallback)"
        fi
    fi

    if [ "$repack_success" -eq 0 ]; then
        log_error "  Failed to repack $jar, restoring backup"
        cp "$backup_path" "$jar" 2>/dev/null || true
        rm -f "$backup_path" 2>/dev/null || true
        rm -rf "$temp_dir"
        return 1
    fi

    rm -rf "$temp_dir"
    rm -f "$backup_path" 2>/dev/null || true
    PATCH_COUNT=$((PATCH_COUNT + 1))
    set -u
    return 0
}

# ---- Pass 1: Patch top-level JARs（包含所有搜索路径）----
log_info "Pass 1: Scanning all JARs for blocking classes..."
set +e
SCANNED=0
HITS=0
for search_path in "${JAR_SEARCH_PATHS[@]}"; do
    [ -d "$search_path" ] || continue
    log_info "Scanning JARs in: $search_path"

    while IFS= read -r jar; do
        [ -z "$jar" ] && continue
        SCANNED=$((SCANNED + 1))

        if jar_contains_blockers "$jar"; then
            HITS=$((HITS + 1))
            patch_single_jar "$jar" || log_warn "  Failed to patch $jar"
        fi
    done < <(find "$search_path" -maxdepth 3 -name "*.jar" 2>/dev/null | sort -u || true)
done
log_info "Pass 1 complete: scanned $SCANNED JARs, found $HITS with blocking classes"
set -e

# ---- Pass 2: 扫描嵌套 JAR ----
log_info "Pass 2: Scanning nested JARs for blocking classes..."
set +e
NESTED_HIT=0
for search_path in "${JAR_SEARCH_PATHS[@]}"; do
    [ -d "$search_path" ] || continue
    while IFS= read -r jar; do
        [ -z "$jar" ] && continue
        NESTED_LIST=$(run_with_timeout 30 $UNZIP_TOOL -l "$jar" 2>/dev/null | grep -i '\.jar$' | awk '{print $NF}' || true)
        [ -z "$NESTED_LIST" ] && continue

        for nested_entry in $NESTED_LIST; do
            NESTED_TMP=$(mktemp -d /tmp/idea-nested-XXXXXX) || continue
            run_with_timeout 30 $UNZIP_TOOL -p "$jar" "$nested_entry" > "$NESTED_TMP/nested.jar" 2>/dev/null || { rm -rf "$NESTED_TMP"; continue; }

            if jar_contains_blockers "$NESTED_TMP/nested.jar"; then
                log_warn "  Nested JAR contains blocking classes: $jar -> $nested_entry"
                NESTED_HIT=$((NESTED_HIT + 1))
            fi
            rm -rf "$NESTED_TMP" 2>/dev/null || true
        done
    done < <(find "$search_path" -maxdepth 3 -name "*.jar" 2>/dev/null | sort -u || true)
done
if [ "$NESTED_HIT" -gt 0 ]; then
    log_warn "Found $NESTED_HIT nested JAR(s) with blocking classes"
else
    log_info "No nested JARs with blocking classes found"
fi

log_info "JAR patching complete: $PATCH_COUNT JARs patched"
set -e

# ---- 验证补丁效果 ----
log_info "Verifying patches took effect..."
set +e
REMAINING=0
for search_path in "${JAR_SEARCH_PATHS[@]}"; do
    [ -d "$search_path" ] || continue
    while IFS= read -r jar; do
        if jar_contains_blockers "$jar" 30; then
            REMAINING=$((REMAINING + 1))
            log_warn "  Blocking classes still present in: $jar"
        fi
    done < <(find "$search_path" -maxdepth 3 -name "*.jar" 2>/dev/null | sort -u || true)
done
if [ "$REMAINING" -eq 0 ]; then
    log_info "Verified: No blocking classes remain in any scanned JAR"
else
    log_error "CRITICAL: $REMAINING JAR(s) still contain blocking classes after patching"
    log_error "IDEA startup may still be blocked. Consider disabling the entire plugin or using a different approach."

    # ---- 核弹级清理：对仍有 blocker 的非核心 JAR 直接禁用 ----
    # 策略：对于 plugins/ 下的 JAR（非核心 lib/ 或 modules/），直接重命名为 .disabled
    # IDEA 不会加载 .disabled 后缀的 JAR
    log_step "Nuclear cleanup: disabling non-core JARs that still have blocking classes"
    NUKE_COUNT=0
    for search_path in "${JAR_SEARCH_PATHS[@]}"; do
        [ -d "$search_path" ] || continue
        # 只处理 plugins/ 下的 JAR（非核心路径）
        case "$search_path" in
            */plugins) ;;
            *) continue ;;
        esac
        while IFS= read -r jar; do
            [ -z "$jar" ] && continue
            if jar_contains_blockers "$jar" 30; then
                # 只跳过 $IDEA_HOME/lib/ 和 $IDEA_HOME/modules/ 下的核心 JAR
                # 注意：不能用 */lib/* 因为 plugins/fullLine/lib/ 也会匹配
                case "$jar" in
                    "$IDEA_HOME/lib/"*|"$IDEA_HOME/modules/"*)
                        log_warn "  Still has blockers but is a core JAR, cannot disable: $jar"
                        # 显示具体是哪些 blocking 类仍存在
                        log_info "  Blocking classes still in $jar:"
                        for pattern in "${BLOCKER_PATTERNS[@]}"; do
                            matches=$(run_with_timeout 10 $UNZIP_TOOL -l "$jar" 2>/dev/null | grep -i "$pattern" | awk '{print $NF}' | head -5 || true)
                            if [ -n "$matches" ]; then
                                log_info "    pattern '$pattern': $matches"
                            fi
                        done
                        continue
                        ;;
                esac
                log_warn "  Disabling plugin JAR: $jar"
                mv "$jar" "${jar}.disabled" 2>/dev/null || log_error "  Failed to disable $jar"
                NUKE_COUNT=$((NUKE_COUNT + 1))
            fi
        done < <(find "$search_path" -maxdepth 3 -name "*.jar" ! -name "*.disabled" 2>/dev/null | sort -u || true)
    done
    if [ "$NUKE_COUNT" -gt 0 ]; then
        log_info "Nuclear cleanup: disabled $NUKE_COUNT plugin JARs with blocking classes"
    else
        log_warn "Nuclear cleanup: no plugin JARs to disable (all remaining are core JARs)"
    fi

    # ---- 二次验证 ----
    log_info "Re-verifying after nuclear cleanup..."
    REMAINING_AFTER=0
    for search_path in "${JAR_SEARCH_PATHS[@]}"; do
        [ -d "$search_path" ] || continue
        while IFS= read -r jar; do
            if jar_contains_blockers "$jar" 30; then
                REMAINING_AFTER=$((REMAINING_AFTER + 1))
                log_warn "  Blocking classes still present in: $jar"
            fi
        done < <(find "$search_path" -maxdepth 3 -name "*.jar" ! -name "*.disabled" 2>/dev/null | sort -u || true)
    done
    if [ "$REMAINING_AFTER" -eq 0 ]; then
        log_info "✅ Nuclear cleanup successful: No blocking classes remain"
    else
        log_error "❌ $REMAINING_AFTER core JAR(s) still have blocking classes"
    fi
fi
set -e

# ============================================================
# CRITICAL: Ensure Kotlin is NOT disabled from any source.
# IDEA may auto-disable plugins from previous runs or from the
# default config directory (~/.config/JetBrains). We explicitly
# clean all possible sources of disabled plugins BEFORE writing
# our own config files (idea.vmoptions, disabled_plugins.txt).
# ============================================================
log_step "Ensuring Kotlin plugin is NOT disabled"
# Remove any Kotlin-related entries from disabled_plugins.txt
sed -i '/org\.jetbrains\.kotlin/d' "$SANDBOX_DIR/config/disabled_plugins.txt" 2>/dev/null || true
# Remove any auto-disabled plugins in the system directory
rm -f "$SANDBOX_DIR/system/disabled_plugins.txt" 2>/dev/null || true
# 清理默认 IDEA 配置目录中可能存在的自动禁用插件设置
# 只清除可能包含 disabled_plugins 的文件，保留 vmoptions
# （vmoptions 由 Dockerfile 和本脚本在后面创建，用于 JVM 级配置）
if [ -d /root/.config/JetBrains ]; then
    find /root/.config/JetBrains -name "disabled_plugins.txt" -delete 2>/dev/null || true
    # 清理可能由旧版本 IDEA 自动创建的 disabled_plugins 配置
    find /root/.config/JetBrains -path "*/options/disabled_plugins*" -delete 2>/dev/null || true
    log_info "Cleaned disabled_plugins from JetBrains config dir, preserving vmoptions"
fi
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

# 写入 other.xml（包含 GeneralSettings + PrivacyPolicy + LicenseSettings）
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