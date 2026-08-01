#!/bin/zsh
# Snapshot the "SkyBlock Enhanced" Modrinth profile into the loom dev run dir,
# so `./gradlew runClient` boots with the full pack (mods, configs, packs, keybinds).
# Deliberately a copy, not a symlink: the dev client can't corrupt the real profile.
set -euo pipefail

PROFILE="$HOME/Library/Application Support/ModrinthApp/profiles/SkyBlock Enhanced"
RUN="$(cd "$(dirname "$0")" && pwd)/run"
mkdir -p "$RUN"

for d in config resourcepacks shaderpacks; do
	[ -d "$PROFILE/$d" ] && rsync -a "$PROFILE/$d" "$RUN/"
done
for f in options.txt servers.dat; do
	[ -f "$PROFILE/$f" ] && cp "$PROFILE/$f" "$RUN/"
done

# hinekora is excluded: loom already injects it from the project source —
# a second copy with the same mod id would confuse/crash the loader.
rsync -a --exclude 'hinekora-*.jar' "$PROFILE/mods" "$RUN/"

echo "Synced pack -> run/ ($(ls "$RUN/mods" | wc -l | tr -d ' ') mods incl. DevAuth)"
