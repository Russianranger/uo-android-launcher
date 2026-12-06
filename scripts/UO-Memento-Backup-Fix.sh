#!/system/bin/sh
# UO Memento Mobile 0.2.22, backup repair v2. Close both apps after saving.
# Termux: /system/bin/sh /sdcard/Download/uo-fix2.sh
# Computer: adb shell -T sh -s < uo-fix2.sh
# No commands are read from su or run-as stdin. Only the old app user repairs
# its own inaccessible PRoot bind directories. The APK needs no root access.
echo "[1/3] UO Memento backup repair v2 started."
set -u
stop() { echo "STOPPED. $*" >&2; exit 1; }
# The app command is fixed text. No path, argument or environment data from
# the caller is inserted into it. Keep this as one quoted argument to sh -c.
app_code='
set -eu;
PATH=/system/bin; export PATH;
fail() { echo "Stopped. $*" >&2; exit 1; };
uid=$(id -u) || fail "Cannot check the app user.";
case "$(pwd -P)" in
    /data/data/io.github.russianranger.uomemento.recovery|/data/user/0/io.github.russianranger.uomemento.recovery) ;;
    *) fail "Unexpected app data directory." ;;
esac;
[ "$uid" -ge 10000 ] && [ "$(stat -c %u .)" = "$uid" ] || fail "Expected the original app user.";
real_dir() {
    [ ! -L "$1" ] && [ -d "$1" ] && [ "$(stat -c %u "$1")" = "$uid" ] || fail "Unsafe or missing directory $1";
};
real_dir files;
real_dir files/rootfs;
real_dir files/rootfs/etc;
marker=files/rootfs/etc/trasc-runtime.json;
[ ! -L "$marker" ] && [ -f "$marker" ] || fail "Missing original Realm runtime marker.";
[ ! -e files/.session-restore-transaction ] && [ ! -L files/.session-restore-transaction ] || fail "Finish the pending restore first.";
paths=;
inspect() {
    rest=$1; dir=.;
    while [ -n "$rest" ]; do
        part=${rest%%/*};
        case "$rest" in */*) rest=${rest#*/} ;; *) rest= ;; esac;
        dir=$dir/$part;
        [ ! -L "$dir" ] || fail "Refusing link $dir";
        [ -e "$dir" ] || return 0;
        real_dir "$dir";
    done;
    mode=$(stat -c %a "$dir") || fail "Cannot check $dir";
    case "$mode" in
        0|00|000|0000) paths="$paths $dir" ;;
        *) [ -r "$dir" ] && [ -x "$dir" ] || fail "Unexpected mode $mode at $dir" ;;
    esac;
};
repair() {
    echo "Opened Mobile as app user $uid.";
    for bind in opt/uo work dev proc tmp; do inspect "files/rootfs/$bind"; done;
    for bind in opt/uo-client client dotnet prefix session logs dev proc sys tmp; do inspect "files/work/client/runtime-fex-v1/$bind"; done;
    count=0;
    for dir in $paths; do
        real_dir "$dir";
        case "$(stat -c %a "$dir")" in 0|00|000|0000) ;; *) fail "Permissions changed at $dir" ;; esac;
        chmod 700 "$dir" || fail "Cannot repair $dir";
        [ "$(stat -c %a "$dir")" = 700 ] && [ -r "$dir" ] && [ -x "$dir" ] || fail "Cannot verify $dir";
        echo "Repaired $dir";
        count=$((count+1));
    done;
    echo "Checked Mobile. Repaired $count runtime folders.";
    echo "MEMENTO_V2_VERIFIED";
};
repair
'
# Use a single line, including when su is a wrapper. The payload is static
# shell source and must never contain a single quote.
case "$app_code" in *"'"*) stop "Invalid embedded command." ;; esac
check='PATH=/system/bin; export PATH;
for app in io.github.russianranger.uomemento.recovery io.github.russianranger.uomemento.thor; do
    if /system/bin/pidof "$app" >/dev/null; then
        echo "Save and close the session, then force stop both apps and retry." >&2; exit 2;
    else
        [ "$?" = 1 ] || { echo "Could not check for a running Memento app." >&2; exit 3; };
    fi;
done;
exec /system/bin/run-as io.github.russianranger.uomemento.recovery /system/bin/sh -c'
# Join the literal lines locally, before asking for Android privileges.
launch=
while IFS= read -r line; do launch="$launch$line "; done <<COMMAND
$check '$app_code'
COMMAND
caller=$(/system/bin/id -u) || stop "Cannot check the Android user."
case "$caller" in
    0|2000) echo "[2/3] Checking Mobile with Android run-as."
        result=$(/system/bin/sh -c "$launch" 2>&1); rc=$? ;;
    *) command -v su >/dev/null 2>&1 || stop "No su command. Use ADB from a computer."
        echo "[2/3] Requesting Termux root access for Android run-as."
        result=$(su -c "$launch" 2>&1); rc=$? ;;
esac
[ -z "$result" ] || echo "$result"
[ "$rc" -eq 0 ] || stop "Android command exited with code $rc. Keep Mobile installed."
case "$result" in
    *MEMENTO_V2_VERIFIED) echo "[3/3] VERIFIED. Open Mobile and retry the Journal backup before pressing Play." ;;
    *) stop "Android returned without verification. Keep Mobile installed. Try the USB ADB command." ;;
esac
