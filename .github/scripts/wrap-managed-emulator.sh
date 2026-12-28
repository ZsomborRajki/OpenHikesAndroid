#!/usr/bin/env bash
# Run once after managed device setup on a disposable CI runner. With software Vulkan on the
# x86_64 16 KB-page image, the low-memory killer kills the app at Gradle's 2 GB cap and the
# orchestrator's test services at 4 GB. Boot with 6 GB and keep the output Gradle omits on failure.
set -euo pipefail

emulator="${ANDROID_HOME:?}/emulator/emulator"
log_dir="${GITHUB_WORKSPACE:?}/build/emulator-logs"
mv "$emulator" "$emulator-without-ram-override"
{
    echo '#!/usr/bin/env bash'
    # Bake in the path so Gradle can launch the wrapper from anywhere, without the CI environment.
    printf 'log_dir=%q\n' "$log_dir"
    cat <<'SH'
real="$0-without-ram-override"
launch=false
for arg in "$@"; do
    case "$arg" in
        # A query such as @Pixel -snapshot-list names a device without booting it.
        -snapshot-list|-webcam-list|-list-avds|-version|-accel-check|-help|-help-*) exec "$real" "$@" ;;
        @*|-avd) launch=true ;;
        -qemu) break ;;
    esac
done
if [[ "$launch" == true ]]; then
    log="$log_dir/emulator-$$.log"
    mkdir -p "$log_dir"
    echo "emulator -memory 6144 $*" >> "$log"
    exec > >(tee -a "$log") 2> >(tee -a "$log" >&2)
    exec "$real" -memory 6144 "$@"
fi
exec "$real" "$@"
SH
} > "$emulator"
chmod +x "$emulator"

# Setup may leave its emulator running and a 2 GB snapshot the 6 GB guest cannot load.
"$(dirname "$0")/stop-lingering-emulator.sh" --drop-snapshots
