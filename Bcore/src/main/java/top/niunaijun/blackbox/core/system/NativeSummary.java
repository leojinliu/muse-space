package top.niunaijun.blackbox.core.system;

import java.io.InputStream;
import java.io.IOException;
import java.util.Arrays;
import top.niunaijun.blackbox.core.system.notification.NotificationChecks.Event;

/** Android debuggerd/proto/tombstone.proto. Examine a bounded prefix only.
 * Only fixed categories from the crashing thread are returned. Never persist
 * bytes, addresses, names, messages, register values, or symbols. */
final class NativeSummary {
    private static final int LIMIT=512*1024;
    private static final class Cursor {
        final byte[] data;
        int pos;
        final int end;
        Cursor(byte[] data,int pos,int end){this.data=data;this.pos=pos;this.end=end;}
        int number() throws IOException {
            int n=0;
            for(int i=0;i<5 && pos<end;i++){
                int v=data[pos++]&255;
                if(i==4 && v>7)throw new IOException();
                n|=(v&127)<<(7*i);
                if(v<128)return n;
            }
            throw new IOException();
        }
        Cursor bytes() throws IOException {
            int n=number();
            if(n>end-pos)throw new IOException();
            int start=pos;
            pos+=n;
            return new Cursor(data,start,pos);
        }
        void skip(int tag) throws IOException {
            switch(tag&7){
                case 0:
                    for(int i=0;i<10 && pos<end;i++)if(data[pos++]>=0)return;
                    throw new IOException();
                case 1: pos+=8; break;
                case 2: bytes(); break;
                case 5: pos+=4; break;
                default: throw new IOException();
            }
            if(pos>end)throw new IOException();
        }
        boolean matches(String val,boolean suffix){
            int at=suffix?end-val.length():pos;
            if(at<pos || end-at<val.length())return false;
            for(int i=0;i<val.length();i++)if(data[at+i]!=val.charAt(i))return false;
            return true;
        }
        // Tombstone.signal_info (10), Signal.number (1). Ignore text, fault
        // address and sender. Never infer a signal from the stack or status.
        Event signal() throws IOException {
            while(pos<end){
                int k=number();
                if(k!=8){skip(k);continue;}
                switch(number()){
                    case 4: return Event.native_sig_ill;
                    case 5: return Event.native_sig_trap;
                    case 6: return Event.native_sig_abrt;
                    case 7: return Event.native_sig_bus;
                    case 8: return Event.native_sig_fpe;
                    case 11: return Event.native_sig_segv;
                    default: return Event.native_sig_other;
                }
            }
            return Event.native_sig_unknown;
        }
        Event frame() throws IOException {
            while(pos<end){
                int k=number();
                if(k!=50){skip(k);continue;}
                Cursor file=bytes();
                if(file.matches("/libblackbox.so",true))return Event.native_container;
                if(file.matches("/libhwui.so",true)||file.matches("/libEGL.so",true)||
                        file.matches("/libGLESv2.so",true))return Event.native_graphics;
                if(file.matches("/libc.so",true) &&
                        (file.matches("/apex/",false)||file.matches("/system/",false)))return Event.native_top_libc;
                if(file.matches("/libart.so",true))return Event.native_runtime;
                if(file.matches("/data/app/",false))return Event.native_app;
                if(file.matches("/apex/",false)||file.matches("/system/",false))return Event.native_system;
                return Event.native_other;
            }
            return Event.native_other;
        }
        Event thread(Event[] where) throws IOException {
            Event first=Event.native_other, primary=null, top=null, deeper=null;
            int frames=0;
            // Keep the previous first useful family. The top frame and first
            // deeper app/graphics/container frame are separate evidence.
            while(pos<end && frames<8){
                Event next;
                try {
                    int k=number();
                    if(k!=34){skip(k);continue;}
                    next=bytes().frame();
                } catch(IOException malformed) {
                    if(primary==null)throw malformed;
                    break;
                }
                if(frames++==0){
                    first=next==Event.native_top_libc?Event.native_system:next;
                    switch(next){
                        case native_top_libc: top=Event.native_top_libc; break;
                        case native_container: top=Event.native_top_container; break;
                        case native_graphics: top=Event.native_top_graphics; break;
                        case native_runtime: top=Event.native_top_runtime; break;
                        case native_app: top=Event.native_top_app; break;
                        case native_system: top=Event.native_top_system; break;
                        default: top=Event.native_top_other;
                    }
                }else if(deeper==null && next!=first){
                    if(next==Event.native_container)deeper=Event.native_stack_container;
                    if(next==Event.native_graphics)deeper=Event.native_stack_graphics;
                    if(next==Event.native_app)deeper=Event.native_stack_app;
                }
                if(primary==null && (next==Event.native_container || next==Event.native_graphics ||
                        next==Event.native_app || next==Event.native_runtime))primary=next;
            }
            if(where!=null && where.length>=4){
                where[2]=top;
                where[3]=deeper;
            }
            return primary!=null?primary:first;
        }
        Event inspect(int pid,int uid,Event[] where) throws IOException {
            Event signal=Event.native_sig_unknown;
            int process=-1,owner=-1,tid=-1;
            while(pos<end){
                int k=number();
                if(k==40)process=number();
                else if(k==48)tid=number();
                else if(k==56)owner=number();
                else if(k==82){
                    Cursor info=bytes();
                    try {signal=info.signal();} catch(IOException ignored){signal=Event.native_sig_unknown;}
                }
                else if(k==130 && process==pid && owner==uid && tid>0){
                    Cursor pair=bytes(),thread=null;
                    int id=0;
                    while(pair.pos<pair.end){
                        int field=pair.number();
                        if(field==8)id=pair.number();
                        else if(field==18)thread=pair.bytes();
                        else pair.skip(field);
                    }
                    if(id==tid && thread!=null){
                        Event result=thread.thread(where);
                        if(where!=null && where.length>1)where[1]=signal;
                        if(where!=null && where.length>0)where[0]=tid==pid?Event.native_main_thread:Event.native_worker_thread;
                        return result;
                    }
                }else skip(k);
            }
            return Event.native_unavailable;
        }
    }

    static Event read(InputStream input,int pid,int uid) {
        return read(input,pid,uid,null);
    }
    static Event read(InputStream input,int pid,int uid,Event[] where) {
        if(where!=null)Arrays.fill(where,null);
        if(input==null || pid<=0 || uid<=0)return Event.native_unavailable;
        byte[] prefix=new byte[LIMIT];
        try {
            int used=0;
            while(used<LIMIT){
                int n=input.read(prefix,used,LIMIT-used);
                if(n<=0)break;
                used+=n;
            }
            return new Cursor(prefix,0,used).inspect(pid,uid,where);
        } catch(IOException | RuntimeException malformed) {
            return Event.native_unavailable;
        } finally {Arrays.fill(prefix,(byte)0);}
    }
}
