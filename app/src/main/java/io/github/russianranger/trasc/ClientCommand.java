package io.github.russianranger.trasc;

import java.util.*;

/**
 * The client runtime's PRoot command line. It has no Android dependencies, so host
 * tests and the CI client qualification run exactly the arguments the app runs.
 *
 * Android 16 and later can deny app hard links with EACCES (a Pixel 9 Pro on
 * Android 17). In the client guest, xauth locks its authority file with link(2), and
 * Xtigervnc makes its display lock the same way, so the client stopped with
 * "xauth: error in locking authority file". PRoot's link2symlink extension emulates
 * every hard link in the guest, as RealmCommand does for the Realm.
 */
final class ClientCommand {
    static final List<String> PROOT_OPTIONS=Collections.unmodifiableList(Arrays.asList("--kill-on-exit","--link2symlink","--sysvipc","-0"));
    static final List<String> RUNNER=Collections.unmodifiableList(Arrays.asList("/usr/bin/python3","/opt/uo-client/uo_client_runner.py"));
    private ClientCommand(){}
    static List<String> build(String proot,String root,String client,String dotnet,String prefix,String session,String logs,String backend,String tmp,List<String> entry){
        List<String> args=new ArrayList<>();args.add(proot);args.addAll(PROOT_OPTIONS);
        args.addAll(Arrays.asList("-r",root,"-b","/dev","-b","/proc","-b","/sys","-b",client+":/client","-b",dotnet+":/dotnet","-b",prefix+":/prefix",
            "-b",session+":/session","-b",logs+":/logs","-b",backend+":/opt/uo-client","-b",tmp+":/tmp","-w","/client",
            "/usr/bin/env","-i","HOME=/root","USER=root","PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin","LANG=C.UTF-8","TMPDIR=/tmp","PYTHONUNBUFFERED=1"));
        args.addAll(entry);return args;
    }
}
