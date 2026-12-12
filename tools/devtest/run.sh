#!/usr/bin/env bash
set -euo pipefail
export MSYS_NO_PATHCONV=1

: "${ANDROID_SERIAL:?Set ANDROID_SERIAL=27231FDH2005K7 before running this script}"
[[ "$ANDROID_SERIAL" == 27231FDH2005K7 ]] || { echo "Only the Pixel 7 test serial is supported." >&2; exit 2; }

here=$(cd -- "$(dirname -- "$0")" && pwd)
repo=$(cd -- "$here/../.." && pwd)
adb_exe=C:/Users/User/AppData/Local/Android/Sdk/platform-tools/adb.exe
java_home="${JAVA_HOME:-C:/Program Files/Eclipse Adoptium/jdk-17.0.21.10002-hotspot}"
scratch=C:/Users/User/.t3/projects/longshot-testrun
package=dev.longshot.pixel
service=$package/.CaptureService
remote_trace=/sdcard/Android/data/$package/files/trace
restorers=()
pending_report=()
marker=

adb() { "$adb_exe" -s "$ANDROID_SERIAL" "$@"; }
shell() {
    local command= argument
    for argument in "$@"; do
        command+=" '${argument//\'/\'\\\'\'}'"
    done
    adb shell "$command" | tr -d '\r'
}
report() { powershell.exe -NoProfile -ExecutionPolicy Bypass -File "$(cygpath -am "$here/report.ps1")" "$@"; }

