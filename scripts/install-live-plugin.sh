#!/bin/bash
set -euo pipefail

IDEA_HOME="${1:-$HOME/idea}"
LIVEPLUGIN_VERSION="${LIVEPLUGIN_VERSION:-0.9.0}"

echo "=== Installing LivePlugin into IDEA ==="
echo "IDEA_HOME: $IDEA_HOME"

PLUGINS_DIR="$IDEA_HOME/plugins"
mkdir -p "$PLUGINS_DIR"

LIVEPLUGIN_URL="https://plugins.jetbrains.com/plugin/download?rel=true&pluginId=7286&version=$LIVEPLUGIN_VERSION"

echo "Downloading LivePlugin v$LIVEPLUGIN_VERSION..."
curl -L --retry 3 --retry-delay 5 -o /tmp/live-plugin.zip "$LIVEPLUGIN_URL" || {
    echo "Failed to download from marketplace, trying alternate URL..."
    LIVEPLUGIN_ALT="https://github.com/dkandalov/live-plugin/releases/download/v$LIVEPLUGIN_VERSION/live-plugin-$LIVEPLUGIN_VERSION.zip"
    curl -L --retry 3 --retry-delay 5 -o /tmp/live-plugin.zip "$LIVEPLUGIN_ALT" || {
        echo "ERROR: Could not download LivePlugin"
        exit 1
    }
}

echo "Extracting LivePlugin..."
unzip -q /tmp/live-plugin.zip -d "$PLUGINS_DIR"

echo "LivePlugin installed successfully"
ls "$PLUGINS_DIR" | grep -i live || echo "Warning: live plugin directory name may differ"

rm -f /tmp/live-plugin.zip
