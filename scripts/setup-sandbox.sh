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

# ============================================================
# IDEA Settings: suppress startup dialogs, accept privacy policy
# ============================================================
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