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

mkdir -p "$SANDBOX_DIR/config/options"
mkdir -p "$SANDBOX_DIR/config/live-plugins"
mkdir -p "$SANDBOX_DIR/system"
mkdir -p "$SANDBOX_DIR/plugins"
mkdir -p "$SANDBOX_DIR/log"

# 将 LivePlugin 从 IDEA 安装目录复制到 sandbox plugins 目录
# IDEA 通过 -Didea.plugins.path 指向 sandbox，需要在此处能找到 LivePlugin
echo "Copying LivePlugin to sandbox plugins directory..."
if [ -d "$IDEA_HOME/plugins" ]; then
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

cat > "$SANDBOX_DIR/config/options/live-plugin-settings.xml" << 'EOF'
<application>
  <component name="LivePluginSettings">
    <option name="runAllPluginsOnStartup" value="true" />
    <option name="addLivePluginAndKotlinToClasspathOfAllPlugins" value="true" />
  </component>
</application>
EOF

# 复制插件文件到 live-plugins 目录（保持原样，不改写 plugin.kts）
PLUGIN_NAME="concurrency-analyzer"
TARGET_PLUGIN_DIR="$SANDBOX_DIR/config/live-plugins/$PLUGIN_NAME"
rm -rf "$TARGET_PLUGIN_DIR"
mkdir -p "$TARGET_PLUGIN_DIR"

echo "Copying plugin files to sandbox..."
cp -r "$PLUGIN_PATH"/* "$TARGET_PLUGIN_DIR/"

echo "Plugin files copied to $TARGET_PLUGIN_DIR"
ls -la "$TARGET_PLUGIN_DIR"

# IDEA 沙箱属性文件
cat > "$SANDBOX_DIR/idea.properties" << EOF
idea.config.path=$SANDBOX_DIR/config
idea.system.path=$SANDBOX_DIR/system
idea.plugins.path=$SANDBOX_DIR/plugins
idea.log.path=$SANDBOX_DIR/log
EOF

echo "Sandbox setup complete"
if [ -n "${GITHUB_ENV:-}" ]; then
    echo "SANDBOX_DIR=$SANDBOX_DIR" >> "$GITHUB_ENV"
fi

echo "=== Sandbox contents ==="
find "$SANDBOX_DIR" -maxdepth 4 -type f | sort