fail() { echo "$*" >&2; exit 2; }
remember() {
    local command= quoted argument
    for argument in "$@"; do printf -v quoted '%q' "$argument"; command+=" $quoted"; done
    restorers+=("$command")
}
cleanup() {
    local code=$? i
    trap - EXIT
    set +e
    if ((${#pending_report[@]})); then report record "${pending_report[@]}"; fi
    for ((i=${#restorers[@]}-1; i>=0; i--)); do
        eval "${restorers[i]}" >/dev/null || { echo "Restore failed: ${restorers[i]}" >&2; code=2; }
    done
    exit "$code"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

restore_setting() {
    if [[ "$3" == null ]]; then shell settings delete "$1" "$2"; else shell settings put "$1" "$2" "$3"; fi
}
set_scoped() {
    local old
    old=$(shell settings get "$1" "$2")
    remember restore_setting "$1" "$2" "$old"
    shell settings put "$1" "$2" "$3"
}
enable_service() {
    local list
    list=$(shell settings get secure enabled_accessibility_services)
    case ":$list:" in
        *":$service:"*) ;;
        :null:|::) set_scoped secure enabled_accessibility_services "$service" ;;
        *) set_scoped secure enabled_accessibility_services "$list:$service" ;;
    esac
    if [[ "$(shell settings get secure accessibility_enabled)" != 1 ]]; then
        set_scoped secure accessibility_enabled 1
    fi
    for _ in {1..30}; do
        if service_bound; then return; fi
        sleep .2
    done
    fail 'Longshot service did not bind'
}
service_bound() {
    shell dumpsys activity services "$service" | awk '
        /requested=true received=true hasBound=true/ { bound=1 } END { exit !bound }'
}
awake() {
    set_scoped global stay_on_while_plugged_in 7
    shell input keyevent KEYCODE_WAKEUP
}
rotation() {
    [[ "$1" =~ ^[0-3]$ ]] || fail 'Rotation must be 0 through 3'
    set_scoped system accelerometer_rotation 0
    set_scoped system user_rotation "$1"
}
density() {
    local old
    [[ "$1" =~ ^[0-9]+$ ]] || fail 'Density must be a positive integer'
    old=$(shell wm density | sed -n 's/^Override density: //p')
    remember shell wm density "${old:-reset}"
    shell wm density "$1"
}
font() {
    [[ "$1" =~ ^[0-9]+(\.[0-9]+)?$ ]] || fail 'Font scale must be a number'
    set_scoped system font_scale "$1"
}
night() {
    local old
    [[ "$1" =~ ^(yes|no|auto)$ ]] || fail 'Night mode must be yes, no, or auto'
    old=$(shell cmd uimode night | sed -n 's/^Night mode: //p')
    [[ "$old" =~ ^(yes|no|auto|custom_bedtime|custom_schedule)$ ]] || fail "Cannot restore night mode: $old"
    remember shell cmd uimode night "$old"
    shell cmd uimode night "$1"
}
navigation() {
    local old new
    case "$1" in
        gesture) new=com.android.internal.systemui.navbar.gestural ;;
        3-button) new=com.android.internal.systemui.navbar.threebutton ;;
        *) fail 'Navigation must be gesture or 3-button' ;;
    esac
    old=$(shell cmd overlay list android | sed -n 's/^\[x\] \(com\.android\.internal\.systemui\.navbar\..*\)$/\1/p')
    [[ "$old" != *$'\n'* ]] || fail 'Multiple active navigation overlays'
    if [[ -n "$old" ]]; then remember shell cmd overlay enable-exclusive --category "$old"
    else remember shell cmd overlay disable "$new"; fi
    shell cmd overlay enable-exclusive --category "$new"
}
split() {
    local task=$1 side=$2 state
    [[ "$task" =~ ^[0-9]+$ && "$side" =~ ^[01]$ ]] || fail 'Split requires a task ID and side (0 or 1)'
    [[ "$(shell cmd activity supports-split-screen-multi-window)" == true ]] || fail 'Split screen unavailable'
    state=$(shell dumpsys activity service SystemUIService WMShell help)
    [[ "$state" == *'moveToSideStage'* ]] || fail 'SystemUI does not expose the split-screen shell commands'
    if split_active; then
        fail 'Split requires an initially fullscreen device'
    fi
    remember restore_setting system accelerometer_rotation "$(shell settings get system accelerometer_rotation)"
    remember restore_setting system user_rotation "$(shell settings get system user_rotation)"
    remember restore_split "$task" "$side"
    shell dumpsys activity service SystemUIService WMShell splitscreen moveToSideStage "$task" "$side"
    sleep 1
    split_active || fail 'SystemUI did not enter split screen'
}
split_active() {
    shell dumpsys activity activities | awk '
        /visible=true/ && tolower($0) ~ /mode=multi-window/ { active=1 } END { exit !active }'
}
restore_split() {
    if ! split_active; then return 0; fi
    if ! drag_split_divider "$2"; then
        shell dumpsys activity service SystemUIService WMShell splitscreen removeFromSideStage "$1"
    fi
    sleep 1
    ! split_active
}
split_bounds() {
    sed -nE "s/.*$1=\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\].*/\1,\2,\3,\4/p" |
        sed -n '1p'
}
drag_split_divider() {
    local side=$1 state first second divider left top right low unused x1 y1 x2 y2 x y end
    state=$(shell dumpsys activity service SystemUIService WMShell)
    first=$(split_bounds bounds1 <<< "$state")
    second=$(split_bounds bounds2 <<< "$state")
    divider=$(split_bounds dividerBounds <<< "$state")
    [[ -n "$first" && -n "$second" && -n "$divider" ]] || return 1
    IFS=, read -r left top unused unused <<< "$first"
    IFS=, read -r unused unused right low <<< "$second"
    IFS=, read -r x1 y1 x2 y2 <<< "$divider"
    x=$(((x1 + x2) / 2))
    y=$(((y1 + y2) / 2))
    if [[ "$state" == *'mIsLeftRightSplit=true'* ]]; then
        end=$((side == 0 ? left + 1 : right - 1))
        shell input swipe "$x" "$y" "$end" "$y" 650
    else
        end=$((side == 0 ? top + 1 : low - 1))
        shell input swipe "$x" "$y" "$x" "$end" 650
    fi
}

mark() {
    marker="devtest-$RANDOM-$RANDOM"
    shell log -p i -t LongshotDbg "$marker"
}
controls() {
    if [[ -z "$marker" ]]; then
        local pid
        pid=$(shell pidof "$package" || true)
        [[ -n "$pid" ]] || return 0
        adb logcat -d -s LongshotDbg:I --pid="$pid" -v raw | tr -d '\r' |
            awk '/^CONTROLS / { last=$0 } END { print last }'
        return
    fi
    adb logcat -d -s LongshotDbg:I -v raw | tr -d '\r' | awk -v marker="$marker" '
        $0 == marker { active=1; last="" } active && /^CONTROLS / { last=$0 } END { print last }'
}
wait_controls() {
    local wanted=$1 line attempt
    for ((attempt=0; attempt<${2:-120}; attempt++)); do
        line=$(controls)
        if [[ "$line" =~ $wanted ]]; then return; fi
        sleep .2
    done
    fail "Timed out waiting for $wanted (latest: $line)"
}
tap() {
    local label=$1 line x y
    line=$(controls)
    if [[ ! "$line" =~ (^|[[:space:]])$label=([0-9]+),([0-9]+) ]]; then
        fail "Control $label unavailable ($line)"
    fi
    x=${BASH_REMATCH[2]} y=${BASH_REMATCH[3]}
    mark
    if [[ "${2:-tap}" == hold ]]; then shell input swipe "$x" "$y" "$x" "$y" 800
    else shell input tap "$x" "$y"; fi
}
start_capture() {
    mark
    shell am start -n "$package/.CaptureShortcutActivity" --ez arm_only true
    wait_controls ' Capture='
    tap Capture
    wait_controls '^CONTROLS (READY|FINISHED|ARMED)( |$)'
}

capture_more() {
    local mode=$1 limit=$2 i
    if [[ "$mode" == rotate ]]; then
        [[ "$(controls)" == *' More='* ]] || fail 'No scroll area to rotate during capture'
        rotation 0
        tap More
        shell settings put system user_rotation 1
        wait_controls '^CONTROLS (FINISHED|READY)( |$)'
        return
    fi
    if [[ "$mode" == hold || "$mode" == stop ]]; then
        if [[ "$(controls)" != *' More='* ]]; then return; fi
        tap More hold
        if [[ "$mode" == stop ]]; then
            wait_controls ' Stop='
            tap Stop
        fi
        wait_controls '^CONTROLS (FINISHED|READY)( |$)' 1500
        return
    fi
    for ((i=0; i<limit; i++)); do
        [[ "$(controls)" == *' More='* ]] || return 0
        tap More
        wait_controls '^CONTROLS (READY|FINISHED)( |$)'
    done
    if [[ "$mode" == until && "$(controls)" == *' More='* ]]; then
        echo "More remained available after $limit steps" >&2
    fi
}

newest_trace() {
    shell ls -1t "$remote_trace" 2>/dev/null | sed -n '1p'
}
pull_trace() {
    local remote=$1 dest=$2
    [[ "$remote" =~ ^[0-9]+-[0-9]+$ ]] || fail "No trace session found: $remote"
    mkdir -p "$dest"
    adb pull "$remote_trace/$remote/." "$(cygpath -am "$dest")"
}
foreground() {
    shell dumpsys activity activities | awk -v app="$1/" '
        /topResumedActivity=/ && index($0, app) { active=1 } END { exit !active }'
}
bottom() {
    local dest=$1 swipes=$2 start_percent=$3 bounds x start end left top right low i previously= current= stable=0
    bounds=$(report bounds "$(cygpath -am "$dest")")
    [[ "$bounds" =~ ^[0-9]+,[0-9]+,[0-9]+,[0-9]+$ ]] || { echo 'No target for bottom reference' >&2; return 1; }
    IFS=, read -r left top right low <<< "$bounds"
    x=$(((left + right) / 2))
    start=$((top + (low - top) * start_percent / 100))
    end=$((top + (low - top) * 2 / 10))
    [[ "$start" -gt "$end" ]] || return 1
    for ((i=0; i<swipes; i++)); do
        shell input swipe "$x" "$start" "$x" "$end" 650 || return 1
        sleep .65
        adb exec-out screencap -p > "$dest/bottom.png" || return 1
        current=$(report fingerprint "$(cygpath -am "$dest")") || return 1
        [[ -n "$current" ]] || return 1
        if [[ "$previously" == "$current" ]]; then
            ((stable+=1))
            if ((stable >= 2)); then return; fi
        else stable=0; fi
        previously=$current
    done
    echo "Bottom reference did not stabilize after $swipes slow swipes" >&2
    return 1
}

stability() {
    local dest=$1 since=$2
    adb logcat -b crash -b system -d -T "$since" > "$dest/stability.log"
    if grep -Eq '(Process:|ANR in) dev\.longshot\.pixel([,:[:space:]]|$)' "$dest/stability.log"; then
        echo 'Longshot crashed or ANRed' >&2
        return 1
    fi
    [[ ":$(shell settings get secure enabled_accessibility_services):" == *":$service:"* &&
        "$(shell settings get secure accessibility_enabled)" == 1 ]] && service_bound
}

run() {
    local app=$1 scenario=$2
    shift 2
    local limit=45 mode=until bottom_limit=24 bottom_start=90 expected=end_of_page version device since dir previous remote path i
    local split_task= split_side= line
    local stable=yes found_bottom=no
    local -a options=() launch=() checker=()
    while (($#)); do
        case "$1" in
            --more) mode=tap; limit=$2; shift 2 ;;
            --max-more) limit=$2; shift 2 ;;
            --hold|--stop|--rotate) mode=${1#--}; shift ;;
            --bottom-swipes) bottom_limit=$2; shift 2 ;;
            --bottom-start) bottom_start=$2; shift 2 ;;
            --splice-band|--bottom-inset=*) checker+=("$1"); shift ;;
            --expect) expected=$2; shift 2 ;;
            --rotation|--density|--font|--night|--navigation) options+=("${1#--}" "$2"); shift 2 ;;
            --split) split_task=$2; split_side=$3; shift 3 ;;
            --) shift; launch=("$@"); break ;;
            *) fail "Unknown run option $1" ;;
        esac
    done
    [[ "$app" =~ ^[a-zA-Z0-9_.]+$ && "$limit" =~ ^[0-9]+$ && "$bottom_limit" =~ ^[0-9]+$ ]] || fail 'Invalid app or limit'
    [[ "$bottom_start" =~ ^[2-9][0-9]$ && "$bottom_start" -gt 20 ]] || fail 'Bottom swipe start must be 21 through 99 percent'
    [[ "$scenario" != *$'\t'* && "$scenario" != *$'\n'* ]] || fail 'Scenario must fit in one TSV field'
    version=$(shell dumpsys package "$app" | sed -n 's/^[[:space:]]*versionName=//p' | sed -n '1p')
    device="$(shell getprop ro.product.model) ($ANDROID_SERIAL, Android $(shell getprop ro.build.version.release))"
    dir="$scratch/results/$(date +%Y%m%d-%H%M%S)-$app-$RANDOM"
    mkdir -p "$dir"
    pending_report=("$(cygpath -am "$dir")" "$device" "$app@$version" "$scenario" "$expected" no "$bottom_limit" no)
    since=$(shell date '+%m-%dT%H:%M:%S.000' | tr T ' ')
    awake
    enable_service
    line=$(controls)
    if [[ "$line" == *' Discard_capture='* ]]; then tap Discard_capture; wait_controls '^CONTROLS OFF$'
    elif [[ "$line" == *' Close='* ]]; then tap Close; wait_controls '^CONTROLS OFF$'
    elif [[ "$line" == *' Dismiss_preview='* ]]; then tap Dismiss_preview; wait_controls '^CONTROLS OFF$'; fi
    for ((i=0; i<${#options[@]}; i+=2)); do
        "${options[i]}" "${options[i+1]}"
    done
    previous=$(newest_trace || true)
    if ((${#launch[@]})); then shell am start -W "${launch[@]}"; sleep 2; fi
    if [[ -n "$split_task" ]]; then split "$split_task" "$split_side"; fi
    foreground "$app" || fail "Expected $app in the foreground"
    start_capture
    capture_more "$mode" "$limit"
    if [[ "$(controls)" == *' Save='* ]]; then
        tap Save
        wait_controls '(^CONTROLS SAVED( |$)| Save=)'
        if [[ "$(controls)" == *' Dismiss_preview='* ]]; then tap Dismiss_preview; wait_controls '^CONTROLS OFF$'
        elif [[ "$(controls)" == 'CONTROLS SAVED'* ]]; then wait_controls '^CONTROLS OFF$'; fi
    elif [[ "$(controls)" == *' Close='* ]]; then tap Close; fi

    remote=$(newest_trace || true)
    if [[ -n "$remote" && "$remote" != "$previous" ]]; then
        pull_trace "$remote" "$dir"
        path=$(report path "$(cygpath -am "$dir")")
        if [[ "$path" =~ ^/(sdcard|storage/emulated/0)/Pictures/Longshot/Longshot-[0-9a-f]+\.png$ ]]; then
            adb pull "$path" "$(cygpath -am "$dir/saved.png")"
            checker+=("$(cygpath -am "$dir/saved.png")")
            if ((bottom_limit > 0)) && foreground "$app"; then
                if bottom "$dir" "$bottom_limit" "$bottom_start"; then found_bottom=yes; fi
                if [[ -s "$dir/bottom.png" ]]; then checker+=("$(cygpath -am "$dir/bottom.png")"); fi
            fi
        fi
    fi
    stability "$dir" "$since" || stable=no
    "$java_home/bin/java.exe" -Dfile.encoding=UTF-8 "$(cygpath -am "$here/Checker.java")" "$(cygpath -am "$dir")" "${checker[@]}" |
        tee "$dir/checker.txt" || true
    pending_report=()
    report record "$(cygpath -am "$dir")" "$device" "$app@$version" "$scenario" "$expected" "$stable" "$bottom_limit" "$found_bottom"
}

sweep() {
    local file=$1 app scenario uri action code=0
    while IFS=$'\t' read -r app scenario action uri; do
        uri=${uri%$'\r'}
        [[ -n "$app" && "$app" != \#* ]] || continue
        if [[ -z "$(shell pm path "$app")" ]]; then echo "Skipping uninstalled $app"; continue; fi
        local -a launch=(-a "${action:-android.intent.action.MAIN}" -p "$app")
        if [[ -n "$uri" && "$uri" != - ]]; then launch+=(-d "$uri")
        elif [[ "$action" == android.intent.action.MAIN ]]; then launch+=(-c android.intent.category.LAUNCHER); fi
        bash "$here/run.sh" run "$app" "$scenario" -- "${launch[@]}" || code=1
    done < "$file"
    return "$code"
}

case "${1:-}" in
    install)
        adb install -r "$(cygpath -am "${2:-$repo/app/build/outputs/apk/debug/app-debug.apk}")"
        enable_service ;;
    run) shift; run "$@" ;;
    sweep) shift; sweep "$@" ;;
    *)
        echo 'Usage: run.sh install [apk] | run <package> <scenario> [options] [-- am-start-args...] | sweep <scenarios.tsv>' >&2
        exit 2 ;;
esac
