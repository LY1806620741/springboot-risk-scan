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

mkdir -p "$SANDBOX_DIR/config"
mkdir -p "$SANDBOX_DIR/system"
mkdir -p "$SANDBOX_DIR/plugins"

LIVEPLUGIN_CONFIG="$SANDBOX_DIR/config/options/live-plugin-settings.xml"
mkdir -p "$(dirname "$LIVEPLUGIN_CONFIG")"

cat > "$LIVEPLUGIN_CONFIG" << 'EOF'
<application>
  <component name="LivePluginSettings">
    <option name="runAllPluginsOnStartup" value="true" />
    <option name="addLivePluginAndKotlinToClasspathOfAllPlugins" value="true" />
  </component>
</application>
EOF

LIVEPLUGINS_DIR="$SANDBOX_DIR/config/live-plugins"
mkdir -p "$LIVEPLUGINS_DIR"

PLUGIN_NAME="concurrency-analyzer"
TARGET_PLUGIN_DIR="$LIVEPLUGINS_DIR/$PLUGIN_NAME"
mkdir -p "$TARGET_PLUGIN_DIR"

echo "Copying plugin files to sandbox..."
cp -r "$PLUGIN_PATH"/* "$TARGET_PLUGIN_DIR/"

cat > "$TARGET_PLUGIN_DIR/plugin.kts" << EOF
// Live Plugin entry point
// This file is auto-generated for CI testing

import com.intellij.openapi.diagnostic.Logger

val LOG = Logger.getInstance("ConcurrencyAnalyzerCI")

try {
    LOG.info("[CI] Loading concurrency-analyzer live plugin...")

EOF

tail -n +1 "$PLUGIN_PATH/plugin.kts" >> "$TARGET_PLUGIN_DIR/plugin.kts"

cat >> "$TARGET_PLUGIN_DIR/plugin.kts" << 'EOF'

    LOG.info("[CI] concurrency-analyzer plugin loaded successfully")
    show("[CI] Concurrency Analyzer plugin loaded OK")
} catch (e: Exception) {
    LOG.error("[CI] Failed to load concurrency-analyzer plugin", e)
    show("[CI] Plugin load FAILED: ${e.message}")
    throw e
}
EOF

echo "Plugin files copied to $TARGET_PLUGIN_DIR"
ls -la "$TARGET_PLUGIN_DIR"

IDEA_PROPERTIES="$SANDBOX_DIR/idea.properties"
cat > "$IDEA_PROPERTIES" << EOF
idea.config.path=$SANDBOX_DIR/config
idea.system.path=$SANDBOX_DIR/system
idea.plugins.path=$SANDBOX_DIR/plugins
idea.log.path=$SANDBOX_DIR/log
EOF

mkdir -p "$SANDBOX_DIR/log"

echo "Sandbox setup complete"
echo "SANDBOX_DIR=$SANDBOX_DIR" >> "$GITHUB_ENV" 2>/dev/null || true

echo "=== Sandbox contents ==="
find "$SANDBOX_DIR" -maxdepth 3 -type f | head -50
