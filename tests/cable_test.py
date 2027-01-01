"""Unit-test the WinMM handoff with fake driver functions. No speaker output."""
from pathlib import Path
from unittest.mock import patch
import ctypes as c
import sys
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
import cable

speaker = 'Realtek Audio'
name = 'CABLE Input (VB-Audio Virtual Ca'
render = '{0.0.0.00000000}.{abc}'

class Driver:
    def __init__(self):
        self.seen = []
        self.buffers = []
        self.opened = False
        self.same = True

    def waveOutGetNumDevs(self): return 2
    def waveOutMessage(self,dev,msg,buf,size):
        assert msg==0x811
        buf.value = render if dev.value==1 else 'speaker-id'
        return 0
    def waveOutGetID(self,h,p):
        p._obj.value=1 if self.same else 0
        return 0
    def waveOutGetDevCapsW(self,dev,caps,size):
        caps._obj.name = name if dev.value==1 or (dev.value==42 and self.same) else speaker
        return 0
    def waveOutOpen(self,handle,index,fmt,*args):
        assert index.value==1
        fmt=fmt._obj
        assert (fmt.channels,fmt.rate,fmt.bits)==(1,16000,16)
        handle._obj.value=42
        self.opened=True
        return 0
    def waveOutPause(self,h): return 0
    def waveOutRestart(self,h):
        assert len(self.buffers)==3
        return 0
    def waveOutWrite(self,h,header,size):
        assert self.opened and h.value==42
        self.seen.append(c.string_at(header._obj.data,header._obj.length))
        self.buffers.append(header._obj)
        return 0
    def waveOutPrepareHeader(self,*args): return 0
    def waveOutUnprepareHeader(self,h,header,size):
        self.buffers.remove(header._obj)
        return 0
    def waveOutReset(self,h): return 0
    def waveOutClose(self,h):
        assert not self.buffers
        self.opened=False
        return 0

d=Driver()
with patch.object(cable,'api',d):
    assert cable.resolve(render)==(1,name)
    try: cable.Cable('missing',16000)
    except OSError: pass
    else: raise AssertionError('speaker accepted')
    out=cable.Cable(render,16000)
    for i in range(7):
        out.write(bytes([i])*640)
    assert len(d.seen)==6
    d.buffers[0].flags=1
    out.write(bytes([7])*640)
    assert d.seen==[bytes([i])*640 for i in [0,1,2,3,4,5,7]]
    out.close()
    d.same=False
    try: cable.Cable(render,16000)
    except OSError: pass
    else: raise AssertionError('changed device accepted')
    assert not d.opened and not d.buffers
print('Mock WinMM: explicit VB-CABLE only, PCM, bounded queue, release, mismatch rejection OK')
