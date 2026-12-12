"""Runs inside the client guest for scripts/check-client-links.sh.

Steps (one per guest launch):
  xauth       the 0.3.0 runner's cookie step: xauth, which locks with link(2)
  hard-links  link(2) in /session and /tmp, the app-storage folders the runner uses
  x-lock      Xtigervnc with the 0.3.0 flags, which make its display lock with link(2)
  display     the 0.3.1 display start: written cookie, Xtigervnc -nolock, and an
              authenticated X client (a client without the cookie must be refused)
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


def serve(command,marker):
    runner.write_xauthority(SESSION/'Xauthority','8',secrets.token_bytes(16))
    (SESSION/'empty-authority').write_bytes(b'')
    with open('/logs/client-links-xtigervnc.log','w') as log:
        server=subprocess.Popen(command,stdout=log,stderr=subprocess.STDOUT)
    try:
        for _ in range(300):
            if server.poll() is not None:
                print(Path('/logs/client-links-xtigervnc.log').read_text()[-3000:])
                print('Xtigervnc exited with',server.returncode);return 1
            if (SESSION/'display.sock').exists() and Path('/tmp/.X11-unix/X8').exists():break
            time.sleep(.1)
        else:
            print('Xtigervnc did not become ready');return 1
        if not connects(SESSION/'Xauthority'):
            print('An X client with the cookie was refused');return 1
        if connects(SESSION/'empty-authority'):
            print('An X client without the cookie connected: authority is not enforced');return 1
    finally:
        server.terminate()
        try:server.wait(timeout=30)
        except subprocess.TimeoutExpired:server.kill();server.wait()
    print(marker);return 0


def x_lock():
    command=runner.display_command(REQUEST,'/session/Xauthority')
    command.remove('-nolock')
    return serve(command,'X_LOCK_OK')


def display():
    return serve(runner.display_command(REQUEST,'/session/Xauthority'),'DISPLAY_AUTH_OK')


if __name__=='__main__':
    sys.exit({'xauth':xauth,'hard-links':hard_links,'x-lock':x_lock,'display':display}[sys.argv[1]]())
