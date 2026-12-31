#!/usr/bin/env bash
set -euo pipefail
export PATH="$ANDROID_HOME/emulator:$ANDROID_HOME/platform-tools:$ANDROID_HOME/cmdline-tools/latest/bin:$PATH"
export ANDROID_USER_HOME="$HOME/.android" ANDROID_EMULATOR_HOME="$HOME/.android" ANDROID_AVD_HOME="$HOME/.android/avd"
mkdir -p "$ANDROID_AVD_HOME"
test -e /dev/kvm
sudo setfacl -m "u:$(id -un):rw" /dev/kvm || sudo chown "$(id -u)" /dev/kvm
image='system-images;android-34;google_apis;x86_64'
sdkmanager --install 'emulator' "$image" >/dev/null
avdmanager create avd --force --name modtest --device pixel_6 --package "$image" --path "$ANDROID_AVD_HOME/modtest.avd" </dev/null
test -s "$ANDROID_AVD_HOME/modtest.ini"
emulator -list-avds | grep -x modtest
emulator -avd modtest -no-window -no-audio -no-boot-anim -no-snapshot -no-metrics -gpu swiftshader_indirect -cores 2 -memory 2048 > "$RUNNER_TEMP/emulator.log" 2>&1 &
pid=$!
trap 'adb emu kill >/dev/null 2>&1 || true' EXIT
for i in {1..120}; do
  kill -0 "$pid" || { tail -40 "$RUNNER_TEMP/emulator.log"; exit 1; }
  if [[ $(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r') == 1 ]]; then
    # Keep the offline probe's measurements even if the emulator log buffer rotates.
    perf_log="$RUNNER_TEMP/rikka-perf.log"
    adb logcat -v brief RikkaPerf:I '*:S' > "$perf_log" &
    perf_pid=$!
    result=0
    ./gradlew :mod:plugin-runtime:connectedDebugAndroidTest :mod:host:connectedDebugAndroidTest --stacktrace || result=$?
    kill "$perf_pid" 2>/dev/null || true
    wait "$perf_pid" 2>/dev/null || true
    cat "$perf_log"
    python3 ../tools/device-reports.py
    if (( result != 0 )); then exit "$result"; fi
    grep -r --include='*.xml' 'isolatedAndRecoverable' mod/plugin-runtime/build/outputs/androidTest-results
    grep -r --include='*.xml' 'pluginRoundTrip' mod/host/build/outputs/androidTest-results
    grep -r --include='*.xml' 'managerLifecycle' mod/host/build/outputs/androidTest-results
    grep -r --include='*.xml' 'askAgainAfterGrant' mod/host/build/outputs/androidTest-results
    grep -r --include='*.xml' 'longPressMovesWithoutStealingTap' mod/host/build/outputs/androidTest-results
    grep -r --include='*.xml' 'atomicDelete' mod/host/build/outputs/androidTest-results
    grep -r --include='*.xml' 'inlineIconPixels' mod/host/build/outputs/androidTest-results
    grep -r --include='*.xml' 'directSelectedOnly' mod/host/build/outputs/androidTest-results
    grep -r --include='*.xml' 'dismissUpdateError' mod/host/build/outputs/androidTest-results
    grep -r --include='*.xml' 'workspaceApprovalAndRevocation' mod/host/build/outputs/androidTest-results
    grep -r --include='*.xml' 'restoreToDifferentDeviceKey' mod/host/build/outputs/androidTest-results
    grep -r --include='*.xml' 'androidWorkspaceRoundTrip' mod/host/build/outputs/androidTest-results
    grep -r --include='*.xml' 'serviceSurvivesCallerAndCancels' mod/host/build/outputs/androidTest-results
    grep -r --include='*.xml' 'frozenStartRollbackAndReport' mod/host/build/outputs/androidTest-results
    grep -r --include='*.xml' 'persistentFailureIsIsolated' mod/host/build/outputs/androidTest-results
    grep -r --include='*.xml' 'marketInstallOffline' mod/host/build/outputs/androidTest-results
    grep -r --include='*.xml' 'reviewBatchBeforeUpdating' mod/host/build/outputs/androidTest-results
    grep -r --include='*.xml' 'cachedDetailsBlockUpgradeUntilRefresh' mod/host/build/outputs/androidTest-results
    grep -r --include='*.xml' 'localCompatiblePreviewThenInstall' mod/host/build/outputs/androidTest-results
    grep -r --include='*.xml' 'unsupportedLocalArchiveDoesNotInstall' mod/host/build/outputs/androidTest-results
    grep -r --include='*.xml' 'importedStaticSkillsRunAndRemainReversible' mod/host/build/outputs/androidTest-results
    grep -r --include='*.xml' 'corruptNativeZipUsesOriginalError' mod/host/build/outputs/androidTest-results
    grep -r --include='*.xml' 'loadExampleRunsAfterNativeInstall' mod/host/build/outputs/androidTest-results
    grep -r --include='*.xml' 'directExampleRequiresPermissionAndReturnsResult' mod/host/build/outputs/androidTest-results
    grep -r --include='*.xml' 'templateExampleRunsAfterNativeInstall' mod/host/build/outputs/androidTest-results
    grep -r --include='*.xml' 'corruptHistoryRecordIsQuarantinedAndRepairable' mod/host/build/outputs/androidTest-results
    grep -r --include='*.xml' 'narrowManagerReadableAndPermissionCancel' mod/host/build/outputs/androidTest-results
    grep -r --include='*.xml' 'narrowModeSelectorsLocalizedAndIndependent' mod/host/build/outputs/androidTest-results
    grep -r --include='*.xml' 'offlineVmAndCatalogDiagnostics' mod/host/build/outputs/androidTest-results
    # Require real sample output, not an arbitrary emulator-dependent latency threshold.
    for measurement in isolated-vm-text-count 64-tools-cold-plan-and-enumerate 64-tools-warm-collision-filter 256-market-catalog-parse 128-installed-256-market-updates; do
      grep -F "$measurement warmup=" "$perf_log"
    done
    exit 0
  fi
  sleep 3
done
tail -40 "$RUNNER_TEMP/emulator.log"; exit 1
