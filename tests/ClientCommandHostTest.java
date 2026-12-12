package io.github.russianranger.trasc;

import java.util.*;

/**
 * Checks the client PRoot command. "--print" emits it for the CI client qualification,
 * and "--print-options" emits only the PRoot options for the FEX runtime probes.
 */
public final class ClientCommandHostTest {
    static void check(boolean condition,String message){if(!condition)throw new AssertionError(message);}
    public static void main(String[] args){
        if(args.length>0&&args[0].equals("--print")){print(Arrays.copyOfRange(args,1,args.length));return;}
        if(args.length==1&&args[0].equals("--print-options")){for(String option:ClientCommand.PROOT_OPTIONS)System.out.println(option);return;}
        List<String> command=ClientCommand.build("/n/libproot.so","/h/work/client/runtime-fex-v1","/h/work/client/current","/h/work/client/dotnet",
            "/h/work/client/prefix-fex-v1","/h/tmp/client/session","/h/work/logs","/h/client-backend","/h/tmp/client/tmp",ClientCommand.RUNNER);
        // The 0.3.0 command line, which stopped at xauth on Android 17. Only link emulation may differ.
        List<String> previous=Arrays.asList("/n/libproot.so","--kill-on-exit","--sysvipc","-0","-r","/h/work/client/runtime-fex-v1",
            "-b","/dev","-b","/proc","-b","/sys","-b","/h/work/client/current:/client","-b","/h/work/client/dotnet:/dotnet","-b","/h/work/client/prefix-fex-v1:/prefix",
            "-b","/h/tmp/client/session:/session","-b","/h/work/logs:/logs","-b","/h/client-backend:/opt/uo-client","-b","/h/tmp/client/tmp:/tmp","-w","/client",
            "/usr/bin/env","-i","HOME=/root","USER=root","PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin","LANG=C.UTF-8","TMPDIR=/tmp","PYTHONUNBUFFERED=1",
            "/usr/bin/python3","/opt/uo-client/uo_client_runner.py");
        int root=command.indexOf("-r"),links=command.indexOf("--link2symlink");
        check(command.get(0).equals("/n/libproot.so"),"PRoot must be the executable");
        check(links>0&&links<root&&Collections.frequency(command,"--link2symlink")==1,"Client PRoot must emulate hard links that Android denies");
        List<String> withoutLinks=new ArrayList<>(command);withoutLinks.remove("--link2symlink");
        check(withoutLinks.equals(previous),"Client PRoot options, bindings, environment or runner entry changed:\n"+withoutLinks);
        check(command.subList(1,root).equals(ClientCommand.PROOT_OPTIONS),"PRoot options must come before the guest root");
        System.out.println("Client PRoot emulates denied hard links and keeps its bindings, environment and runner entry.");
    }
    static void print(String[] args){
        if(args.length<10||!args[9].equals("--"))throw new IllegalArgumentException("usage: --print proot root client dotnet prefix session logs backend tmp -- [entry...]");
        List<String> entry=args.length>10?Arrays.asList(args).subList(10,args.length):ClientCommand.RUNNER;
        for(String arg:ClientCommand.build(args[0],args[1],args[2],args[3],args[4],args[5],args[6],args[7],args[8],entry)) {
            if(arg.indexOf('\n')>=0)throw new IllegalArgumentException("Arguments cannot contain newlines");
            System.out.println(arg);
        }
    }
}
