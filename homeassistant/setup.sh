#!/bin/sh
# Sets up Home Assistant to wake computers for OpenDeck Mobile when the phone is away from home.
# It adds two things to configuration.yaml: the wake_on_lan integration, and an automation that
# sends a magic packet for the MAC address posted to the webhook "opendeck_wake".
#
# Run it in Home Assistant's "Terminal & SSH" add-on:
#   curl -fsSL https://raw.githubusercontent.com/OpenDeckMobile/opendeck-mobile/main/homeassistant/setup.sh | sh
# Other installs: pass the folder that holds configuration.yaml, then restart Home Assistant:
#   sh setup.sh /path/to/config
set -eu

CONFIG_DIR="${1:-/config}"
CONF="$CONFIG_DIR/configuration.yaml"

if [ ! -f "$CONF" ]; then
    echo "No configuration.yaml in $CONFIG_DIR. Pass the config folder: sh setup.sh /path/to/config" >&2
    exit 1
fi
if grep -q 'webhook_id: opendeck_wake' "$CONF"; then
    echo "OpenDeck is already set up in $CONF."
    exit 0
fi

BACKUP="$CONF.bak-opendeck-$(date +%Y%m%d%H%M%S)"
cp "$CONF" "$BACKUP"

# Decide before appending: the checks read the file being written.
NEEDS_NEWLINE=""
[ -n "$(tail -c1 "$CONF")" ] && NEEDS_NEWLINE=1
HAS_WOL=""
grep -q '^wake_on_lan:' "$CONF" && HAS_WOL=1

{
    [ -n "$NEEDS_NEWLINE" ] && echo
    echo
    [ -z "$HAS_WOL" ] && echo 'wake_on_lan:' && echo
    cat <<'EOF'
# OpenDeck Mobile: wakes a computer when the phone is away from home.
# https://github.com/OpenDeckMobile/opendeck-mobile#wake-from-away-with-home-assistant
automation opendeck:
  - id: opendeck_wake
    alias: OpenDeck Wake-on-LAN
    description: Sends a Wake-on-LAN packet for the MAC address that OpenDeck Mobile posts.
    mode: queued
    triggers:
      - trigger: webhook
        webhook_id: opendeck_wake
        allowed_methods: [POST]
        local_only: true
    conditions:
      - condition: template
        value_template: >-
          {{ trigger.json is defined and
             (trigger.json.mac | default('') | string) is match('^([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}$') }}
    actions:
      - action: wake_on_lan.send_magic_packet
        data:
          mac: "{{ trigger.json.mac }}"
EOF
} >> "$CONF"
echo "Added the OpenDeck automation to $CONF (backup: $BACKUP)."

restore() {
    cp "$BACKUP" "$CONF"
    echo "The configuration check failed, so $CONF was restored from the backup." >&2
    exit 1
}

if command -v ha >/dev/null 2>&1; then
    ha core check || restore
    echo "Restarting Home Assistant..."
    ha core restart
elif command -v hass >/dev/null 2>&1; then
    hass --script check_config -c "$CONFIG_DIR" || restore
    echo "Done. Restart Home Assistant to load wake_on_lan."
else
    echo "Done. Check the configuration and restart Home Assistant to load wake_on_lan."
fi
