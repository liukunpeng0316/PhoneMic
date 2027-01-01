"""A private, hidden Win32 window on Tk's UI thread. No global input hooks."""
import ctypes as c
from ctypes import wintypes as w
import os
from pathlib import Path

P,U,S = c.c_void_p,c.c_uint,c.c_ssize_t
PROC = c.WINFUNCTYPE(S,P,U,c.c_size_t,S)
user = c.WinDLL('user32', use_last_error=True)
shell = c.WinDLL('shell32', use_last_error=True)
kernel = c.WinDLL('kernel32', use_last_error=True)
for func in (user.CreateWindowExW,user.SetWindowLongPtrW,user.LoadImageW,
             user.CreateIcon,user.CreatePopupMenu,kernel.OpenEventW):
    func.restype = P
user.CallWindowProcW.restype = S
user.CallWindowProcW.argtypes = [P,P,U,c.c_size_t,S]
user.SetWindowLongPtrW.argtypes = [P,c.c_int,P]
user.CreateWindowExW.argtypes = [U,w.LPCWSTR,w.LPCWSTR,U,c.c_int,c.c_int,c.c_int,c.c_int,P,P,P,P]

def package_version():
    # Read the launcher that is packaged beside the receiver, not the last download.
    api=c.WinDLL('version')
    path=str(Path(__file__).resolve().with_name('PhoneMic.exe'))
    size=api.GetFileVersionInfoSizeW(path,None)
    if size:
        data=c.create_string_buffer(size)
        value=c.POINTER(U)()
        length=U()
        if (api.GetFileVersionInfoW(path,0,size,data) and
                api.VerQueryValueW(data,'\\',c.byref(value),c.byref(length)) and
                length.value>=16 and value[0]==0xfeef04bd):
            return f'{value[2]>>16}.{value[2]&65535}.{value[3]>>16}'
    return ''


VERSION=package_version()
VERSION_LABEL='v'+VERSION if VERSION else '版本未知'

class Notice(c.Structure):
    _fields_ = [('size',U),('hwnd',P),('id',U),('flags',U),('message',U),('icon',P),
                ('tip',c.c_wchar*128),('state',U),('mask',U),('info',c.c_wchar*256),
                ('version',U),('title',c.c_wchar*64),('info_flags',U),('guid',c.c_ubyte*16),('balloon',P)]


class Wake:
    """Auto-reset event created by the launcher. A second launch means 'show'."""
    def __init__(self):
        name = os.environ.get('PHONEMIC_SHOW')
        self.handle = kernel.OpenEventW(0x100000,0,name) if name else None

    def requested(self):
        return self.handle and kernel.WaitForSingleObject(P(self.handle),0)==0

    def close(self):
        if self.handle:
            kernel.CloseHandle(P(self.handle))
            self.handle = None


