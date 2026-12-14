package io.github.russianranger.trasc;

import java.util.*;

/** Shared held-state for touch, physical keys/mouse and saved controller bindings. */
final class DisplayInput {
    interface Sink {
        void key(int symbol,boolean down);void pointer(int x,int y,int buttons);
        void shortcut(int modifier,int key);
        default boolean relative(int dx,int dy,int buttons){return false;}
        default boolean buttons(int buttons){return false;}
        /** Delay the events queued after this, in order, without blocking the caller. */
        default void pause(int milliseconds){}
    }
    /** TazUO acts on a chat prefix during its next update and then clears the
     * whole input box, so letters that arrive together with the prefix are lost
     * ("-syncfps" became "cfps"). Typed text waits after each prefix, as a
     * person's typing would. A game update is normally a few milliseconds
     * apart; the margin covers the longer pauses of a busy frame. */
    static final int PREFIX_PAUSE_MS=250;
    /** Where typed text must pause: after "-" (client command), a second "-"
     * (UOAM chat), "/" "\" "|" "," or the two-character ": " "; " "! ". */
    static List<Integer> prefixBreaks(String value) {
        List<Integer> breaks=new ArrayList<>();
        if(value.startsWith("-")){breaks.add(1);if(value.startsWith("--"))breaks.add(2);}
        else if(!value.isEmpty()&&"/\\|,".indexOf(value.charAt(0))>=0)breaks.add(1);
        else if(value.length()>1&&":;!".indexOf(value.charAt(0))>=0&&value.charAt(1)==' ')breaks.add(2);
        return breaks;
    }
    private final Sink sink;
    private final Map<String,Integer> keys=new HashMap<>(),buttons=new HashMap<>();
    private final Map<Integer,Integer> keyCounts=new HashMap<>();
    private float x=400,y=300;
    private int width=800,height=600;
    private float remainderX,remainderY;
    DisplayInput(Sink sink){this.sink=sink;}
    void size(int w,int h){width=w;height=h;x=Math.min(x,w-1);y=Math.min(y,h-1);}
    static int symbol(String action) {
        if(action.matches("Key[A-Z]"))return action.charAt(3)+32;
        if(action.matches("Digit[0-9]"))return action.charAt(5);
        if(action.matches("F([1-9]|1[0-2])"))return 0xffbd+Integer.parseInt(action.substring(1));
        switch(action) {
            case "NumLock":return 0xff7f;case "Space":return 32;case "Enter":return 0xff0d;case "Escape":return 0xff1b;case "Tab":return 0xff09;case "Backspace":return 0xff08;
            case "ArrowLeft":return 0xff51;case "ArrowUp":return 0xff52;case "ArrowRight":return 0xff53;case "ArrowDown":return 0xff54;
            case "ShiftLeft":return 0xffe1;case "ControlLeft":return 0xffe3;case "AltLeft":return 0xffe9;
            case "Home":return 0xff50;case "End":return 0xff57;case "PageUp":return 0xff55;case "PageDown":return 0xff56;case "Insert":return 0xff63;case "Delete":return 0xffff;
            case "Minus":return '-';case "Equal":return '=';case "BracketLeft":return '[';case "BracketRight":return ']';case "Semicolon":return ';';case "Quote":return '\'';
            case "Comma":return ',';case "Period":return '.';case "Slash":return '/';case "Backslash":return '\\';case "Backquote":return '`';default:return 0;
        }
    }
    /** A complete, instantaneous lower-screen key tap. Never release a key held
     * by the pad or physical keyboard, or combine with a modifier already down. */
    boolean tapShortcut(String action) {
        if(action==null || !ControllerInput.ACTIONS.contains(action))return false;
        int split=action.indexOf('+');
        int modifier=split<0 ? 0 : symbol(action.substring(0,split));
        int key=symbol(action.substring(split+1));
        if(key==0 || isModifier(key) || (split>=0 && !isModifier(modifier)))return false;
        if(keyCounts.containsKey(key) || (key>='a' && key<='z' && keyCounts.containsKey(key-32)))return false;
        for(int held:keyCounts.keySet())if(isModifier(held))return false;
        if(modifier==0xffe1 && key>='a' && key<='z')key-=32;
        sink.shortcut(modifier,key);
        return true;
    }
    private static boolean isModifier(int key) {
        return (key>=0xffe1 && key<=0xffe4) || key==0xffe9 || key==0xffea;
    }
    void action(String action,boolean down) {
        if(action.startsWith("Mouse")){mouse("pad:"+action,action.equals("MouseLeft")?1:action.equals("MouseRight")?4:2,down);return;}
        int sym=symbol(action);
        if(sym>='a'&&sym<='z'&&keyCounts.containsKey(0xffe1))sym-=32;
        key("pad:"+action,sym,down);
    }
    void key(String source,int symbol,boolean down) {
        if(down) {
            if(symbol==0||keys.containsKey(source))return;
            keys.put(source,symbol);int count=keyCounts.getOrDefault(symbol,0)+1;keyCounts.put(symbol,count);if(count==1)sink.key(symbol,true);
        } else {
            Integer held=keys.remove(source);if(held==null)return;
            int count=keyCounts.get(held)-1;
            if(count==0){keyCounts.remove(held);sink.key(held,false);}else keyCounts.put(held,count);
        }
    }
    private int mask(){int mask=0;for(int button:buttons.values())mask|=button;return mask;}
    void mouse(String source,int button,boolean down){if(down)buttons.put(source,button);else buttons.remove(source);sendPointer(mask());}
    void move(float dx,float dy){
        float tx=remainderX+dx,ty=remainderY+dy;int ix=(int)tx,iy=(int)ty;
        if(sink.relative(ix,iy,mask())){remainderX=tx-ix;remainderY=ty-iy;x=Math.max(0,Math.min(width-1,x+dx));y=Math.max(0,Math.min(height-1,y+dy));}
        else{remainderX=remainderY=0;position(x+dx,y+dy);}
    }
    void position(float px,float py){x=Math.max(0,Math.min(width-1,px));y=Math.max(0,Math.min(height-1,py));sink.pointer(Math.round(x),Math.round(y),mask());}
    private void sendPointer(int mask){if(!sink.buttons(mask))sink.pointer(Math.round(x),Math.round(y),mask);}
    void wheel(int amount){for(int i=0;i<Math.min(10,Math.abs(amount));i++){sendPointer(mask()|(amount>0?8:16));sendPointer(mask());}}
    void text(String value,boolean enter) {
        int done=0;
        for(int end:prefixBreaks(value)) {
            type(value.substring(done,end));done=end;
            if(done<value.length()||enter)sink.pause(PREFIX_PAUSE_MS);
        }
        type(value.substring(done));
        if(enter){sink.key(0xff0d,true);sink.key(0xff0d,false);}
    }
    private void type(String value) {
        value.codePoints().forEach(cp->{int sym=cp=='\n'?0xff0d:cp=='\t'?0xff09:cp<=255?cp:0x01000000|cp;sink.key(sym,true);sink.key(sym,false);});
    }
    void releaseAll(){for(int sym:new ArrayList<>(keyCounts.keySet()))sink.key(sym,false);keys.clear();keyCounts.clear();buttons.clear();remainderX=remainderY=0;sendPointer(0);}
}
