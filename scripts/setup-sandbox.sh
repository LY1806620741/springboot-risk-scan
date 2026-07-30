#!/bin/bash
set -euo pipefail

echo "=== Setting up IDEA sandbox ==="

IDEA_HOME="${IDEA_HOME:-$HOME/idea}"
PLUGIN_PATH="${PLUGIN_PATH:-$(pwd)/concurrency-analyzer}"
SAMPLE_PROJECT="${SAMPLE_PROJECT:-$(pwd)/sample-project}"
SANDBOX_DIR="${SANDBOX_DIR:-$HOME/idea-sandbox}"

echo "IDEA_HOME: $IDEA_HOME"
echo "PLUGIN_PATH: $PLUGIN_PATH"
echo "SAMPLE_PROJECT: $SAMPLE_PROJECT"
echo "SANDBOX_DIR: $SANDBOX_DIR"

# Create sandbox directories
mkdir -p "$SANDBOX_DIR/config/options"
mkdir -p "$SANDBOX_DIR/config/live-plugins"
mkdir -p "$SANDBOX_DIR/system"
mkdir -p "$SANDBOX_DIR/plugins"
mkdir -p "$SANDBOX_DIR/log"

# 将 LivePlugin 从 IDEA 安装目录复制到 sandbox plugins 目录
# IDEA 通过 -Didea.plugins.path 指向 sandbox，需要在此处能找到 LivePlugin
echo "Copying LivePlugin to sandbox plugins directory..."
if [ -d "$IDEA_HOME/plugins" ]; thenhttps://github.com/LY1806620741/springboot-risk-scan/pull/7/conflict?name=scripts%252Frun-headless-test.sh&ancestor_oid=82c1f50d324fcac34f4e7322f548071c421fd882&base_oid=fe71a4b7eb6a32e28808f8800f35448a655ce422&head_oid=b8661a31c5f83b1a7288702d76fba537f6c5681d
    for plugin_dir in "$IDEA_HOME/plugins"/*; do
        plugin_name=$(basename "$plugin_dir")
        if echo "$plugin_name" | grep -qi "live.*plugin\|liveplugin"; then
            echo "  Found LivePlugin: $plugin_dir"
            cp -r "$plugin_dir" "$SANDBOX_DIR/plugins/"
        fi
    done
fi
# 验证 LivePlugin 已复制到 sandbox
if ls "$SANDBOX_DIR/plugins"/*/META-INF/plugin.xml 2>/dev/null | grep -qi live; then
    echo "✅ LivePlugin copied to sandbox plugins"
else
    echo "⚠️  LivePlugin may not be in sandbox plugins directory"
    ls "$SANDBOX_DIR/plugins/" 2>/dev/null || echo "  (sandbox plugins dir is empty)"
fi

# LivePlugin 配置：启动时自动运行所有插件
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

# ============================================================
# Deploy concurrency-analyzer plugin to sandbox
# ============================================================
PLUGIN_NAME="concurrency-analyzer"
TARGET_PLUGIN_DIR="$SANDBOX_DIR/config/live-plugins/$PLUGIN_NAME"
rm -rf "$TARGET_PLUGIN_DIR"
mkdir -p "$TARGET_PLUGIN_DIR"

echo "Copying plugin files to sandbox..."
if [ -d "$PLUGIN_PATH" ]; then
    cp -r "$PLUGIN_PATH"/* "$TARGET_PLUGIN_DIR/"
    echo "Plugin files copied to $TARGET_PLUGIN_DIR"
    ls -la "$TARGET_PLUGIN_DIR"
else
    echo "ERROR: Plugin path not found: $PLUGIN_PATH"
    exit 1
fi

# ============================================================
# Create IDEA properties file for sandbox isolation
# ============================================================
cat > "$SANDBOX_DIR/config/idea.properties" << EOF
idea.config.path=$SANDBOX_DIR/config
idea.system.path=$SANDBOX_DIR/system
idea.plugins.path=$SANDBOX_DIR/plugins
idea.log.path=$SANDBOX_DIR/log
EOF

# ============================================================
# Disable non-essential plugins to speed up startup
# ============================================================
mkdir -p "$SANDBOX_DIR/config"
cat > "$SANDBOX_DIR/config/disabled_plugins.txt" << 'EOF'
# Disable plugins that are not needed for CI testing to speed up startup
org.jetbrains.plugins.github
org.jetbrains.plugins.gitlab
com.intellij.tasks
org.jetbrains.idea.maven
org.jetbrains.plugins.gradle
org.jetbrains.kotlin
EOF

echo "Sandbox setup complete"
if [ -n "${GITHUB_ENV:-}" ]; then
    echo "SANDBOX_DIR=$SANDBOX_DIR" >> "$GITHUB_ENV"
fi

echo ""
echo "=== Sandbox structure ==="
find "$SANDBOX_DIR" -maxdepth 4 -type f | sort | head -30