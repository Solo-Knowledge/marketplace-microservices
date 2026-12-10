#!/usr/bin/env bash
# Print claude_args on one line. Usage: claude-args.sh TOOLS_DIR OUT_DIR
# With CONTEXT7_API_KEY set, writes OUT_DIR/mcp-context7.json (mode 600) and references it.
# The key itself is never printed.
set -euo pipefail

tools_dir="${1:?usage: claude-args.sh TOOLS_DIR OUT_DIR}"
out_dir="${2:?usage: claude-args.sh TOOLS_DIR OUT_DIR}"

args="--model claude-sonnet-5-5 --permission-mode bypassPermissions --json-schema '$(jq -c . "$tools_dir/status-schema.json")'"

if [[ -n "${CONTEXT7_API_KEY:-}" ]]; then
    mcp_file="$out_dir/mcp-context7.json"
    mkdir -p "$out_dir"
    (
        umask 077
        jq -n --arg key "$CONTEXT7_API_KEY" \
            '{mcpServers: {context7: {type: "http", url: "https://mcp.context7.com/mcp", headers: {Authorization: ("Bearer " + $key)}}}}' \
            >"$mcp_file"
    )
    chmod 600 "$mcp_file"
    args+=" --mcp-config $mcp_file"
fi

echo "$args"
