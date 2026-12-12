package io.github.russianranger.trasc;

import java.util.*;

/**
 * The Realm runtime's PRoot command line. It has no Android dependencies, so host
 * tests and the CI package qualification run exactly the arguments the app runs.
 *
 * Android's SELinux policy can deny app hard links with EACCES (seen on a Pixel 9
 * Pro running Android 16). Debian's dpkg calls link(2) for upgrade backups and for
 * every status database write (status-old), so without emulation no package step
 * can finish and dpkg stays interrupted. PRoot's link2symlink extension emulates
 * those links. Git already falls back to rename(2) when a link fails; the guest
 * keeps that layout, so source caches remain ordinary files.
 */
final class RealmCommand {
    static final List<String> PROOT_OPTIONS=Collections.unmodifiableList(Arrays.asList("--kill-on-exit","--link2symlink","-0"));
    static final List<String> GIT_ENVIRONMENT=Collections.unmodifiableList(Arrays.asList(
        "GIT_CONFIG_COUNT=1","GIT_CONFIG_KEY_0=core.createObject","GIT_CONFIG_VALUE_0=rename"));
    static final List<String> ENGINE=Collections.unmodifiableList(Arrays.asList("/usr/bin/python3","/opt/uo/engine.py","--token-file","/work/run/api-token"));
    private RealmCommand(){}
    static List<String> build(String proot,String rootfs,String work,String backend,String tmp,List<String> entry){
        List<String> args=new ArrayList<>();args.add(proot);args.addAll(PROOT_OPTIONS);
        args.addAll(Arrays.asList("-r",rootfs,"-b","/dev","-b","/proc","-b",work+":/work","-b",backend+":/opt/uo","-b",tmp+":/tmp","-w","/work",
            "/usr/bin/env","-i","HOME=/root","USER=root","PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin","LANG=C.UTF-8","TMPDIR=/tmp","PYTHONUNBUFFERED=1"));
        args.addAll(GIT_ENVIRONMENT);args.addAll(entry);return args;
    }
}
