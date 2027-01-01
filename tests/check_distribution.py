from pathlib import Path
from zipfile import ZipFile
from io import BytesIO
import os,sys
stage=sorted(Path("build").glob("pc-*"))[-1].resolve()
files=[]
forbidden=[str(Path.home()),str(Path.cwd()),os.environ.get('COMPUTERNAME',''),"local.phonemic.dpapi","release-v1.dpapi","before.json","BEGIN PRIVATE KEY","BEGIN RSA PRIVATE KEY","BEGIN ENCRYPTED PRIVATE KEY"]
def check(name,data):
    files.append(name)
    if name.endswith(('.zip','.apk')):
        with ZipFile(BytesIO(data)) as z:
            assert z.testzip() is None
            for entry in z.namelist():check(name+'!'+entry,z.read(entry))
    for item in forbidden:
        if not item:continue
        for key in (item.encode('utf8'),item.encode('utf-16le'),item.replace('\\','/').encode('utf8')):
            assert key.lower() not in data.lower(),(name,'foreign path or sensitive data')
    assert not name.endswith(('.pfx','.jks','.keystore','.dpapi','.pem','.key','.p12','.pyc','.pdb','.log',
                              'audio-consent.v1','trusted-phone.txt','voice-shortcut.txt','mic.restore','sim.result','sim.restore'))
apk=Path(sys.argv[1]) if len(sys.argv)>1 else max(Path.cwd().glob('*已签名*.apk'),key=lambda p:p.stat().st_mtime_ns)
for f in [stage/'receiver.zip',stage/'Setup.exe',Path('.tools/vb-cable/VBCABLE_Driver_Pack46.zip'),apk]:check(f.name,f.read_bytes())
print('clean archive and file inventory',len(files))
