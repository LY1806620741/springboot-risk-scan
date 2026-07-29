#!/bin/bash
set -euo pipefail

# Install LivePlugin into IDEA plugins directory
# Usage: install-live-plugin.sh [IDEA_HOME]

IDEA_HOME="${1:-$HOME/idea}"

echo "=== Installing LivePlugin into IDEA ==="
echo "IDEA_HOME: $IDEA_HOME"

PLUGINS_DIR="$IDEA_HOME/plugins"
mkdir -p "$PLUGINS_DIR"

# Clean any previously failed partial installs
rm -rf "$PLUGINS_DIR/LivePlugin" "$PLUGINS_DIR/live-plugin" 2>/dev/null || true

# Strategy: try multiple sources in order
install_from_marketplace() {
    echo "Trying JetBrains Marketplace..."
    # Use the Marketplace API to get the latest compatible version
    # Plugin ID 7282 = LivePlugin
    local marketplace_url="https://plugins.jetbrains.com/api/plugins/7282/updates?size=5"
    local update_ids
    update_ids=$(curl -s --connect-timeout 15 --max-time 30 "$marketplace_url" 2>/dev/null | \
        python3 -c "
import sys, json
try:
    data = json.load(sys.stdin)
    if isinstance(data, list):
        for item in data:
            print(item.get('id', ''))
except:
    pass
" 2>/dev/null)

    if [ -z "$update_ids" ]; then
        echo "Marketplace API returned no updates"
        return 1
    fi

    for update_id in $update_ids; do
        [ -z "$update_id" ] && continue
        local download_url="https://plugins.jetbrains.com/plugin/download?rel=true&updateId=${update_id}"
        echo "Trying updateId=$update_id..."
        if curl -L --retry 3 --retry-delay 5 --connect-timeout 15 --max-time 60 \
            -o /tmp/live-plugin.zip "$download_url" 2>/dev/null; then
            # Verify the zip is valid
            if unzip -t /tmp/live-plugin.zip > /dev/null 2>&1; then
                echo "Downloaded valid LivePlugin zip (updateId=$update_id)"
                return 0
            else
                echo "Downloaded zip is invalid, trying next..."
                rm -f /tmp/live-plugin.zip
            fi
        fi
    done
    return 1
}

install_from_github() {
    echo "Trying GitHub releases..."
    local release_url="https://api.github.com/repos/dkandalov/live-plugin/releases/latest"
    local download_url
    download_url=$(curl -s --connect-timeout 15 --max-time 30 "$release_url" 2>/dev/null | \
        python3 -c "
import sys, json
try:
    data = json.load(sys.stdin)
    for asset in data.get('assets', []):
        name = asset.get('name', '')
        if name.endswith('.zip'):
            print(asset.get('browser_download_url', ''))
            break
except:
    pass
" 2>/dev/null)

    if [ -z "$download_url" ]; then
        echo "Could not find download URL from GitHub releases"
        return 1
    fi

    echo "Downloading from GitHub: $download_url"
    if curl -L --retry 3 --retry-delay 5 --connect-timeout 15 --max-time 60 \
        -o /tmp/live-plugin.zip "$download_url" 2>/dev/null; then
        if unzip -t /tmp/live-plugin.zip > /dev/null 2>&1; then
            echo "Downloaded valid LivePlugin zip from GitHub"
            return 0
        fi
    fi
    return 1
}

install_from_fixed_id() {
    echo "Trying fixed updateId fallback..."
    local fallback_ids="1110278 7282 1027827"
    for update_id in $fallback_ids; do
        local download_url="https://plugins.jetbrains.com/plugin/download?rel=true&updateId=${update_id}"
        echo "Trying updateId=$update_id..."
        if curl -L --retry 3 --retry-delay 5 --connect-timeout 15 --max-time 60 \
            -o /tmp/live-plugin.zip "$download_url" 2>/dev/null; then
            if unzip -t /tmp/live-plugin.zip > /dev/null 2>&1; then
                echo "Downloaded LivePlugin (updateId=$update_id)"
                return 0
            fi
            rm -f /tmp/live-plugin.zip
        fi
    done
    return 1
}

# Try each source
if install_from_marketplace || install_from_github || install_from_fixed_id; then
    echo "Extracting LivePlugin..."
    unzip -qo /tmp/live-plugin.zip -d "$PLUGINS_DIR"
    rm -f /tmp/live-plugin.zip

    # Verify installation
    LIVEPLUGIN_DIR=$(find "$PLUGINS_DIR" -maxdepth 2 -iname "*live*plugin*" -o -iname "LivePlugin" 2>/dev/null | head -1)
    if [ -n "$LIVEPLUGIN_DIR" ]; then
        echo "LivePlugin installed successfully at: $LIVEPLUGIN_DIR"
        ls "$LIVEPLUGIN_DIR" | head -10
    else
        echo "WARNING: LivePlugin extracted but directory not found."
        echo "Contents of plugins dir:"
        ls "$PLUGINS_DIR" | head -20
    fi
else
    echo "ERROR: Could not download LivePlugin from any source"
    echo "Please check network connectivity or install manually."
    exit 1
fi