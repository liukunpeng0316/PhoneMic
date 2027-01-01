"""Idle-only update UI. The launcher handles HTTPS, signatures and installation."""
import os
from pathlib import Path
import re
import subprocess
import threading
import time
from tray import VERSION

HOME=Path(__file__).resolve().parent
INTERVAL=12*3600
REPORT={'EMPTY':'暂无正式版','INVALID':'更新校验失败','ERROR':'检查失败，稍后重试'}
SEM=r'(?:0|[1-9]\d{0,3})(?:\.(?:0|[1-9]\d{0,3})){2}'


def download():
    try:
        p=subprocess.run([HOME/'PhoneMic.exe','/check-update'],cwd=HOME,stdout=subprocess.PIPE,
                         stderr=subprocess.DEVNULL,stdin=subprocess.DEVNULL,timeout=95,
                         creationflags=subprocess.CREATE_NO_WINDOW)
        if p.returncode==0:
            return p.stdout.decode('ascii').strip()
    except (OSError,UnicodeError,subprocess.TimeoutExpired):
        pass
    return 'ERROR'


class UpdateUI:
    def __init__(self,app,button):
        self.app,self.button=app,button
        self.enabled=os.environ.get('PHONEMIC_UPDATES')=='1'
        self.next_check=time.monotonic()+6
        self.pending=None
        self.manual=self.running=self.confirming=self.applying=self.announced=False
        self.message=''
        self.visible=False

    def idle(self):
        return (not self.app.closed and not self.app.editor and
                self.app.status in ('ready','idle','error','audio_error') and
                self.app.receiver.current is None)

    def check(self,manual=True):
        if not self.enabled or not self.idle() or self.running or self.pending:
            return
        self.running=True
        self.manual=manual
        self.next_check=time.monotonic()+INTERVAL
        def worker():
            self.app.events.put(('release',download()))
        threading.Thread(target=worker,name='PhoneMic-update',daemon=True).start()

    def result(self,reply):
        self.running=False
        self.message=''
        self.pending=None
        self.confirming=False
        current=tuple(map(int,VERSION.split('.'))) if VERSION else ()
        match=re.fullmatch(r'(READY|LATEST|AHEAD) ('+SEM+r')( [0-9a-f]{32})?',reply)
        if match and current:
            status,version,ticket=match.groups()
            remote=tuple(map(int,version.split('.')))
        else:
            status=''
        if status=='READY' and ticket and remote>current:
            self.pending=reply[6:]
            self.announced=False
        elif self.manual:
            if status=='LATEST' and not ticket and remote==current:
                self.message='已是最新版'
            elif status=='AHEAD' and not ticket and remote<current:
                self.message='正式版 '+version+' · 本机较新'
            else:
                self.message=REPORT.get(reply,REPORT['ERROR'])

    def tick(self):
        if not self.enabled:
            return
        if not self.idle():
            self.confirming=False
            if self.visible:
                self.button.pack_forget()
                self.visible=False
            return
        if not self.visible:
            self.button.pack(fill='x',pady=(3,0))
            self.visible=True
        if self.pending:
            version=self.pending.split()[0]
            text=('确认安装并重开接收端  ' if self.confirming else '最新版已下载  ·  查看 ')+version
            if not self.announced:
                self.announced=True
                if self.app.hidden and self.app.tray:
                    self.app.tray.announce(version)
        else:
            if time.monotonic()>=self.next_check:
                self.check(False)
            text=('正在检查更新…' if self.running else
                  (self.message+'  ·  再检查' if self.message else '检查更新'))
        if self.button.cget('text')!=text:
            self.button.configure(text=text,state='disabled' if self.running else 'normal')

    def click(self):
        if not self.enabled or not self.idle():
            return
        if not self.pending:
            self.check()
        elif not self.confirming:
            self.confirming=True
        else:
            try:
                (HOME/'update-choice.txt').write_text(self.pending,encoding='ascii')
            except OSError:
                self.pending=None
                self.message='无法保存更新选择'
                return
            # The worker acquires the same lock immediately after accept().
            if self.app.receiver.reserve_update():
                self.applying=True
                self.app.close()
            self.confirming=False
