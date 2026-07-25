#!/bin/bash
set -euo pipefail

IDEA_HOME="${1:-$HOME/idea}"

echo "=== Installing LivePlugin into IDEA ==="
echo "IDEA_HOME: $IDEA_HOME"

PLUGINS_DIR="$IDEA_HOME/plugins"
mkdir -p "$PLUGINS_DIR"

# 方法1: 通过 JetBrains Marketplace API 获取最新版本并下载
echo "Fetching latest LivePlugin version from Marketplace..."
LIVEPLUGIN_UPDATE_ID=$(curl -s "https://plugins.jetbrains.com/api/plugins/7282/updates?size=1" | python3 -c "
import sys, json
try:
    d = json.load(sys.stdin)
    if isinstance(d, list) and d:
        print(d[0]['id'])
    else:
        print('')
except:
    print('')
" 2>/dev/null)

if [ -n "$LIVEPLUGIN_UPDATE_ID" ]; then
    LIVEPLUGIN_URL="https://plugins.jetbrains.com/plugin/download?rel=true&updateId=${LIVEPLUGIN_UPDATE_ID}"
    echo "Downloading LivePlugin (updateId=$LIVEPLUGIN_UPDATE_ID)..."
    curl -L --retry 3 --retry-delay 5 -o /tmp/live-plugin.zip "$LIVEPLUGIN_URL" || {
        echo "Marketplace download failed, trying GitHub releases..."
        # 方法2: 从 GitHub releases 下载
        LATEST_RELEASE=$(curl -s "https://api.github.com/repos/dkandalov/live-plugin/releases/latest" | python3 -c "
import sys, json
try:
    d = json.load(sys.stdin)
    for a in d.get('assets', []):
        if a.get('name','').endswith('.zip'):
            print(a.get('browser_download_url',''))
            break
except:
    print('')
" 2>/dev/null)
        if [ -n "$LATEST_RELEASE" ]; then
            curl -L --retry 3 --retry-delay 5 -o /tmp/live-plugin.zip "$LATEST_RELEASE" || {
                echo "ERROR: Could not download LivePlugin"
                exit 1
            }
        else
            echo "ERROR: Could not find LivePlugin release"
            exit 1
        fi
    }
else
    echo "ERROR: Could not fetch LivePlugin version from Marketplace"
    exit 1
fi

echo "Extracting LivePlugin..."
unzip -q /tmp/live-plugin.zip -d "$PLUGINS_DIR"

echo "LivePlugin installed successfully"
ls "$PLUGINS_DIR" | grep -i live || echo "Warning: live plugin directory name may differ"

rm -f /tmp/live-plugin.zip
