"""Runs inside the client guest for scripts/check-client-links.sh.

Steps (one per guest launch):
  xauth       the 0.3.0 runner's cookie step: xauth, which locks with link(2)
  hard-links  link(2) in /session and /tmp, the app-storage folders the runner uses
  x-lock      Xtigervnc with the 0.3.0 flags, which make its display lock with link(2)
  display     the 0.3.1 display start: written cookie, Xtigervnc -nolock, and an
              authenticated X client (a client without the cookie must be refused)
  prefix      the runner's Wine prefix setup (wineboot, cmd, server stop) under
              libexecmod-model.so, the CI model of Android's execmod denial, with
              the deployed execmod fallback in front of it (0.3.2)
  prefix-0.3.1  the same without the fallback, as 0.3.1 ran on the Pixel 9 Pro
After a prefix step, every emulated hard link (.l2s. chain) must resolve.
"""
import os
from pathlib import Path
import secrets
import subprocess
import sys
import time

sys.path.insert(0,'/opt/uo-client')
import uo_client_runner as runner

SESSION=Path('/session')
REQUEST={'resolution':'1280x720','display_fps':30}
CONNECT=("import ctypes;x=ctypes.CDLL('libX11.so.6');x.XOpenDisplay.restype=ctypes.c_void_p;"
         "x.XOpenDisplay.argtypes=[ctypes.c_char_p];raise SystemExit(0 if x.XOpenDisplay(b':8') else 1)")


def xauth():
    authority=SESSION/'Xauthority'
    authority.touch(mode=0o600)
    cookie=secrets.token_hex(16)
    result=subprocess.run(['xauth','-f',str(authority),'add',':8','.',cookie],capture_output=True,text=True,timeout=60)
    print(result.stdout+result.stderr,end='')
    if result.returncode:return result.returncode
    listing=subprocess.run(['xauth','-i','-f',str(authority),'list'],capture_output=True,text=True,timeout=60,check=True).stdout
    if cookie not in listing:
        print('xauth did not store the cookie:',listing);return 1
    print('XAUTH_OK');return 0


def hard_links():
    for folder in (SESSION,Path('/tmp')):
        source,link=folder/'link-source',folder/'link-target'
        source.write_text('memento')
        os.link(source,link)
        if link.read_text()!='memento':raise RuntimeError('link does not show the source')
        print(folder,'links reported:',os.stat(source).st_nlink)
        link.unlink()
        if source.read_text()!='memento':raise RuntimeError('removing the link changed the source')
    print('HARD_LINKS_OK');return 0


def connects(authority):
    environment=dict(os.environ,DISPLAY=':8',XAUTHORITY=str(authority))
    return subprocess.run([sys.executable,'-c',CONNECT],env=environment,stderr=subprocess.DEVNULL,timeout=60).returncode==0


def start_display(command):
    runner.write_xauthority(SESSION/'Xauthority','8',secrets.token_bytes(16))
    (SESSION/'empty-authority').write_bytes(b'')
    with open('/logs/client-links-xtigervnc.log','w') as log:
        server=subprocess.Popen(command,stdout=log,stderr=subprocess.STDOUT)
    for _ in range(300):
        if server.poll() is not None:
            print(Path('/logs/client-links-xtigervnc.log').read_text()[-3000:])
            print('Xtigervnc exited with',server.returncode);return None
        if (SESSION/'display.sock').exists() and Path('/tmp/.X11-unix/X8').exists():return server
        time.sleep(.1)
    stop(server);print('Xtigervnc did not become ready');return None


def stop(server):
    server.terminate()
    try:server.wait(timeout=30)
    except subprocess.TimeoutExpired:server.kill();server.wait()


def serve(command,marker):
    server=start_display(command)
    if not server:return 1
    try:
        if not connects(SESSION/'Xauthority'):
            print('An X client with the cookie was refused');return 1
        if connects(SESSION/'empty-authority'):
            print('An X client without the cookie connected: authority is not enforced');return 1
    finally:
        stop(server)
    print(marker);return 0


def x_lock():
    command=runner.display_command(REQUEST,'/session/Xauthority')
    command.remove('-nolock')
    return serve(command,'X_LOCK_OK')


def display():
    return serve(runner.display_command(REQUEST,'/session/Xauthority'),'DISPLAY_AUTH_OK')


MODEL='/opt/uo-client/libexecmod-model.so'
LINK_ROOTS=('/prefix','/session','/tmp','/client','/dotnet','/logs','/root','/etc','/var','/opt/wine')


def emulated_links():
    """Count names in emulated hard links; list any that do not resolve in the guest."""
    count,broken=0,[]
    for top in LINK_ROOTS:
        for folder,folders,files in os.walk(top):
            for name in folders+files:
                path=os.path.join(folder,name)
                target=os.readlink(path) if os.path.islink(path) else ''
                if name.startswith('.l2s.') or '.l2s.' in target:
                    count+=1
                    if not os.path.exists(path):broken.append(path+' -> '+target)
    return count,broken


def prepare_prefix(fallback):
    os.environ['LD_PRELOAD']=MODEL
    request={'runtime_backend':runner.RUNTIME_ID,'mode':'client','renderer':'software','resolution':'1280x720',
             'display_fps':30,'audio':False,'client':{'self_contained':True,'executable':'TazUO.exe','settings':'settings.json','assets':'.'}}
    supervisor=runner.Supervisor(request)
    preload=supervisor.env['LD_PRELOAD'].split()
    expected=['/opt/uo-client/libmemento-execmod.so',MODEL] if fallback else [MODEL]
    if not fallback:supervisor.env['LD_PRELOAD']=MODEL
    if supervisor.env['LD_PRELOAD'].split()!=expected:
        print('Unexpected preload:',preload);return 1
    # The runner prepares the prefix after its display is up.
    server=start_display(runner.display_command(REQUEST,'/session/Xauthority'))
    if not server:return 1
    try:
        supervisor.prepare_prefix()
    except Exception as error:
        print('PREFIX_FAILED',error)
        for log in ('client-prefix.log','client-wine-check.log'):
            path=Path('/logs')/log
            if path.exists():print('==',log);print(path.read_text(errors='replace')[-6000:])
        return 1
    finally:
        stop(server)
    marker=Path('/prefix/memento-prefix-ready')
    if not marker.is_file() or marker.read_text()!=runner.PREFIX_REVISION:
        print('The prefix marker is missing');return 1
    if not Path('/prefix/drive_c/windows/system32/kernel32.dll').is_file():
        print('kernel32.dll is missing from the prefix');return 1
    log=Path('/logs/client-prefix.log').read_text(errors='replace')
    if 'noexec filesystem?' in log:
        print(log[-4000:]);print('Wine still could not make code executable');return 1
    count,broken=emulated_links()
    print('EMULATED_LINKS',count)
    if broken:print('Emulated links that do not resolve:',*broken,sep='\n  ');return 1
    print('execmod fallback used:','memento-execmod:' in log)
    print('PREFIX_OK');return 0


if __name__=='__main__':
    steps={'xauth':xauth,'hard-links':hard_links,'x-lock':x_lock,'display':display,
           'prefix':lambda:prepare_prefix(True),'prefix-0.3.1':lambda:prepare_prefix(False)}
    sys.exit(steps[sys.argv[1]]())
