#include <epoxy/egl.h>
#include <epoxy/gl.h>
#include <stdio.h>
#include <string.h>
#include <signal.h>
#include <errno.h>
#include <sys/prctl.h>
#include <sys/stat.h>
#include <sys/wait.h>
#include <unistd.h>
#include "vtest_server.h"

#ifdef __ANDROID__
/*
 * Experimental Mali support: "--angle-dir DIR" loads ANGLE's EGL and GLES from DIR
 * (the app's native library directory), so VirGL draws through ANGLE on the
 * phone's Vulkan driver instead of its OpenGL ES driver. Without the option the
 * server uses Android's own libraries exactly as before. vtest does not know the
 * option, so it is removed from argv before vtest_main() parses the rest.
 */
static int use_angle(int *argc,char **argv) {
    const char *dir=NULL;int out=1;
    for(int in=1;in<*argc;in++) {
        if(strcmp(argv[in],"--angle-dir")==0) {
            if(in+1>=*argc||argv[in+1][0]!='/'){fprintf(stderr,"--angle-dir needs an absolute directory\n");return -1;}
            dir=argv[++in];continue;
        }
        argv[out++]=argv[in];
    }
    argv[out]=NULL;*argc=out;
    if(!dir)return 0;
    static char egl[4096],gles1[4096],gles2[4096];
    if(snprintf(egl,sizeof egl,"%s/libEGL_angle.so",dir)>=(int)sizeof egl||
       snprintf(gles1,sizeof gles1,"%s/libGLESv1_CM_angle.so",dir)>=(int)sizeof gles1||
       snprintf(gles2,sizeof gles2,"%s/libGLESv2_angle.so",dir)>=(int)sizeof gles2){fprintf(stderr,"ANGLE directory path is too long\n");return -1;}
    if(access(egl,R_OK)!=0||access(gles2,R_OK)!=0){fprintf(stderr,"ANGLE libraries are missing from %s\n",dir);return -1;}
    /* Desktop GL requests also resolve to ANGLE, never to the phone's own driver. */
    epoxy_set_library_paths(egl,access(gles1,R_OK)==0?gles1:NULL,gles2,gles2);
    printf("TRASC GPU translation: ANGLE from %s\n",dir);
    return 1;
}
#endif

/* Query the real host driver before accepting any guest rendering commands. */
static int probe_driver(void) {
#ifdef __ANDROID__
    EGLDisplay display=eglGetDisplay(EGL_DEFAULT_DISPLAY);
#else
    EGLDisplay display=eglGetPlatformDisplayEXT(EGL_PLATFORM_SURFACELESS_MESA,EGL_DEFAULT_DISPLAY,NULL);
#endif
    EGLint major,minor,count;
    if(display==EGL_NO_DISPLAY||!eglInitialize(display,&major,&minor))goto fail;
    if(!eglBindAPI(EGL_OPENGL_ES_API))goto fail;
    const EGLint attributes[]={EGL_SURFACE_TYPE,EGL_PBUFFER_BIT,EGL_RENDERABLE_TYPE,EGL_OPENGL_ES3_BIT,EGL_NONE};
    EGLConfig config;
    if(!eglChooseConfig(display,attributes,&config,1,&count)||count!=1)goto fail;
    const EGLint context_attributes[]={EGL_CONTEXT_CLIENT_VERSION,3,EGL_NONE};
    EGLContext context=eglCreateContext(display,config,EGL_NO_CONTEXT,context_attributes);
    const EGLint surface_attributes[]={EGL_WIDTH,1,EGL_HEIGHT,1,EGL_NONE};
    EGLSurface surface=eglCreatePbufferSurface(display,config,surface_attributes);
    if(context==EGL_NO_CONTEXT||surface==EGL_NO_SURFACE||!eglMakeCurrent(display,surface,surface,context))goto fail;
    printf("TRASC GPU vendor: %s\n",glGetString(GL_VENDOR));
    printf("TRASC GPU renderer: %s\n",glGetString(GL_RENDERER));
    printf("TRASC GPU version: %s\n",glGetString(GL_VERSION));
    eglMakeCurrent(display,EGL_NO_SURFACE,EGL_NO_SURFACE,EGL_NO_CONTEXT);
    eglDestroySurface(display,surface);eglDestroyContext(display,context);eglTerminate(display);
    return 0;
fail:
    fprintf(stderr,"Android graphics driver initialization failed: EGL error 0x%x\n",eglGetError());
    return 1;
}
int main(int argc,char **argv) {
    umask(0077);setvbuf(stdout,NULL,_IOLBF,0);setvbuf(stderr,NULL,_IOLBF,0);
#ifdef __ANDROID__
    /* Before the probe fork, so the probe and every vtest worker load the same driver. */
    if(use_angle(&argc,argv)<0)return 1;
#endif
    pid_t parent=getppid();
    if(prctl(PR_SET_PDEATHSIG,SIGTERM)!=0||getppid()!=parent)return 1;
    /* Keep Android driver threads out of the parent that forks vtest workers. */
    pid_t launcher=getpid(),probe=fork();
    if(probe<0)return 1;
    if(probe==0) {
        if(prctl(PR_SET_PDEATHSIG,SIGKILL)!=0||getppid()!=launcher)_exit(1);
        _exit(probe_driver());
    }
    int status;
    while(waitpid(probe,&status,0)<0){if(errno!=EINTR)return 1;}
    if(!WIFEXITED(status)||WEXITSTATUS(status)!=0)return 1;
    return vtest_main(argc,argv);
}
