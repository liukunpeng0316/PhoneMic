from datetime import datetime
from pathlib import Path
from zipfile import ZipFile, ZIP_DEFLATED
from hashlib import sha256
from subprocess import run
from importlib.metadata import distribution
import os, sys
from base64 import b64decode

root=Path(__file__).resolve().parents[1]
os.chdir(root)
assert sys.version_info[:2]==(3,12) and sys.maxsize>2**32
base=Path(sys.base_prefix)
src=root/'windows'
assert len(b64decode((root/'android/assets/update-public.txt').read_bytes().strip(),validate=True))==384
driver=root/'.tools/vb-cable/VBCABLE_Driver_Pack46.zip'
assert sha256(driver.read_bytes()).hexdigest()=='bc44e8974191a5a2427d6c979e2dab08dbb09925f3f435dfa2f0ba3e45b6eb90'
stage=root/'build'/datetime.now().strftime('pc-%Y%m%d-%H%M%S-%f')
stage.mkdir()
csc=Path(os.environ['WINDIR'])/'Microsoft.NET/Framework64/v4.0.30319/csc.exe'
def compile_app(name,sources,options):
    run([csc,'/nologo','/target:winexe','/platform:x64','/optimize+','/codepage:65001',
        '/r:System.Drawing.dll','/r:System.Windows.Forms.dll','/r:System.IO.Compression.dll','/r:Microsoft.CSharp.dll',
        '/r:System.Web.Extensions.dll','/resource:android/assets/update-public.txt,update-public.txt',
        '/win32manifest:windows/App.manifest','/win32icon:windows/mic.ico','/out:'+str(stage/name),
        *options,*[str(src/s) for s in sources]],check=True)
lib=base/'Lib'
std=stage/'stdlib.zip'
modules="""
__future__ _collections_abc _compression _weakrefset abc base64 bisect bz2 codecs
contextlib copy copyreg enum fnmatch functools genericpath heapq io ipaddress keyword linecache
lzma ntpath operator os pathlib posixpath queue random reprlib runpy selectors shutil socket stat
string struct tempfile textwrap threading token tokenize traceback types typing uuid warnings weakref
zipimport inspect ast dis opcode _py_abc locale gettext numbers __hello__ platform _compat_pickle
_string_dummy pprint dataclasses difflib stringprep argparse configparser glob subprocess signal
""".split()
with ZipFile(std,'x',compression=ZIP_DEFLATED,compresslevel=8) as z:
    for name in modules:
        f=lib/(name+'.py')
        if f.exists():z.write(f,f.name)
    for folder in ['encodings','collections','ctypes','tkinter','re','importlib','urllib','concurrent','logging','json']:
        for f in (lib/folder).rglob('*.py'):
            if not set(f.parts)&{'test','tests','__pycache__'}:
                z.write(f,f.relative_to(lib).as_posix())
    pkg=lib/'site-packages'
    for f in (pkg/'qrcode').rglob('*.py'):
        if not set(f.parts)&{'test','tests','__pycache__'}:
            z.write(f,f.relative_to(pkg).as_posix())
app=stage/'receiver.zip'
with ZipFile(app,'x',compression=ZIP_DEFLATED,compresslevel=7) as z:
    for f in ['desktop.py','cable.py','receiver.py','bt.py','routing.py','tray.py','shortcut.py','update_ui.py',
              'opus_codec.py','jitter.py','hotkey_hook.py']:
        z.write(root/f,f)
    z.write(src/'mic.ico','mic.ico')
    z.write(root/'.tools/opus.dll','runtime/opus.dll')
    for name in ['python312.dll','python3.dll','pythonw.exe','vcruntime140.dll','vcruntime140_1.dll']:
        z.write(base/name,'runtime/'+name)
    for name in ['_socket.pyd','_tkinter.pyd','_ctypes.pyd','_queue.pyd','_uuid.pyd','select.pyd','unicodedata.pyd',
                 '_bz2.pyd','_lzma.pyd','tcl86t.dll','tk86t.dll','libffi-8.dll','zlib1.dll']:
        z.write(base/'DLLs'/name,'runtime/'+name)
    for folder in ['tcl8.6','tk8.6','tcl8']:
        for f in sorted((base/'tcl'/folder).rglob('*')):
            if f.is_file() and not set(f.parts)&{'demos','tests','__pycache__'}:
                z.write(f,'runtime/'+f.relative_to(base).as_posix())
    z.write(std,'runtime/stdlib.zip')
    z.writestr('runtime/python312._pth','stdlib.zip\r\n.\r\n..\r\n')
    z.write(base/'LICENSE.txt','licenses/Python.txt')
    z.writestr('licenses/qrcode.txt',distribution('qrcode').read_text('LICENSE'))
    z.writestr('licenses/VB-CABLE.txt','VB-CABLE by VB-Audio is donationware. All participations are welcome.\nhttps://www.vb-cable.com/\nhttps://vb-audio.com/Services/licensing.htm\n')
    z.writestr('licenses/libopus.txt','Opus audio codec (libopus) — Copyright Xiph.Org Foundation and contributors.\nLicensed under the BSD 3-Clause License. https://opus-codec.org/license/\n')
    (stage/'owned.txt').write_text('\n'.join(z.namelist()+['PhoneMic.exe','audio-consent.v1','trusted-phone.txt','voice-shortcut.txt']),encoding='utf8')
    core=['App.cs','Sound.cs','Routing.cs','Guard.cs','Updates.cs']
    compile_app('PhoneMic.exe',core,['/define:LAUNCHER','/resource:'+str(stage/'owned.txt')+',owned.txt'])
    z.write(stage/'PhoneMic.exe','PhoneMic.exe')
compile_app('Setup.exe',core+['Payload.cs','Setup.cs'],
            ['/resource:'+str(app)+',receiver.zip','/resource:'+str(driver)+','+driver.name])
print('Built',stage,(stage/'Setup.exe').stat().st_size,flush=True)
