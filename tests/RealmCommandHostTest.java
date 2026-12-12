package io.github.russianranger.trasc;

import java.util.*;

/** Checks the Realm PRoot command. "--print" emits it for the CI package-setup qualification. */
public final class RealmCommandHostTest {
    static void check(boolean condition,String message){if(!condition)throw new AssertionError(message);}
    public static void main(String[] args){
        if(args.length>0&&args[0].equals("--print")){print(Arrays.copyOfRange(args,1,args.length));return;}
        List<String> command=RealmCommand.build("/n/libproot.so","/h/rootfs","/h/work","/h/backend","/h/tmp/server",RealmCommand.ENGINE);
        int root=command.indexOf("-r"),env=command.indexOf("/usr/bin/env"),python=command.indexOf("/usr/bin/python3");
        check(command.get(0).equals("/n/libproot.so"),"PRoot must be the executable");
        int links=command.indexOf("--link2symlink");
        check(links>0&&links<root&&Collections.frequency(command,"--link2symlink")==1,"Realm PRoot must emulate hard links that Android denies");
        check(command.subList(1,root).containsAll(Arrays.asList("--kill-on-exit","-0")),"Existing PRoot options were dropped");
        check(command.get(root+1).equals("/h/rootfs"),"Wrong guest root");
        for(String bind:new String[]{"/dev","/proc","/h/work:/work","/h/backend:/opt/uo","/h/tmp/server:/tmp"})
            check(command.get(command.indexOf(bind)-1).equals("-b"),"Missing binding "+bind);
        check(command.get(command.indexOf("-w")+1).equals("/work"),"Wrong working directory");
        check(command.get(env+1).equals("-i"),"Guest environment must start empty");
        int git=command.indexOf("GIT_CONFIG_COUNT=1");
        check(git>env&&git<python&&command.subList(git,git+3).equals(RealmCommand.GIT_ENVIRONMENT),"Git must keep ordinary object files under link emulation");
        check(command.subList(python,command.size()).equals(RealmCommand.ENGINE),"Engine entry changed");
        System.out.println("Realm PRoot emulates denied hard links and keeps its bindings, environment and engine entry.");
    }
    static void print(String[] args){
        if(args.length<6||!args[5].equals("--"))throw new IllegalArgumentException("usage: --print proot rootfs work backend tmp -- [entry...]");
        List<String> entry=args.length>6?Arrays.asList(args).subList(6,args.length):RealmCommand.ENGINE;
        for(String arg:RealmCommand.build(args[0],args[1],args[2],args[3],args[4],entry)) {
            if(arg.indexOf('\n')>=0)throw new IllegalArgumentException("Arguments cannot contain newlines");
            System.out.println(arg);
        }
    }
}
