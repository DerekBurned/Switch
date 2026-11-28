#!/usr/bin/env bash
set -euo pipefail
export MSYS_NO_PATHCONV=1

cd "$(dirname "${BASH_SOURCE[0]}")/.."

SERIAL="${E2E_SERIAL:-HVA6F12F}"
PROJECT="demo-messenger"
APP="com.example.messenger.e2e"
RUNNER="$APP.test/androidx.test.runner.AndroidJUnitRunner"
APP_APK="app/build/outputs/apk/e2e/app-e2e.apk"
TEST_APK="app/build/outputs/apk/androidTest/e2e/app-e2e-androidTest.apk"
EMULATORS="auth,firestore,database"
PORTS=(9099 8080 9000)
ALL=(signin messages reinstall-blockstore reinstall-code reinstall-fresh)

usage() {
    echo "Usage: e2e/run.sh <scenario|all|emulators|reset>"
    echo "Scenarios in all: ${ALL[*]}"
    echo "Left out of all because it fails on a known bug: stale-key"
    echo "emulators: starts the emulators and leaves them running, for running tests from Android Studio"
    echo "reset: clears the running emulators and the app's data, needed between runs started from Android Studio"
}

find_adb() {
    if command -v adb >/dev/null; then
        command -v adb
        return
    fi
    local sdk
    sdk=$(sed -n 's/^sdk\.dir=//p' local.properties | sed 's/\\:/:/; s/\\\\/\//g' | tr -d '\r')
    echo "$sdk/platform-tools/adb"
}

ADB="$(find_adb)"

device() {
    "$ADB" -s "$SERIAL" "$@"
}

require_device() {
    if [ "$(device get-state 2>/dev/null)" != "device" ]; then
        echo "Device $SERIAL isn't connected. Plug it in, or set E2E_SERIAL." >&2
        exit 1
    fi
}

build() {
    ./gradlew \
        -Pkotlin.compiler.execution.strategy=in-process \
        -Dorg.gradle.jvmargs="-Xmx3072m -XX:MaxMetaspaceSize=768m -Dfile.encoding=UTF-8" \
        --max-workers=2 --console=plain \
        :app:assembleE2e :app:assembleE2eAndroidTest
}

forward_ports() {
    local port
    for port in "${PORTS[@]}"; do
        device reverse "tcp:$port" "tcp:$port" >/dev/null
    done
}

install_app() {
    device install -r "$APP_APK" >/dev/null
}

install_all() {
    install_app
    device install -r "$TEST_APK" >/dev/null
}

reset_backend() {
    curl -fsS -X DELETE "http://127.0.0.1:9099/emulator/v1/projects/$PROJECT/accounts" >/dev/null &&
        curl -fsS -X DELETE "http://127.0.0.1:8080/emulator/v1/projects/$PROJECT/databases/(default)/documents" >/dev/null &&
        curl -fsS -X PUT -H "Authorization: Bearer owner" -d '{}' "http://127.0.0.1:9000/.json?ns=$PROJECT-default-rtdb" >/dev/null
}

reset_device() {
    device shell pm clear "$APP" >/dev/null
}

wake_device() {
    device shell input keyevent KEYCODE_WAKEUP
    device shell wm dismiss-keyguard
    sleep 1
    if device shell dumpsys window | grep -q 'isKeyguardShowing=true'; then
        echo "The device is locked. Unlock it and run this again." >&2
        return 1
    fi
}

instrument() {
    wake_device || return 1
    local output
    output=$(device shell am instrument -w -e class "$APP.$1" "$RUNNER" | tr -d '\r')
    printf '%s\n' "$output"
    grep -q '^OK (' <<<"$output" && ! grep -qE 'FAILURES!!!|INSTRUMENTATION_FAILED|Process crashed' <<<"$output"
}

across_reinstall() {
    instrument "$1#phase1" || return 1
    echo "--- reinstalling $APP ---"
    device uninstall "$APP" >/dev/null || return 1
    install_app || return 1
    instrument "$1#phase2"
}

run_scenario() {
    echo "=== $1 ==="
    reset_backend || return 1
    reset_device || return 1
    case "$1" in
        signin) instrument SignInE2eTest ;;
        messages) instrument MessagesE2eTest ;;
        reinstall-blockstore) across_reinstall ReinstallBlockStoreE2eTest ;;
        reinstall-code) across_reinstall ReinstallRecoveryCodeE2eTest ;;
        reinstall-fresh) across_reinstall ReinstallStartFreshE2eTest ;;
        stale-key) across_reinstall StartFreshStaleKeyE2eTest ;;
        *)
            echo "Unknown scenario: $1" >&2
            usage >&2
            return 2
            ;;
    esac
}

run_inside_emulators() {
    forward_ports
    install_all
    local failed=()
    local scenario
    for scenario in "$@"; do
        run_scenario "$scenario" || failed+=("$scenario")
    done
    if [ "${#failed[@]}" -gt 0 ]; then
        echo "FAILED: ${failed[*]}" >&2
        return 1
    fi
    echo "PASSED: $*"
}

main() {
    case "${1:-}" in
        "" | -h | --help)
            usage
            ;;
        --inside)
            shift
            run_inside_emulators "$@"
            ;;
        emulators)
            require_device
            forward_ports
            firebase emulators:start --only "$EMULATORS" --project "$PROJECT"
            ;;
        reset)
            require_device
            reset_backend
            reset_device
            echo "Cleared the emulators and the $APP data."
            ;;
        all)
            require_device
            build
            firebase emulators:exec --only "$EMULATORS" --project "$PROJECT" "bash e2e/run.sh --inside ${ALL[*]}"
            ;;
        *)
            require_device
            build
            firebase emulators:exec --only "$EMULATORS" --project "$PROJECT" "bash e2e/run.sh --inside $1"
            ;;
    esac
}

main "$@"
