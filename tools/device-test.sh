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
    # Preserve real runtime, layout and synthetic display evidence.
    perf_log="$RUNNER_TEMP/rikka-perf.log"
    adb logcat -v brief RikkaPerf:I RikkaFit:I DisplayProof:I '*:S' > "$perf_log" &
    perf_pid=$!
    result=0
    ./gradlew :mod:plugin-runtime:connectedDebugAndroidTest :mod:host:connectedDebugAndroidTest --stacktrace || result=$?
    # The app's display fixture is a fresh debug install, with no real user data or model requests.
    adb shell svc wifi disable
    adb shell svc data disable
    # AGP 9.4.1 uses an ambiguous CSV transport for runner arguments. One
    # generated JUnit4 suite per selected module retains all classes/rows
    # and runs each task once, so its connected XML is not overwritten.
    python3 ../tools/device-suites.py .
    app_result=0
    ./gradlew :app:connectedGithubDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=me.rerere.mod.ci.AppDeviceSuite -Pandroid.enableAdditionalTestOutput=true --stacktrace || app_result=$?
    speech_result=0
    ./gradlew :speech:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=me.rerere.mod.ci.SpeechDeviceSuite --stacktrace || speech_result=$?
    kill "$perf_pid" 2>/dev/null || true
    wait "$perf_pid" 2>/dev/null || true
    cat "$perf_log"
    python3 ../tools/device-reports.py
    if (( result != 0 )); then exit "$result"; fi
    if (( app_result != 0 )); then exit "$app_result"; fi
    if (( speech_result != 0 )); then exit "$speech_result"; fi
    # Collect only the three known synthetic screenshots from the fresh debug fixture.
    proof_dir="$RUNNER_TEMP/display-proof"
    mkdir "$proof_dir"
    for screenshot in display-narrow-zh-light display-narrow-en-dark display-wide-en-dark; do
      grep -F "$screenshot.png" "$perf_log"
      # AGP transfers additional test output before uninstalling the fixture app.
      mapfile -d '' -t actual < <(find app/build/outputs/connected_android_test_additional_output -type f -name "$screenshot.png" -print0)
      [[ ${#actual[@]} == 1 ]]
      cp -- "${actual[0]}" "$proof_dir/$screenshot.png"
    done
    python3 ../tools/display-proof.py "$proof_dir" "$perf_log"
    # Require the real UI measurements from each successful regression, not just a fixture's name.
    for role in title detail; do
      count=$(grep -Ec "candidate-layout role=$role .*overflow=false ellipsis=false" "$perf_log")
      (( count >= 5 ))
      echo "UI candidate $role fully visible layout samples=$count"
      grep -E "candidate-layout role=$role .*overflow=false ellipsis=false" "$perf_log"
    done
    grep -E 'candidate-viewport .*distinct_selection=true' "$perf_log"
    for action in market zip github; do grep -E "install-sheet-action action=$action .*reachable=true callback=true" "$perf_log"; done
    grep -E 'empty-panel-manage .*reachable=true callback=true' "$perf_log"
    # Require real sample output, not an arbitrary emulator-dependent latency threshold.
    for measurement in isolated-vm-text-count 64-tools-cold-plan-and-enumerate 64-tools-warm-collision-filter 256-market-catalog-parse 128-installed-256-market-updates; do
      grep -F "$measurement warmup=" "$perf_log"
    done
    exit 0
  fi
  sleep 3
done
tail -40 "$RUNNER_TEMP/emulator.log"; exit 1
