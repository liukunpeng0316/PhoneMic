"""PhoneMic Windows desktop receiver."""
import queue
import threading
import tkinter as tk
from pathlib import Path

from tkinter import ttk
import bt
from tray import Tray, Wake, VERSION_LABEL
from shortcut import MODS, KEYS
from receiver import Receiver
from update_ui import UpdateUI

INK, MUTED, GREEN = '#103645', '#506d79', '#00765e'
BG, LIGHT, RED = '#eef5f5', '#dbe9e9', '#b03739'
FONT = 'Microsoft YaHei UI'
FORMATS = {'opus48': '蓝牙 Opus · 48 kHz', 'pcm16': '蓝牙 PCM · 16 kHz'}


def label(parent, text, size=15, color=INK, bold=False, **kw):
    return tk.Label(parent, text=text, font=(FONT,-size,'bold' if bold else 'normal'),
                    bg=parent['bg'],fg=color,anchor='w',justify='left',bd=0,**kw)


def button(parent, text, command, bg=GREEN, fg='white'):
    return tk.Button(parent,text=text,command=command,bg=bg,fg=fg,activebackground=INK,
                     activeforeground='white',relief='flat',bd=0,padx=18,pady=10,
                     cursor='hand2',font=(FONT,-15,'bold'))


class Desktop:
    def __init__(self, root, tray_factory=Tray, wake_factory=Wake):
        self.root = root
        root.title('手机麦克风')
        icon = Path(__file__).resolve().with_name('mic.ico')
        if icon.exists():
            root.iconbitmap(str(icon))
        root.configure(bg=BG)
        root.resizable(False,False)
        self.events = queue.SimpleQueue()
        self.receiver = Receiver(lambda tag, data: self.events.put((tag,data)))
        self.worker = threading.Thread(target=self.receiver.run,name='PhoneMic-rfcomm')
        self.session = 0
        self.photo = None
        self.active = self.hidden = self.closed = self.hinted = False
        self.status = 'starting'
        self.editor = self.auto_timer = None
        self.wake = wake_factory() if wake_factory else None
        self.tray = None
        if tray_factory:
            try:
                self.tray = tray_factory(lambda op:self.events.put(('tray',op)))
            except Exception:
                pass
        outer = tk.Frame(root,bg=BG,padx=16,pady=14)
        outer.pack(fill='both')
        self.main = tk.Frame(outer,bg=BG)
        self.main.pack(fill='x')
        self.outer = outer

        dark = tk.Frame(self.main,bg=INK,width=306,height=118,padx=14,pady=11)
        dark.pack(fill='x')
        dark.pack_propagate(False)
        heading = tk.Frame(dark,bg=INK)
        heading.pack(fill='x')
        self.version = label(heading,VERSION_LABEL,14,'#9ce7d1',True)
        self.version.pack(side='right',padx=(5,0))
        self.title = label(heading,'正在准备…',19,'white',True)
        self.title.pack(side='left',fill='x',expand=True)
        self.detail = label(dark,'',14,'#d1ebed',wraplength=278)
        self.detail.pack(fill='x',pady=(4,0))
        self.level = tk.Canvas(dark,width=278,height=6,bg='#37606c',highlightthickness=0)
        self.level.pack(side='bottom',fill='x')
        self.bar = self.level.create_rectangle(0,0,0,6,fill='#57edbe',outline='')
        self.card = tk.Frame(self.main,bg='white')
        self.qr = label(self.card,'',15,MUTED)
        self.qr.pack(pady=(6,0))
        self.code = label(self.card,'',13,MUTED)
        self.code.pack(pady=(0,10))
        self.buttons = tk.Frame(self.main,bg=BG)
        self.buttons.pack(fill='x',pady=(9,0))
        self.allow = button(self.buttons,'允许接收并记住',self.accept)
        self.deny = button(self.buttons,'拒绝',self.reject,LIGHT,RED)
        self.forget = button(self.buttons,'忘记这部手机',self.forget_phone,LIGHT,INK)
        self.quit = button(self.buttons,'退出接收端',self.close,LIGHT,RED)
        self.settings = button(self.main,'',self.open_settings,LIGHT,INK)
        self.settings.pack(fill='x',pady=(10,0))
        self.note = label(self.main,'',12,MUTED,wraplength=304)
        self.note.pack(fill='x',pady=(9,0))
        update = button(self.main,'',lambda:self.updates.click(),BG,GREEN)
        update.configure(pady=2,font=(FONT,-13))
        self.updates = UpdateUI(self,update)
        self.summary()
        root.protocol('WM_DELETE_WINDOW',self.window_close)
        root.bind('<Unmap>',self.check_minimize,add='+')
        if self.tray and self.receiver.trusted:
            self.hide()
        self.worker.start()
        self.timer = root.after(50,self.poll)

    def summary(self):
        value = self.receiver.shortcut.text
        self.settings.configure(text='快捷键  ·  '+value if value else '设置快捷键')
        self.note.configure(text='收音后自动收起。关闭或最小化也会收进右下角托盘，右键图标可退出。' if self.tray
                            else '托盘不可用。最小化可继续，关闭将退出。')

    def update_tray(self, hint=False):
        if not self.tray:
            return False
        try:
            self.tray.transport = FORMATS[self.receiver.codec]
            if self.tray.update(self.status,hint):
                return True
        except Exception:
            pass
        self.tray.close()
        self.tray = None
        self.summary()
        if self.hidden:
            self.show()
        return False

    def check_minimize(self,event):
        if event.widget is self.root and not self.closed and not self.hidden and self.tray:
            self.root.after_idle(self.on_minimize)

    def on_minimize(self):
        if not self.closed and self.root.state()=='iconic':
            self.hide()

    def window_close(self):
        if not self.tray or self.status in ('conflict','error','audio_error'):
            self.close()
        else:
            self.hide()

    def hide(self):
        if self.closed or self.hidden or not self.update_tray(not self.hinted):
            return
        self.cancel_auto_hide()
        self.hinted = True
        self.end_settings()
        self.hidden = True
        self.root.withdraw()

    def show(self):
        if self.closed:
            return
        self.cancel_auto_hide()
        self.hidden = False
        self.root.deiconify()
        self.root.lift()

    def tray_action(self, op):
        if op=='show':
            self.show()
        elif op=='settings':
            self.show()
            self.open_settings()
        elif op=='update' and self.updates.idle():
            self.show()
            self.updates.check()
        elif op=='disconnect' and self.status in ('request','waiting','live','live_voice','live_ondemand','standby','mic_blocked'):
            self.reject()
        elif op=='exit':
            self.close()
        elif op=='restart':
            self.update_tray()

    def open_settings(self):
        if self.editor or self.status=='request':
            return
        self.cancel_auto_hide()
        shortcut = self.receiver.shortcut
        shortcut.editing = True
        self.receiver.sync_hotkey()
        parts = shortcut.text.split('+')
        self.main.pack_forget()
        page = self.editor = tk.Frame(self.outer,bg=BG)
        page.pack(fill='x')
        label(page,'语音输入快捷键',20,INK,True).pack(fill='x')
        label(page,'选和电脑语音软件相同的快捷键。每点一次只发送一次，不会改动其他软件。',14,MUTED,
              wraplength=304).pack(fill='x',pady=(5,12))
        row = tk.Frame(page,bg=BG)
        row.pack(fill='x')
        self.mods = {}
        for name in MODS:
            value = self.mods[name] = tk.BooleanVar(value=name in parts[:-1])
            tk.Checkbutton(row,variable=value,text=name,font=(FONT,-14),bg=BG,fg=INK,
                           activebackground=BG).pack(side='left',padx=2)
        self.primary = ttk.Combobox(page,values=list(KEYS),state='readonly',font=(FONT,-16),width=24)
        self.primary.set(parts[-1] or '选择按键')
        self.primary.pack(fill='x',pady=(8,6),ipady=4)
        self.feedback = label(page,'只保存在本机。未配置时，手机只能收音。',13,MUTED,wraplength=302)
        self.feedback.pack(fill='x',pady=(0,11))
        actions = tk.Frame(page,bg=BG,width=306,height=46)
        actions.pack(fill='x')
        actions.pack_propagate(False)
        button(actions,'保存',self.save_settings).pack(side='left')
        button(actions,'取消',self.end_settings,LIGHT,INK).pack(side='left',padx=8)
        button(actions,'停用',lambda:self.save_settings(True),LIGHT,RED).pack(side='right')

    def end_settings(self):
        if self.editor:
            self.editor.destroy()
            self.editor = None
            self.receiver.shortcut.editing = False
            self.receiver.sync_hotkey()
            self.main.pack(fill='x')
            self.summary()

    def save_settings(self, disable=False):
        value = '' if disable else '+'.join([n for n,v in self.mods.items() if v.get()]+[self.primary.get()])
        try:
            self.receiver.shortcut.save(value)
        except ValueError as exc:
            self.feedback.configure(text=str(exc),fg=RED)
            return
        except OSError:
            self.feedback.configure(text='本机保存失败，请检查安装目录。',fg=RED)
            return
        self.end_settings()

    def accept(self):
        self.receiver.answer(self.session,True)
        self.allow.pack_forget()

    def reject(self):
        self.receiver.answer(self.session,False)

    def forget_phone(self):
        try:
            self.receiver.forget()
        except OSError:
            self.detail.configure(text='未能清除本机记录，请检查安装目录是否可写。')
            return
        self.forget.pack_forget()
        self.detail.configure(text='已忘记手机。下次连接时，请重新确认允许接收。')

    def display(self,tag,data):
        self.cancel_auto_hide()
        self.status = tag
        self.active = tag=='live'
        for control in (self.allow,self.deny,self.forget,self.quit):
            control.pack_forget()
        self.card.pack_forget()
        self.settings.configure(state='disabled' if tag=='request' else 'normal')
        if tag in ('ready','idle'):
            if tag=='ready':
                self.photo = tk.PhotoImage(data=bt.pairing_ppm(data),format='PPM')
                self.qr.configure(image=self.photo,text='')
                self.code.configure(text='电脑蓝牙尾号   '+data[-5:])
            self.card.pack(fill='x',before=self.buttons,pady=(10,0))
            if self.receiver.trusted:
                self.forget.configure(text='忘记手机  ·  '+self.receiver.trusted[-5:])
                self.forget.pack(side='left')
            title = '等待手机连接'
            detail = ('打开蓝牙，用手机扫码并点「开始收音」。\n首次请核对配对码，再允许接收。' if tag=='ready' else data)
        elif tag in ('conflict','audio_error','error'):
            self.photo = None
            self.qr.configure(image='')
            title = {'conflict':'另一个接收端正在运行','audio_error':'暂时无法接收','error':'蓝牙不可用'}[tag]
            detail = data
            self.quit.pack(side='left')
            self.end_settings()
            if self.hidden:
                self.show()
            self.note.configure(text='关闭窗口将退出。解决提示的问题后再打开。')
        elif tag=='request':
            self.session,tail=data
            self.end_settings()
            if self.hidden or self.root.state()!='withdrawn':
                self.show()
                self.root.attributes('-topmost',True)
                self.root.after(1200,lambda:self.root.attributes('-topmost',False))
            title,detail = '手机申请连接  ·  '+tail,'请确认是你的手机。45 秒内允许后，只记住这一部。'
            self.allow.pack(side='left')
            self.deny.configure(text='拒绝')
            self.deny.pack(side='left',padx=10)
        elif tag=='voice':
            self.session,voice_active,codec = data
            self.status = 'live_voice' if voice_active else 'live'
            self.active = True
            fmt = FORMATS[codec]
            if voice_active:
                title = '正在收音 · 语音输入中'
                detail = f'{fmt}\n轻点手机或再按快捷键结束。'
            else:
                title = '正在收音'
                detail = f'{fmt}\n语音软件请用默认输入或 CABLE Output。'
            self.deny.configure(text='断开连接')
            self.deny.pack(side='left')
        elif tag=='mode':
            self.session,mode,mic,codec = data
            tag_name = ('live' if mode=='always' else
                        'live_ondemand' if mic=='active' else
                        'mic_blocked' if mic=='blocked' else 'standby')
            self.status = tag_name
            self.active = tag_name in ('live','live_ondemand')
            fmt = FORMATS[codec]
            if tag_name=='standby':
                title = '已连接 · 待机'
                detail = f'{fmt} · 待机'
            elif tag_name=='live_ondemand':
                title = '正在收音'
                detail = f'手机已作为默认录音麦克风（{fmt}）。'
            elif tag_name=='mic_blocked':
                title = '手机后台开麦受限'
                detail = '请在手机端保持常驻收音。'
                if self.hidden:
                    self.show()
            else:
                title = '正在收音'
                detail = f'手机已作为默认录音麦克风（{fmt}，支持物理快捷键同步）。'
            self.deny.configure(text='断开连接')
            self.deny.pack(side='left')
        elif tag in ('waiting','live'):
            self.session=data
            if tag=='waiting':
                title,detail='等待手机收音','尚未切换输入。请在手机上允许麦克风权限。'
            else:
                fmt = FORMATS[self.receiver.codec]
                title,detail='正在收音',f'{fmt}\n语音软件请用默认输入或 CABLE Output。'
                if self.tray and not self.hidden and not self.editor:
                    self.auto_timer = self.root.after(1600,lambda:self.auto_hide(data))
            self.deny.configure(text='断开连接')
            self.deny.pack(side='left')
        self.title.configure(text=title)
        self.detail.configure(text=detail)
        self.update_tray()

    def cancel_auto_hide(self):
        if self.auto_timer:
            self.root.after_cancel(self.auto_timer)
            self.auto_timer = None

    def auto_hide(self,session):
        self.auto_timer = None
        if not self.closed and self.active and session==self.session and not self.editor:
            self.hide()

    def poll(self):
        while not self.closed and not self.events.empty():
            tag,data = self.events.get()
            if tag=='tray':
                self.tray_action(data)
            elif tag=='release':
                self.updates.result(data)
            else:
                self.display(tag,data)
        if self.closed:
            return
        if self.wake and self.wake.requested():
            self.show()
        self.updates.tick()
        if not self.hidden:
            n,level = self.receiver.reading
            if self.active:
                prefix = '语音输入中' if self.status=='live_voice' else '正在收音'
                self.title.configure(text=f'{prefix}    {n//3000:02}:{n//50%60:02}')
            self.level.coords(self.bar,0,0,int(278*level),6)
        self.timer = self.root.after(50,self.poll)

    def close(self):
        if self.closed:
            return
        self.closed = True
        self.cancel_auto_hide()
        self.root.after_cancel(self.timer)
        self.receiver.stop()
        if self.tray:
            self.tray.close()
        if self.wake:
            self.wake.close()
        self.root.destroy()


if __name__=='__main__':
    window = tk.Tk()
    app = Desktop(window)
    try:
        window.mainloop()
    finally:
        if not app.closed:
            app.close()
        app.worker.join()
    if app.updates.applying:
        raise SystemExit(73)


