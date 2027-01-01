"""Prepare a local, signed release folder. This tool has no upload or key creation step."""
from pathlib import Path
from zipfile import ZipFile
from hashlib import sha256
from subprocess import check_output
import argparse
import base64
import os
import re

import win32crypt
from cryptography.hazmat.primitives import hashes,serialization
from cryptography.hazmat.primitives.asymmetric import rsa,padding

ROOT=Path(__file__).resolve().parent
SECRET=Path(os.environ['LOCALAPPDATA'])/'PhoneMic/UpdateSigning/release-v1.dpapi'
WIN='PhoneMic-Windows-x64.exe'
APK='PhoneMic-Android.apk'
RECORD='PhoneMic-release.txt'
REPO='liukunpeng0316/PhoneMic-Releases'
KEY=ROOT/'android/assets/update-public.txt'
TOOLS=ROOT/'.tools/build/android-15'
JAVA=next((ROOT/'.tools/msjdk').glob('jdk-*/bin/java.exe'))


def require(ok,explanation):
    if not ok: raise ValueError(explanation)


def signer(apk):
    text=check_output([JAVA,'-jar',TOOLS/'lib/apksigner.jar','verify','--verbose','--print-certs',apk])
    certs=re.findall(rb'certificate SHA-256 digest: ([a-f0-9]{64})',text)
    require(len(certs)==1 and re.search(rb'Verified using v2 scheme.*true',text),'Bad APK signature')
    return certs[0]


def prepare(stage,apk,out,tag):
    require(re.fullmatch(r'v(?:0|[1-9][0-9]{0,3})(?:\.(?:0|[1-9][0-9]{0,3})){2}',tag),'Invalid stable tag')
    require(stage.resolve().parent==ROOT/'build' and stage.name.startswith('pc-'),'Use local Windows build')
    require(not out.exists(),'Release location already exists')
    exe=stage/'Setup.exe'
    require(exe.is_file() and apk.is_file() and apk.parent.resolve()==ROOT,'Use signed local build')
    old=next((ROOT/'双端安装包_v1.2.0_托盘与语音输入').glob('*.apk'))
    require(signer(apk)==signer(old),'APK signer changed')
    info=check_output([TOOLS/'aapt2.exe','dump','badging',apk])
    meta=re.search(rb"package: name='local\.phonemic' versionCode='([1-9][0-9]{0,8})' versionName='((?:0|[1-9][0-9]{0,3})\.(?:0|[1-9][0-9]{0,3})(?:\.(?:0|[1-9][0-9]{0,3}))?)'",info)
    require(meta and int(meta[1])>2,'Wrong app or Android version')
    with ZipFile(apk) as archive:
        require(archive.read('assets/update-public.txt')==KEY.read_bytes(),'APK update key mismatch')
    import win32api
    attrs=win32api.GetFileVersionInfo(str(exe),'\\')
    v1,v2=attrs['FileVersionMS'],attrs['FileVersionLS']
    v=(v1>>16,v1&65535,v2>>16)
    require(v>=(1,3,0) and v2&65535==0,'Wrong Windows version')
    with ZipFile(stage/'receiver.zip') as archive:
        for name in ('update_ui.py','desktop.py','receiver.py','bt.py','tray.py','shortcut.py','routing.py','cable.py',
                     'opus_codec.py','jitter.py','hotkey_hook.py'):
            require(archive.read(name)==(ROOT/name).read_bytes(),'Windows build is stale')
    win=exe.read_bytes()
    android=apk.read_bytes()
    require(KEY.read_bytes() in win and (stage/'receiver.zip').read_bytes() in win,'Incorrect embedded payload')
    require(len(win)<=48*1024*1024 and len(android)<=32*1024*1024,'Size limit exceeded')
    text=(f'PhoneMic/1 {REPO}\n{tag}\n'
          f'{WIN} {".".join(map(str,v))} {len(win)} {sha256(win).hexdigest()}\n'
          f'{APK} local.phonemic {meta[2].decode()} {meta[1].decode()} {len(android)} {sha256(android).hexdigest()}\n')
    data=text.encode('ascii')
    raw=win32crypt.CryptUnprotectData(SECRET.read_bytes(),None,None,None,1)[1]
    private=serialization.load_der_private_key(raw,password=None)
    del raw
    require(isinstance(private,rsa.RSAPrivateKey) and private.key_size==3072,'Wrong signing key')
    public=private.public_key()
    numbers=public.public_numbers()
    require(numbers.e==65537 and numbers.n.to_bytes(384,'big')==base64.b64decode(KEY.read_bytes()),'Update key mismatch')
    signature=private.sign(data,padding.PKCS1v15(),hashes.SHA256())
    public.verify(signature,data,padding.PKCS1v15(),hashes.SHA256())
    out.mkdir(parents=True,exist_ok=False)
    for name,value in ((WIN,win),(APK,android),(RECORD,data+base64.b64encode(signature)+b'\n')):
        with (out/name).open('xb') as f: f.write(value)
        require((out/name).read_bytes()==value,'Readback mismatch')
        print(name,len(value),sha256(value).hexdigest())


if __name__=='__main__':
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('stage',type=Path)
    p.add_argument('apk',type=Path)
    p.add_argument('out',type=Path)
    p.add_argument('tag')
    args=p.parse_args()
    prepare(args.stage,args.apk,args.out,args.tag)
