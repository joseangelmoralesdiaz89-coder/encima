"""Fabrica APKs sintéticos (AXML + zip + firma falsa) para probar el inspector."""
import io
import struct
import zipfile


def axml(elems):
    strings = []

    def S(s):
        if s not in strings:
            strings.append(s)
        return strings.index(s)
    body = b''
    for tag, attrs in elems:
        ab = b''
        for k, v in attrs.items():
            if isinstance(v, bool):
                raw, t, d = -1, 0x12, 0xFFFFFFFF if v else 0
            elif isinstance(v, int):
                raw, t, d = -1, 0x10, v
            else:
                raw = S(v)
                t, d = 3, raw
            ab += struct.pack('<iiiHBBI', -1, S(k), raw, 8, 0, t, d)
        size = 16 + 20 + len(ab)
        body += struct.pack('<HHIii', 0x102, 16, size, 1, -1)
        body += struct.pack('<iiHHHHHH', -1, S(tag), 20, 20, len(attrs), 0, 0, 0) + ab
    data = b''
    offs = []
    for s in strings:
        offs.append(len(data))
        e = s.encode('utf-16le')
        data += struct.pack('<H', len(s)) + e + b'\0\0'
    while len(data) % 4:
        data += b'\0'
    n = len(strings)
    ss = 28 + 4 * n
    pool = struct.pack('<HHIIIIII', 1, 28, ss + len(data), n, 0, 0, ss, 0)
    pool += b''.join(struct.pack('<I', o) for o in offs) + data
    total = 8 + len(pool) + len(body)
    return struct.pack('<HHI', 3, 8, total) + pool + body


def der(tag, c):
    n = len(c)
    ln = bytes([n]) if n < 128 else (b'\x81' + bytes([n]) if n < 256 else b'\x82' + n.to_bytes(2, 'big'))
    return bytes([tag]) + ln + c


def pkcs7(cert):
    sd = der(0x30, der(2, b'\x01') + der(0x31, b'') + der(0x30, der(6, b'\x2a')) + der(0xA0, cert))
    return der(0x30, der(6, b'\x2a') + der(0xA0, sd))


def add_v2_block(data, cert):
    def lp(b):
        return struct.pack('<I', len(b)) + b
    signed = lp(lp(b'')) + lp(lp(cert))
    val = lp(lp(lp(signed)))
    pair = struct.pack('<QI', len(val) + 4, 0x7109871a) + val
    size = len(pair) + 24
    blk = struct.pack('<Q', size) + pair + struct.pack('<Q', size) + b'APK Sig Block 42'
    ei = data.rfind(b'PK\x05\x06')
    cd = struct.unpack_from('<I', data, ei + 16)[0]
    out = bytearray(data[:cd] + blk + data[cd:])
    struct.pack_into('<I', out, ei + len(blk) + 16, cd + len(blk))
    return bytes(out)


def make_apk(pkg='com.demo', vc=10, vn='1.0', minsdk=21, libs=(), sign='v1', cert='A', split='',
             req_split=False):
    m = {'package': pkg, 'versionCode': vc, 'versionName': vn}
    if split:
        m['split'] = split
    els = [('manifest', m), ('uses-sdk', {'minSdkVersion': minsdk, 'targetSdkVersion': 33}),
           ('application', {'isSplitRequired': True} if req_split else {})]
    bio = io.BytesIO()
    with zipfile.ZipFile(bio, 'w') as z:
        z.writestr('AndroidManifest.xml', axml(els))
        z.writestr('classes.dex', b'dex')
        for a in libs:
            z.writestr('lib/%s/libx.so' % a, b'\x7fELF')
        if sign == 'v1':
            z.writestr('META-INF/CERT.RSA', pkcs7(der(0x30, b'cert-' + cert.encode())))
    data = bio.getvalue()
    if sign == 'v2':
        data = add_v2_block(data, der(0x30, b'cert-' + cert.encode()))
    return data


def make_bundle(parts):
    bio = io.BytesIO()
    with zipfile.ZipFile(bio, 'w') as z:
        for name, data in parts.items():
            z.writestr(name, data)
    return bio.getvalue()
