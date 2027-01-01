"""Windows Classic Bluetooth. Registration lives only as long as the listener."""
import ctypes as c
from contextlib import contextmanager
import socket
from uuid import UUID
import qrcode

SERVICE = 'c5b417de-c449-47de-af05-508c9052ce77'
# Public service identifier, not a pairing secret.
P, U, W = c.c_void_p, c.c_uint32, c.c_uint16
bt = c.WinDLL('bthprops.cpl')
bt.BluetoothFindFirstRadio.restype = P
ws = c.WinDLL('Ws2_32')
kernel = c.WinDLL('kernel32', use_last_error=True)
kernel.CreateMutexW.argtypes = [P, c.c_int, c.c_wchar_p]
kernel.CreateMutexW.restype = P
LISTENER_LOCK = 'Local\\PhoneMic.RFCOMM.' + SERVICE


class Radio(c.Structure):
    _fields_ = [('size', U), ('address', c.c_uint64), ('name', c.c_wchar * 248),
                ('class_', U), ('version', W), ('manufacturer', W)]


def radio_address():
    handle = P()
    search = bt.BluetoothFindFirstRadio(c.byref(U(4)), c.byref(handle))
    if not search:
        raise OSError('找不到蓝牙适配器，请打开电脑蓝牙后重试')
    try:
        radio = Radio(c.sizeof(Radio))
        error = bt.BluetoothGetRadioInfo(handle, c.byref(radio))
        if error:
            raise c.WinError(error)
        if not radio.address:
            raise OSError('电脑蓝牙地址暂不可用')
        return radio.address.to_bytes(6, 'big').hex(':').upper()
    finally:
        kernel.CloseHandle(handle)
        bt.BluetoothFindRadioClose(P(search))


class BthAddress(c.Structure):
    _pack_ = 1
    _fields_ = [('family', W), ('addr', c.c_uint64), ('service', c.c_byte * 16),
                ('port', U)]


class SocketAddress(c.Structure):
    _fields_ = [('ptr', c.POINTER(BthAddress)), ('size', c.c_int)]


class AddressInfo(c.Structure):
    _fields_ = [('local', SocketAddress), ('remote', SocketAddress),
                ('type', c.c_int), ('protocol', c.c_int)]


class Query(c.Structure):
    _fields_ = [('size', U), ('name', c.c_wchar_p), ('guid', P),
                ('version', P), ('comment', P), ('namespace', U), ('provider', P),
                ('context', P), ('count', U), ('protocols', P), ('query', P),
                ('naddr', U), ('addresses', c.POINTER(AddressInfo)),
                ('flags', U), ('blob', P)]


class ReceiverConflict(OSError):
    def __init__(self):
        super().__init__('请取消手机请求，退出其他接收端。旧版直接关窗，托盘版请右键退出。再从开始菜单打开一次。')


@contextmanager
def listener_slot():
    # Only the listener owns this handle. The launcher and audio guard have
    # separate mutexes. Hold it through deregistration, including on exceptions.
    handle = kernel.CreateMutexW(None, False, LISTENER_LOCK)
    error = c.get_last_error()
    if not handle:
        raise c.WinError(error)
    try:
        if error == 183:  # ERROR_ALREADY_EXISTS
            raise ReceiverConflict()
        yield
    finally:
        kernel.CloseHandle(P(handle))


def local_channels(address):
    """Look up our exact UUID in this radio's local SDP table, including legacy scripts."""
    local = BthAddress(socket.AF_BLUETOOTH, int(address.replace(':', ''), 16))
    name = c.create_unicode_buffer(128)
    if ws.WSAAddressToStringW(c.byref(local), c.sizeof(local), None, name, c.byref(U(len(name)))):
        raise c.WinError(ws.WSAGetLastError())
    guid = c.create_string_buffer(UUID(SERVICE).bytes_le)
    query = Query(c.sizeof(Query), guid=c.addressof(guid), namespace=16, context=c.addressof(name))
    lookup, channels = P(), set()
    flags = 0x110  # LUP_RETURN_ADDR | LUP_RETURN_NAME, no remote inquiry
    if ws.WSALookupServiceBeginW(c.byref(query), flags, c.byref(lookup)):
        error = ws.WSAGetLastError()
        if error == 10108:  # WSASERVICE_NOT_FOUND
            return channels
        raise c.WinError(error)
    try:
        while True:
            buffer = c.create_string_buffer(65536)
            row = Query.from_buffer(buffer)
            row.size = c.sizeof(Query)
            if ws.WSALookupServiceNextW(lookup, flags, c.byref(U(len(buffer))), buffer):
                error = ws.WSAGetLastError()
                if error in (10102, 10110, 10108):  # no more records / no service
                    return channels
                raise c.WinError(error)
            for i in range(row.naddr):
                # A lookup returns the connectable channel in RemoteAddr.
                dest = row.addresses[i].remote
                if dest.ptr and dest.size >= c.sizeof(BthAddress):
                    port = dest.ptr.contents.port
                    if 1 <= port <= 30:
                        channels.add(port)
    finally:
        ws.WSALookupServiceEnd(lookup)


def check_listener(address, own_channel=None):
    if local_channels(address) - {own_channel}:
        raise ReceiverConflict()


def advertise(address, channel, operation):
    guid = c.create_string_buffer(UUID(SERVICE).bytes_le)
    local = BthAddress(socket.AF_BLUETOOTH, int(address.replace(':', ''), 16), port=channel)
    info = AddressInfo(SocketAddress(c.pointer(local), c.sizeof(local)),
                       SocketAddress(), socket.SOCK_STREAM, socket.BTPROTO_RFCOMM)
    query = Query(c.sizeof(Query), 'PhoneMic', c.addressof(guid), namespace=16,
                  naddr=1, addresses=c.pointer(info))  # NS_BTH
    if ws.WSASetServiceW(c.byref(query), operation, 0):
        raise c.WinError(ws.WSAGetLastError())


@contextmanager
def listener():
    with listener_slot(), _listen() as server:
        yield server


@contextmanager
def _listen():
    address = radio_address()
    check_listener(address)
    with socket.socket(socket.AF_BLUETOOTH, socket.SOCK_STREAM, socket.BTPROTO_RFCOMM) as sock:
        # SOL_RFCOMM, SO_BTH_AUTHENTICATE and SO_BTH_ENCRYPT.
        for option in (0x80000001, 0x00000002):
            sock.setsockopt(3, c.c_int(option).value, 1)
        sock.bind((address, -1))  # BT_PORT_ANY
        sock.listen(1)
        channel = sock.getsockname()[1]
        if not 1 <= channel <= 30:
            raise OSError('无法分配蓝牙通道')
        advertise(address, channel, 0)
        try:
            check_listener(address, channel)
            yield sock, address
        finally:
            advertise(address, channel, 2)


def qr_matrix(address):
    code = qrcode.QRCode(box_size=5, border=4, error_correction=qrcode.constants.ERROR_CORRECT_M)
    code.add_data(f'PhoneMic/1/{address}/{SERVICE}')
    return code.get_matrix()


def pairing_ppm(address):
    # Tk reads raw PPM without an imaging library. Preserve the QR quiet zone.
    rows = qr_matrix(address)
    size = len(rows) * 5
    header = f'P6\n{size} {size}\n255\n'.encode('ascii')
    body = b''.join(b''.join(bytes([0 if cell else 255]) * 15 for cell in row) * 5 for row in rows)
    return header + body

