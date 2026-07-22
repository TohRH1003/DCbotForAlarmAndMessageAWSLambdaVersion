#!/usr/bin/env bash
# Registers this bot's slash commands (/remind and /ask) with Discord.
#
# Usage:
#   export DISCORD_BOT_TOKEN="your-token"
#   export DISCORD_APPLICATION_ID="your-application-id"   # General Information tab -> Application ID
#   ./register-commands.sh                 # registers globally, can take up to ~1 hour to appear
#   ./register-commands.sh <guild-id>      # registers to one server instantly, good for testing
#
# Note: Discord's PUT /commands endpoint OVERWRITES all existing global (or guild) commands with
# whatever is in commands.json - so that file must always contain EVERY command, not just the
# one you changed, or the others will silently disappear from Discord.

set -euo pipefail

: "${DISCORD_BOT_TOKEN:?Set DISCORD_BOT_TOKEN first}"
: "${DISCORD_APPLICATION_ID:?Set DISCORD_APPLICATION_ID first}"

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
GUILD_ID="${1:-}"

if [ -n "$GUILD_ID" ]; then
  URL="https://discord.com/api/v10/applications/${DISCORD_APPLICATION_ID}/guilds/${GUILD_ID}/commands"
  echo "Registering commands to guild ${GUILD_ID} (instant)..."
else
  URL="https://discord.com/api/v10/applications/${DISCORD_APPLICATION_ID}/commands"
  echo "Registering commands globally (can take up to ~1 hour to appear)..."
fi

curl -sS -X PUT "$URL" \
  -H "Authorization: Bot ${DISCORD_BOT_TOKEN}" \
  -H "Content-Type: application/json" \
  --data "@${SCRIPT_DIR}/commands.json"

echo
echo "Done."
