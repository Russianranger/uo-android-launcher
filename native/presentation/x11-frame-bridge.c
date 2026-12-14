#define _POSIX_C_SOURCE 200809L
#include "frame.h"
#include "transfer.h"
#include <X11/Xlib.h>
#include <X11/Xutil.h>
#include <X11/extensions/XShm.h>
#include <X11/extensions/Xfixes.h>
#include <X11/extensions/Xdamage.h>
#include <sys/ipc.h>
#include <sys/shm.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <sys/stat.h>
#include <arpa/inet.h>
#include <unistd.h>
#include <signal.h>
#include <errno.h>
#include <stdio.h>
#include <stdlib.h>
#include <time.h>
#include <sys/time.h>
#include <poll.h>
#include "input.h"
static int xerror;
/* Capture timing: 1 waits for XDamage after the minimum spacing; 0 keeps the fixed timer. */
static int on_change;
static int error_handler(Display *d,XErrorEvent *e){(void)d;xerror=e->error_code;return 0;}
static uint64_t now_ns(void){struct timespec t;clock_gettime(CLOCK_MONOTONIC,&t);return (uint64_t)t.tv_sec*1000000000+t.tv_nsec;}
struct frame_stats {uint64_t since,frames,capture_ns,send_ns,pace_ns,calls,bytes,requests,captures,idle,duplicates,window_queries,cursor_queries,pointer_queries,query_ns,diff_ns,cache_ns,region_requests,region_frames,full_bytes,wait_ns,change_waits,change_wakes;};
static void report(struct frame_stats *s,int final){
    uint64_t now=now_ns();if(!s->requests||(!final&&now-s->since<5000000000ull))return;
    double frames=s->frames?(double)s->frames:1,requests=(double)s->requests,captures=s->captures?(double)s->captures:1;
    fprintf(stderr,"{\"transport\":\"%s\",\"frames\":%llu,\"seconds\":%.3f,\"capture_ms_per_frame\":%.3f,\"send_ms_per_frame\":%.3f,\"pacing_ms_per_request\":%.3f,\"send_calls_per_frame\":%.3f,\"bytes_per_frame\":%.0f,\"requests\":%llu,\"captures\":%llu,\"idle_skips\":%llu,\"duplicate_skips\":%llu,\"window_queries\":%llu,\"cursor_queries\":%llu,\"pointer_queries\":%llu,\"query_ms_per_request\":%.3f,\"diff_ms_per_capture\":%.3f,\"cache_ms_per_frame\":%.3f,\"region_frames\":%llu,\"full_frames\":%llu,\"pixel_bytes\":%llu,\"full_frame_bytes\":%llu,\"delivered_pixel_fraction\":%.6f,\"capture_timing\":\"%s\",\"change_waits\":%llu,\"change_wakes\":%llu,\"change_wait_ms_per_request\":%.3f}\n",
        s->region_requests?"regions-v3":"batched-v2",(unsigned long long)s->frames,(now-s->since)/1e9,s->capture_ns/1e6/captures,s->send_ns/1e6/frames,s->pace_ns/1e6/requests,s->calls/frames,s->bytes/frames,
        (unsigned long long)s->requests,(unsigned long long)s->captures,(unsigned long long)s->idle,(unsigned long long)s->duplicates,(unsigned long long)s->window_queries,(unsigned long long)s->cursor_queries,(unsigned long long)s->pointer_queries,s->query_ns/1e6/requests,
        s->diff_ns/1e6/captures,s->cache_ns/1e6/frames,(unsigned long long)s->region_frames,(unsigned long long)(s->frames-s->region_frames),(unsigned long long)s->bytes,(unsigned long long)s->full_bytes,s->full_bytes?(double)s->bytes/s->full_bytes:0,
        on_change?"on_change":"timer",(unsigned long long)s->change_waits,(unsigned long long)s->change_wakes,s->wait_ns/1e6/requests);fflush(stderr);
    memset(s,0,sizeof(*s));s->since=now;
}
static int unchanged(int fd,uint32_t *header,int shared,struct frame_stats *stats){
    uint32_t wire[8];header[4]=0;header[6]=0;header[7]=2u|(unsigned)shared;
    for(int i=0;i<8;i++)wire[i]=htonl(header[i]);
    uint64_t calls=0;int result=trasc_send_all(fd,wire,sizeof(wire),&calls);report(stats,0);return result;
}
static void drain(Display *d,int damage_ready,int damage_event,int fixes_event,int *dirty,int *refresh_cursor,int *refresh_window){
    while(XPending(d)){
        XEvent event;XNextEvent(d,&event);
        if(damage_ready&&event.type==damage_event+XDamageNotify)*dirty=1;
        if(event.type==fixes_event+XFixesCursorNotify){*dirty=1;*refresh_cursor=1;}
        if(event.type==ConfigureNotify&&event.xconfigure.window==DefaultRootWindow(d)){*dirty=1;*refresh_window=1;}
    }
}
static void cursor(const XFixesCursorImage *c,int rx,int ry,XImage *image){
    if(!c)return;
    int left=rx-c->xhot,top=ry-c->yhot;
    for(unsigned y=0;y<c->height;y++)for(unsigned x=0;x<c->width;x++){
        int px=left+(int)x,py=top+(int)y;if(px<0||py<0||px>=image->width||py>=image->height)continue;
        uint32_t p=(uint32_t)c->pixels[y*c->width+x],alpha=p>>24;if(!alpha)continue;
        uint32_t *dst=(uint32_t *)(image->data+py*image->bytes_per_line)+px,v=*dst,result=0;
        for(unsigned shift=0;shift<24;shift+=8){unsigned value=((p>>shift)&255)+(((v>>shift)&255)*(255-alpha)+127)/255;result|=(value>255?255:value)<<shift;}
        *dst=result;
    }
}
int main(int argc,char **argv){
    signal(SIGPIPE,SIG_IGN);
    if(argc==3&&!strcmp(argv[1],"--input"))return input_server(argv[2]);
    int no_shm=0,timer=0;
    for(int i=3;i<argc;i++){
        if(!strcmp(argv[i],"--no-shm"))no_shm=1;
        else if(!strcmp(argv[i],"--timer"))timer=1;
        else argc=0;
    }
    if(argc<3){fprintf(stderr,"Usage: x11-frame-bridge socket fps [--no-shm] [--timer]\n");return 2;}
    int fps=atoi(argv[2]);if(fps!=30&&fps!=60)return 2;
    signal(SIGPIPE,SIG_IGN);XSetErrorHandler(error_handler);
    Display *d=XOpenDisplay(NULL);if(!d){fprintf(stderr,"No X display\n");return 3;}
    int fixes_event,fixes_error;if(!XFixesQueryExtension(d,&fixes_event,&fixes_error)){fprintf(stderr,"XFixes cursor capture required\n");return 3;}
    struct sockaddr_un addr={.sun_family=AF_UNIX};if(strlen(argv[1])>=sizeof(addr.sun_path))return 2;strcpy(addr.sun_path,argv[1]);
    int listener=socket(AF_UNIX,SOCK_STREAM,0);if(listener<0)return 4;
    umask(0077);unlink(argv[1]);if(bind(listener,(struct sockaddr *)&addr,sizeof(addr))||listen(listener,1))return 4;
    int damage_event=0,damage_error=0,damage_ready=XDamageQueryExtension(d,&damage_event,&damage_error);
    Damage damage=damage_ready?XDamageCreate(d,DefaultRootWindow(d),XDamageReportNonEmpty):0;
    XSelectInput(d,DefaultRootWindow(d),StructureNotifyMask);
    XFixesSelectCursorInput(d,DefaultRootWindow(d),XFixesDisplayCursorNotifyMask);
    on_change=damage_ready&&!timer;
    fprintf(stderr,"Change tracking: %s; exact pixel comparison enabled; capture timing: %s\n",damage_ready?"XDamage":"periodic capture fallback",
        on_change?"on change, at most once per frame interval":"fixed timer");
    uint32_t sequence=0;fprintf(stderr,"TRASC native Surface bridge ready, cap=%d; X11 readback retained\n",fps);fflush(stderr);
    for(;;){
        int fd=accept(listener,NULL,NULL);if(fd<0){if(errno==EINTR)continue;break;}
        struct timeval timeout={.tv_sec=5};setsockopt(fd,SOL_SOCKET,SO_SNDTIMEO,&timeout,sizeof(timeout));
        XImage *image=NULL;XShmSegmentInfo shm={.shmid=-1};int shared=0,lastw=0,lasth=0;uint64_t last=0;
        unsigned char *packed=NULL,*previous=NULL;size_t packed_capacity=0,previous_size=0;
        uint64_t last_capture=0;int pointer_x=-1,pointer_y=-1;struct frame_stats stats={.since=now_ns()};
        XWindowAttributes a={0};XFixesCursorImage *shape=NULL;
        uint64_t last_window_query=0,last_cursor_query=0;
        unsigned char request;
        while(recv(fd,&request,1,0)==1){
            if(request==TRASC_REQUEST_CAPABILITIES){
                uint32_t capability=htonl(TRASC_REGIONS_MAGIC);uint64_t calls=0;
                if(trasc_send_all(fd,&capability,sizeof(capability),&calls))break;
                continue;
            }
            if(request!=TRASC_REQUEST_FULL&&request!=TRASC_REQUEST_REGIONS)break;
            int regions=request==TRASC_REQUEST_REGIONS;
            uint64_t interval=1000000000u/(unsigned)fps,pacing=now_ns();
            /* The timer spaces requests; on-change spaces captures, then waits for the next frame below. */
            uint64_t since=on_change?last_capture:last,elapsed=pacing-since;
            if(since&&elapsed<interval){struct timespec wait={.tv_nsec=(long)(interval-elapsed)};while(nanosleep(&wait,&wait)&&errno==EINTR){}}
            stats.pace_ns+=now_ns()-pacing;last=now_ns();
            stats.requests++;stats.region_requests+=(unsigned)regions;
            uint64_t querying=now_ns();
            Window root,child;int rx=0,ry=0,wx=0,wy=0;unsigned mask=0;
            XQueryPointer(d,DefaultRootWindow(d),&root,&child,&rx,&ry,&wx,&wy,&mask);stats.pointer_queries++;
            int refresh_window=!last_window_query||querying-last_window_query>=2000000000ull;
            int refresh_cursor=!shape||querying-last_cursor_query>=2000000000ull;
            int dirty=!previous||rx!=pointer_x||ry!=pointer_y;
            pointer_x=rx;pointer_y=ry;
            drain(d,damage_ready,damage_event,fixes_event,&dirty,&refresh_cursor,&refresh_window);
            if(on_change&&!dirty&&querying-last_capture<2000000000ull){
                /* Nothing changed yet: wait up to one frame interval for the next one,
                 * so each game frame is captured as soon as it is drawn. */
                uint64_t waiting=now_ns(),deadline=waiting+interval;stats.change_waits++;
                struct pollfd fd_wait={.fd=ConnectionNumber(d),.events=POLLIN};
                for(uint64_t t=waiting;!dirty&&t<deadline;t=now_ns()){
                    if(!XPending(d)&&poll(&fd_wait,1,(int)((deadline-t+999999)/1000000))<=0)continue;
                    drain(d,damage_ready,damage_event,fixes_event,&dirty,&refresh_cursor,&refresh_window);
                }
                stats.change_wakes+=(unsigned)dirty;
                /* The cursor is drawn at the current pointer position. */
                XQueryPointer(d,DefaultRootWindow(d),&root,&child,&rx,&ry,&wx,&wy,&mask);stats.pointer_queries++;
                if(rx!=pointer_x||ry!=pointer_y)dirty=1;
                pointer_x=rx;pointer_y=ry;
                stats.wait_ns+=now_ns()-waiting;
            }
            // Event-driven caches, with a two-second refresh as a safety net.
            // Position still comes from every request, never the cached image.
            if(refresh_window){
                if(!XGetWindowAttributes(d,DefaultRootWindow(d),&a))break;
                last_window_query=querying;stats.window_queries++;
            }
            if(refresh_cursor){
                XFixesCursorImage *next=XFixesGetCursorImage(d);stats.cursor_queries++;
                if(shape)XFree(shape);
                shape=next;last_cursor_query=querying;dirty=1;
            }
            stats.query_ns+=now_ns()-querying;
            uint32_t header[8]={TRASC_MAGIC,(uint32_t)a.width,(uint32_t)a.height,(uint32_t)a.width*4,0,++sequence,(uint32_t)a.width*a.height*4,0};
            if(!trasc_frame_valid(header))break;
            int resized=a.width!=lastw||a.height!=lasth;
            dirty|=resized;
            if(damage_ready&&!dirty&&now_ns()-last_capture<2000000000ull){stats.idle++;if(unchanged(fd,header,shared,&stats))break;continue;}
            if(damage_ready)XDamageSubtract(d,damage,None,None);

            if(image&&(a.width!=lastw||a.height!=lasth)){if(shared){XShmDetach(d,&shm);XSync(d,False);shmdt(shm.shmaddr);image->data=NULL;}XDestroyImage(image);image=NULL;shared=0;}
            if(!image){
                lastw=a.width;lasth=a.height;xerror=0;
                const char *reason=no_shm?"disabled by diagnostic --no-shm":"MIT-SHM extension unavailable";int reason_errno=0,reason_xerror=0;
                if(!no_shm&&XShmQueryExtension(d)){
                    reason="XShmCreateImage failed";
                    image=XShmCreateImage(d,a.visual,(unsigned)a.depth,ZPixmap,NULL,&shm,(unsigned)a.width,(unsigned)a.height);
                    if(image){
                        shm.shmid=shmget(IPC_PRIVATE,(size_t)image->bytes_per_line*image->height,IPC_CREAT|0600);
                        if(shm.shmid<0){reason="shmget failed";reason_errno=errno;}
                        else{
                            shm.shmaddr=shmat(shm.shmid,NULL,0);shm.readOnly=False;
                            if(shm.shmaddr==(char *)-1){reason="shmat failed";reason_errno=errno;}
                            else{
                                image->data=shm.shmaddr;shared=XShmAttach(d,&shm);XSync(d,False);
                                if(xerror)shared=0;
                                if(!shared){reason="XShmAttach failed";reason_xerror=xerror;shmdt(shm.shmaddr);image->data=NULL;}
                            }
                            shmctl(shm.shmid,IPC_RMID,NULL);
                        }
                        if(!shared){image->data=NULL;XDestroyImage(image);image=NULL;}
                    }
                }
                fprintf(stderr,"Capture mode: %s; %dx%d; reason=%s; errno=%d; xerror=%d\n",shared?"MIT-SHM":"XGetImage",a.width,a.height,shared?"shared memory attached":reason,reason_errno,reason_xerror);fflush(stderr);
            }
            uint64_t capture=now_ns();last_capture=capture;stats.captures++;xerror=0;
            if(shared){if(!XShmGetImage(d,DefaultRootWindow(d),image,0,0,AllPlanes))break;}
            else {if(image)XDestroyImage(image);image=XGetImage(d,DefaultRootWindow(d),0,0,(unsigned)a.width,(unsigned)a.height,AllPlanes,ZPixmap);}
            if(!image||xerror||image->bits_per_pixel!=32||image->byte_order!=LSBFirst||image->red_mask!=0xff0000||image->green_mask!=0xff00||image->blue_mask!=0xff)break;
            cursor(shape,rx,ry,image);if(xerror)break;
            uint64_t captured=now_ns();header[4]=(uint32_t)((captured-capture)/1000);header[7]=(uint32_t)shared;
            stats.capture_ns+=captured-capture;
            uint32_t frame_bytes=header[6],region[4]={0,0,header[1],header[2]};
            uint64_t comparing=now_ns();
            int identical=!resized&&previous&&previous_size==frame_bytes&&
                !trasc_changed_region(previous,(unsigned char *)image->data,(size_t)image->bytes_per_line,header[1],header[2],regions,region);
            stats.diff_ns+=now_ns()-comparing;
            if(identical){stats.duplicates++;if(unchanged(fd,header,shared,&stats))break;continue;}
            uint64_t caching=now_ns();
            if(previous_size!=frame_bytes){unsigned char *next=realloc(previous,frame_bytes);if(!next)break;previous=next;previous_size=frame_bytes;}
            for(uint32_t y=region[1];y<region[1]+region[3];y++)
                memcpy(previous+(size_t)y*header[3]+region[0]*4,image->data+(size_t)y*image->bytes_per_line+region[0]*4,region[2]*4);
            stats.cache_ns+=now_ns()-caching;
            int partial=region[2]!=header[1]||region[3]!=header[2];
            if(partial){header[7]|=TRASC_REGION;header[6]=region[2]*region[3]*4;}
            uint32_t wire[8],wire_region[4];for(int i=0;i<8;i++)wire[i]=htonl(header[i]);
            for(int i=0;i<4;i++)wire_region[i]=htonl(region[i]);
            uint64_t sending=now_ns(),calls=0;
            if(trasc_send_all(fd,wire,sizeof(wire),&calls)||
                (partial&&trasc_send_all(fd,wire_region,sizeof(wire_region),&calls))||
                trasc_send_pixels(fd,image->data+(size_t)region[1]*image->bytes_per_line+region[0]*4,region[2]*4,(size_t)image->bytes_per_line,region[3],&packed,&packed_capacity,&calls))break;
            stats.frames++;stats.region_frames+=(unsigned)partial;stats.full_bytes+=frame_bytes;
            stats.send_ns+=now_ns()-sending;stats.calls+=calls;stats.bytes+=header[6];report(&stats,0);
        }
        if(image){if(shared){XShmDetach(d,&shm);XSync(d,False);shmdt(shm.shmaddr);image->data=NULL;}XDestroyImage(image);}
        if(shape)XFree(shape);
        report(&stats,1);free(packed);free(previous);close(fd);
    }
    if(damage_ready)XDamageDestroy(d,damage);
    close(listener);unlink(argv[1]);XCloseDisplay(d);return 0;
}
