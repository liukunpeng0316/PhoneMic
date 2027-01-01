"""Build a zip-aligned unsigned APK. Does not use or generate signing credentials."""
from pathlib import Path
from subprocess import run
from zipfile import ZipFile
import datetime
import os
from base64 import b64decode

root = Path(__file__).resolve().parent
os.chdir(root)
assert len(b64decode((root/'android/assets/update-public.txt').read_bytes().strip(),validate=True))==384
tools = root/'.tools'
jdk = next((tools/'msjdk').glob('jdk-*/bin'))
android = tools/'platform/android-35/android.jar'
buildtools = tools/'build/android-15'
zxing = tools/'zxing.jar'
concentus = tools/'concentus.jar'
out = root/'build'/datetime.datetime.now().strftime('%Y%m%d-%H%M%S-%f')
classes = out/'classes'
classes.mkdir(parents=True)
apk = root/f'【{datetime.date.today():%m%d}】手机麦克风_未签名.apk'
i = 1
while apk.exists():
    i += 1
    apk = root/f'【{datetime.date.today():%m%d}】手机麦克风_未签名_v{i}.apk'

def call(*args):
    run([str(a) for a in args],check=True)

call(jdk/'javac.exe','-encoding','UTF-8','--release', '8','-cp',f'{android};{zxing};{concentus}',
     '-d',classes,*Path('android').glob('*.java'))
call(jdk/'jar.exe','cf',out/'phone.jar','-C',classes,'.')
call(jdk/'java.exe','-cp',buildtools/'lib/d8.jar','com.android.tools.r8.D8',
     '--min-api','26','--lib',android,'--output',out,out/'phone.jar',zxing,concentus)
aapt = buildtools/'aapt2.exe'
call(aapt,'compile','--dir','android/res','-o',out/'res.zip')
call(aapt,'link','-I',android,'--manifest','android/AndroidManifest.xml','-A','android/assets','-o',out/'phone.apk',out/'res.zip')
with ZipFile(out/'phone.apk','a') as archive:
    archive.write(out/'classes.dex','classes.dex')
call(buildtools/'zipalign.exe','-p','4',out/'phone.apk',apk)
call(buildtools/'zipalign.exe','-c','4',apk)
call(aapt,'dump','badging',apk)
print(apk)

