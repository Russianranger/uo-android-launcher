#!/system/bin/sh
# UO Memento Mobile 0.2.22 only. Save and close the session, then close the app.
# In Termux: sh /sdcard/Download/UO-Memento-Backup-Fix.sh
# From a computer with USB debugging: adb shell -T sh -s < UO-Memento-Backup-Fix.sh
# Only the fixed process check and run-as command use shell/root privileges.
# The repair itself runs as the original app. No save data is copied or deleted.
set -eu
launch='
PATH=/system/bin
export PATH
for app in io.github.russianranger.uomemento.recovery io.github.russianranger.uomemento.thor; do
    if /system/bin/pidof "$app" >/dev/null; then
        echo "Please use Save & close session, then close both Memento apps in Android Settings and retry." >&2
        exit 1
    else
        [ "$?" = 1 ] || { echo "Could not check for a running Memento app." >&2; exit 1; }
    fi
done
exec /system/bin/run-as io.github.russianranger.uomemento.recovery /system/bin/sh -s
'
as_mobile() {
    case "$(/system/bin/id -u)" in
        0|2000) /system/bin/sh -c "$launch" ;;
        *)
            command -v su >/dev/null 2>&1 || {
                echo 'No su access. Use the ADB command at the top of this file.' >&2
                return 1
            }
            su -c "$launch" ;;
    esac
}
as_mobile <<'MEMENTO_APP'
set -eu
PATH=/system/bin
export PATH
fail() { echo "Stopped. $*" >&2; exit 1; }
uid=$(id -u)
case "$(pwd -P)" in
    /data/data/io.github.russianranger.uomemento.recovery|/data/user/0/io.github.russianranger.uomemento.recovery) ;;
    *) fail 'Unexpected app data directory.' ;;
esac
[ "$uid" -ge 10000 ] && [ "$(stat -c %u .)" = "$uid" ] || fail 'Expected the original app user.'
real_dir() {
    [ ! -L "$1" ] && [ -d "$1" ] && [ "$(stat -c %u "$1")" = "$uid" ] || fail "Unsafe or missing directory $1"
}
real_dir files
real_dir files/rootfs
real_dir files/rootfs/etc
marker=files/rootfs/etc/trasc-runtime.json
[ ! -L "$marker" ] && [ -f "$marker" ] || fail 'The original Realm runtime marker is missing.'
[ ! -e files/.session-restore-transaction ] && [ ! -L files/.session-restore-transaction ] || fail 'Finish the pending restore in Mobile first.'
client=files/work/client/runtime-fex-v1
paths=
# Check every existing path component before changing anything. No glob or
# recursion into the character, server, Wine prefix or game content.
inspect() {
    item=$1
    rest=$item
    dir=.
    while [ -n "$rest" ]; do
        part=${rest%%/*}
        case "$rest" in */*) rest=${rest#*/} ;; *) rest= ;; esac
        dir=$dir/$part
        [ ! -L "$dir" ] || fail "Refusing a symbolic link at $dir"
        [ -e "$dir" ] || return 0
        real_dir "$dir"
    done
    mode=$(stat -c %a "$dir") || fail "Cannot check $dir"
    case "$mode" in
        0|00|000|0000) paths="$paths $dir" ;;
        *) [ -r "$dir" ] && [ -x "$dir" ] || fail "Unexpected permissions at $dir ($mode). No changes made." ;;
    esac
}
for bind in opt/uo work dev proc tmp; do inspect "files/rootfs/$bind"; done
for bind in opt/uo-client client dotnet prefix session logs dev proc sys tmp; do inspect "$client/$bind"; done
count=0
for dir in $paths; do
    real_dir "$dir"
    case "$(stat -c %a "$dir")" in 0|00|000|0000) ;; *) fail "Permissions changed at $dir" ;; esac
    chmod 700 "$dir" || fail "Cannot repair $dir"
    [ "$(stat -c %a "$dir")" = 700 ] && [ -r "$dir" ] && [ -x "$dir" ] || fail "Cannot verify $dir"
    echo "Repaired $dir"
    count=$((count+1))
done
echo "Checked Mobile. Repaired $count runtime folders."
echo "Open UO Memento Mobile and retry the complete session export in Journal."
MEMENTO_APP
