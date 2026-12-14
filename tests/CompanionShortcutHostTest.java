package io.github.russianranger.trasc;

import java.io.*;
import java.util.*;

/** Check actual RFB wire events and held physical/pad state without a game server. */
public final class CompanionShortcutHostTest {
    static void check(boolean ok,String reason){if(!ok)throw new AssertionError(reason);}
    static final class Probe implements DisplayInput.Sink {
        final ByteArrayOutputStream wire=new ByteArrayOutputStream();
        final RfbConnection rfb=new RfbConnection(new ByteArrayInputStream(new byte[0]),wire,null);
        final DisplayInput input=new DisplayInput(this);
        public void key(int key,boolean down){
            try{rfb.key(key,down);}catch(IOException e){throw new AssertionError(e);}
        }
        public void shortcut(int modifier,int key) {
            try{rfb.shortcut(modifier,key);}catch(IOException e){throw new AssertionError(e);}
        }
        public void pointer(int x,int y,int buttons){}
        /** Wire offsets (in events) where a pause was queued. */
        final List<Integer> pauses=new ArrayList<>();
        public void pause(int ms){
            check(ms==DisplayInput.PREFIX_PAUSE_MS,"Unexpected pause length "+ms);
            pauses.add(wire.size()/8);
        }
        void typed(String value,boolean enter,List<Integer> expectedPauses,int... symbols)throws Exception {
            pauses.clear();input.text(value,enter);
            check(pauses.equals(expectedPauses),"Pauses for '"+value+"' were "+pauses+", expected "+expectedPauses);
            events(symbols);
        }
        void events(int... symbols)throws Exception {
            DataInputStream bytes=new DataInputStream(new ByteArrayInputStream(wire.toByteArray()));
            for(int expected:symbols){
                check(bytes.readUnsignedByte()==4,"RFB event must be a key");
                check(bytes.readUnsignedByte()==(expected>0?1:0),"Wrong key direction");
                check(bytes.readUnsignedShort()==0,"Nonzero RFB padding");
                check(bytes.readInt()==Math.abs(expected),"Wrong keysym for "+expected);
            }
            check(bytes.available()==0,"Extra events on the wire");
            wire.reset();
        }
    }
    public static void main(String[] args)throws Exception {
        Probe p=new Probe();DisplayInput input=p.input;
        input.action("ArrowUp",true);
        for(int n=1;n<=12;n++){
            int sym=0xffbd+n;
            check(input.tapShortcut("F"+n),"Missing function key");
            if(n==1)p.events(0xff52,sym,-sym);else p.events(sym,-sym);
        }
        check(!input.tapShortcut("ArrowUp"),"Retriggered a held movement key");
        check(input.tapShortcut("AltLeft+Digit3"),"Missing Alt+3");
        p.events(0xffe9,'3',-'3',-0xffe9);
        input.action("ArrowUp",false);
        p.events(-0xff52);
        check(input.tapShortcut("ShiftLeft+KeyB"),"Missing shifted key");
        p.events(0xffe1,'B',-'B',-0xffe1);
        check(input.tapShortcut("ControlLeft+F12"),"Missing Ctrl+F12");
        p.events(0xffe3,0xffc9,-0xffc9,-0xffe3);
        for(String bad:new String[]{null,"", "F0","F13","F1+F2","KeyQ+Digit3","ShiftLeft","AltLeft",
                "ControlLeft","MouseLeft","ClientMenu","None","LayerNext","Inherit","PointerDown",
                "AltLeft+ShiftLeft+KeyQ","/say abc","KeyA\nKeyB"}){
            check(!input.tapShortcut(bad),"Accepted invalid action "+bad);
        }
        p.events();
        input.key("physical:ctrl",0xffe4,true);
        check(!input.tapShortcut("F4"),"Unexpected modifier chord");
        input.key("physical:ctrl",0xffe4,false);
        p.events(0xffe4,-0xffe4);
        input.action("KeyB",true);
        check(!input.tapShortcut("ShiftLeft+KeyB"),"Clashed with held pad key");
        input.key("physical:b",'b',true);
        input.action("KeyB",false);
        check(!input.tapShortcut("KeyB"),"Clashed with still held hardware key");
        input.releaseAll();
        p.events('b',-'b');
        check(input.tapShortcut("KeyB"),"Tap failed after releasing hardware key");
        p.events('b',-'b');
        // Typed text: TazUO clears its chat box when it acts on a prefix, so the
        // rest must arrive after a pause, in order, with nothing dropped.
        p.typed("-syncfps",true,List.of(2),'-',-'-','s',-'s','y',-'y','n',-'n','c',-'c','f',-'f','p',-'p','s',-'s',0xff0d,-0xff0d);
        p.typed("--hi",false,List.of(2,4),'-',-'-','-',-'-','h',-'h','i',-'i');
        p.typed(": waves",false,List.of(4),':',-':',' ',-' ','w',-'w','a',-'a','v',-'v','e',-'e','s',-'s');
        p.typed("/1 hi",true,List.of(2),'/',-'/','1',-'1',' ',-' ','h',-'h','i',-'i',0xff0d,-0xff0d);
        p.typed("\\g",false,List.of(2),'\\',-'\\','g',-'g');
        p.typed("|a",false,List.of(2),'|',-'|','a',-'a');
        p.typed(",c",false,List.of(2),',',-',','c',-'c');
        p.typed("; w",false,List.of(4),';',-';',' ',-' ','w',-'w');
        p.typed("! y",false,List.of(4),'!',-'!',' ',-' ','y',-'y');
        p.typed("-",true,List.of(2),'-',-'-',0xff0d,-0xff0d);
        // Nothing follows: no pause to hold back later input.
        p.typed("-",false,List.of(),'-',-'-');
        p.typed("!",false,List.of(),'!',-'!');
        // Not prefixes: ordinary text is sent at once.
        p.typed("hello",true,List.of(),'h',-'h','e',-'e','l',-'l','l',-'l','o',-'o',0xff0d,-0xff0d);
        p.typed(":)",false,List.of(),':',-':',')',-')');
        p.typed("a-b",false,List.of(),'a',-'a','-',-'-','b',-'b');
        p.typed("",true,List.of(),0xff0d,-0xff0d);
        p.typed("-\u00e9\u20ac",false,List.of(2),'-',-'-',0xe9,-0xe9,0x010020ac,-0x010020ac);
        System.out.println("Companion RFB key taps, chords, concurrent movement and held-state checks passed");
        System.out.println("Typed text pauses after TazUO chat prefixes and keeps every character");
    }
}