def recording_icon():
    # White recording dot on red, visible even without hovering over the icon.
    pixels = (U * (32*32))()
    for i in range(len(pixels)):
        d = (i%32-15.5)**2 + (i//32-15.5)**2
        pixels[i] = 0xffffffff if d<=32 else 0xffde383e if d<=224 else 0
    return user.CreateIcon(None,32,32,1,32,(c.c_byte*128)(),pixels)


STATES = {'starting':'正在启动', 'ready':'等待手机连接', 'idle':'等待手机连接',
          'request':'请确认手机', 'waiting':'正在连接', 'live':'正在收音',
          'live_voice':'正在收音 · 语音输入中',
          'live_ondemand':'正在收音', 'standby':'已连接 · 待机',
          'mic_blocked':'手机后台开麦受限',
          'audio_error':'音频线不可用', 'conflict':'接收端重复', 'error':'蓝牙不可用'}
ACTIVE_STATES = ('waiting', 'live', 'live_voice', 'live_ondemand', 'standby', 'mic_blocked', 'request')
HOT_STATES = ('live', 'live_voice', 'live_ondemand')
CALLBACK = 0x8000 + 65


class Tray:
    def __init__(self, post):
        self.post = post
        self.hwnd = self.previous = self.normal = self.live = None
        self.added = False
        self.status = 'starting'
        self.transport = ''
        self.restart = user.RegisterWindowMessageW('TaskbarCreated')
        self.proc = PROC(self.message)
        try:
            icon = Path(__file__).with_name('mic.ico')
            if not icon.exists():
                icon = icon.parent/'windows'/'mic.ico'
            self.normal = user.LoadImageW(None,str(icon),1,32,32,0x10)
            self.live = recording_icon()
            self.hwnd = user.CreateWindowExW(0x80,'STATIC','PhoneMic.Tray',0x80000000,0,0,0,0,None,None,None,None)
            if not self.hwnd or not self.normal or not self.live:
                raise OSError('无法创建托盘图标')
            self.previous = user.SetWindowLongPtrW(self.hwnd,-4,c.cast(self.proc,P))
            if not self.previous or not self.update('starting'):
                raise OSError('无法添加托盘图标')
        except Exception:
            self.close()
            raise

    def notify(self, operation, data):
        return bool(shell.Shell_NotifyIconW(operation,c.byref(data)))

    def update(self, status, hint=False):
        self.status = status
        text = '手机麦克风 ' + VERSION_LABEL + ' · ' + STATES.get(status, status)
        if status in HOT_STATES and self.transport:
            text += ' · ' + self.transport
        data = Notice(c.sizeof(Notice),self.hwnd,1,7|0x80,CALLBACK,
                      self.live if status in HOT_STATES else self.normal,text)
        if hint:
            data.flags |= 16
            data.info = '接收端继续运行。单击图标显示窗口，右键可断开或退出。'
            data.title = '手机麦克风已收进右下角托盘'
            data.info_flags = 1
        if self.added and self.notify(1,data):
            return True
        self.added = self.notify(0,data)
        if self.added:
            data.version = 4
            self.version4 = self.notify(4,data)
        return self.added

    def announce(self,version):
        data = Notice(c.sizeof(Notice),self.hwnd,1,16)
        data.title = '手机麦克风 '+version+' 已下载'
        data.info = '单击图标查看，确认后才会更新并重新打开接收端。'
        data.info_flags = 1
        self.notify(1,data)

    def menu(self):
        menu = P(user.CreatePopupMenu())
        if not menu:
            return 'show'
        try:
            user.AppendMenuW(menu,1,0,'手机麦克风 '+VERSION_LABEL+' · '+STATES.get(self.status, self.status))
            user.AppendMenuW(menu,0,1,'显示窗口')
            user.AppendMenuW(menu,0,2,'设置快捷键')
            user.AppendMenuW(menu,1 if self.status in ACTIVE_STATES else 0,5,'检查更新')
            user.AppendMenuW(menu,0 if self.status in ACTIVE_STATES else 1,3,'断开连接')
            user.AppendMenuW(menu,0x800,0,None)
            user.AppendMenuW(menu,0,4,'退出手机麦克风')
            pos = w.POINT()
            user.GetCursorPos(c.byref(pos))
            user.SetForegroundWindow(P(self.hwnd))
            choice = user.TrackPopupMenu(menu,0x102,pos.x,pos.y,0,P(self.hwnd),None)
            user.PostMessageW(P(self.hwnd),0,0,0)
            return {1:'show',2:'settings',3:'disconnect',4:'exit',5:'update'}.get(choice)
        finally:
            user.DestroyMenu(menu)

    def message(self, hwnd, msg, wp, lp):
        if msg == CALLBACK:
            event = lp & 0xffff
            if event in (0x202,0x400,0x401,0x405):  # click, keyboard select, balloon click
                self.post('show')
            elif event == 0x7b or (event == 0x205 and not getattr(self,'version4',False)):
                action = self.menu()
                if action:
                    self.post(action)
            return 0
        if self.restart and msg == self.restart:
            self.added = False
            self.post('restart')
            return 0
        return user.CallWindowProcW(self.previous,hwnd,msg,wp,lp)

    def close(self):
        if self.hwnd:
            self.notify(2,Notice(c.sizeof(Notice),self.hwnd,1))
            if self.previous:
                user.SetWindowLongPtrW(self.hwnd,-4,self.previous)
            user.DestroyWindow(P(self.hwnd))
            self.hwnd = None
        for icon in (self.normal,self.live):
            if icon:
                user.DestroyIcon(P(icon))
        self.normal = self.live = None
        self.added = False
