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
        System.out.println("Companion RFB key taps, chords, concurrent movement and held-state checks passed");
    }
}
