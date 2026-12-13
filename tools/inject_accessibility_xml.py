"""Replace res/xml/overlay_service.xml inside a built APK with a hand-built binary XML.

Why: the AAPT2 used by this AGP drops the two newest framework attributes
(android:canTakeScreenshot and android:isAccessibilityTool) when linking this
resource file, which silently disables AccessibilityService.takeScreenshot().
This script writes the same file directly, keeping every attribute.

Usage: python inject_accessibility_xml.py <in.apk> <out.apk> <desc_id> <summary_id>
"""

import struct
import sys
import zipfile

TARGET = 'res/xml/overlay_service.xml'


def u16(v):
    return struct.pack('<H', v)


def u32(v):
    return struct.pack('<I', v)


def enc(s):
    raw = s.encode('utf-8')
    out = b''
    if len(s) > 0x7F:
        out += bytes([0x80 | (len(s) >> 8), len(s) & 0xFF])
    else:
        out += bytes([len(s)])
    if len(raw) > 0x7F:
        out += bytes([0x80 | (len(raw) >> 8), len(raw) & 0xFF])
    else:
        out += bytes([len(raw)])
    return out + raw + b'\0'


def string_pool(strings):
    data = b''.join(enc(s) for s in strings)
    offsets = b''
    pos = 0
    for s in strings:
        offsets += u32(pos)
        pos += len(enc(s))
    body = offsets + data
    body += b'\0' * ((-(28 + len(body))) % 4)
    head = u16(1) + u16(28) + u32(28 + len(body))
    head += u32(len(strings)) + u32(0) + u32(0x100) + u32(28 + 4 * len(strings)) + u32(0)
    return head + body


def resource_map(ids):
    return u16(0x0180) + u16(8) + u32(8 + 4 * len(ids)) + b''.join(u32(i) for i in ids)


def chunk(kind, payload):
    return u16(kind) + u16(16) + u32(16 + len(payload)) + u32(1) + u32(0xFFFFFFFF) + payload


def build(desc_id, summary_id):
    names = [
        'accessibilityEventTypes',
        'accessibilityFeedbackType',
        'canRetrieveWindowContent',
        'canTakeScreenshot',
        'description',
        'summary',
        'notificationTimeout',
        'isAccessibilityTool',
        'accessibility-service',
        'android',
        'http://schemas.android.com/apk/res/android',
    ]
    ids = [0x01010380, 0x01010382, 0x01010385, 0x0101060f,
           0x01010020, 0x010101e9, 0x01010383, 0x01010641, 0, 0, 0]
    uri = 10
    attrs = [
        (0x11, 0x1820),      # event types: window state | content changed | scrolled
        (0x11, 0x10),        # accessibilityFeedbackType
        (0x12, 0),           # canRetrieveWindowContent = false
        (0x12, 1),           # canTakeScreenshot = true
        (0x01, desc_id),     # description
        (0x01, summary_id),  # summary
        (0x10, 1000),        # notificationTimeout
        (0x12, 0),           # isAccessibilityTool = false
    ]
    attr_bytes = b''
    for i, (dtype, data) in enumerate(attrs):
        attr_bytes += u32(uri) + u32(i) + u32(0xFFFFFFFF) + u16(8) + bytes([0, dtype]) + u32(data)
    payload = u32(0xFFFFFFFF) + u32(8)
    payload += u16(20) + u16(20) + u16(len(attrs)) + u16(0) + u16(0) + u16(0)
    payload += attr_bytes
    body = (string_pool(names) + resource_map(ids)
            + chunk(0x0100, u32(9) + u32(uri))
            + chunk(0x0102, payload)
            + chunk(0x0103, u32(0xFFFFFFFF) + u32(8))
            + chunk(0x0101, u32(9) + u32(uri)))
    return u16(3) + u16(8) + u32(8 + len(body)) + body


def main():
    src, dst, desc_id, summary_id = sys.argv[1], sys.argv[2], int(sys.argv[3], 0), int(sys.argv[4], 0)
    data = build(desc_id, summary_id)
    with zipfile.ZipFile(src) as zin, zipfile.ZipFile(dst, 'w') as zout:
        for info in zin.infolist():
            name = info.filename
            if name == TARGET:
                continue
            if name.startswith('META-INF/') and name.split('.')[-1] in ('SF', 'RSA', 'DSA', 'EC'):
                continue
            if name == 'META-INF/MANIFEST.MF':
                continue
            zout.writestr(info, zin.read(name), compress_type=info.compress_type)
        zout.writestr(TARGET, data, compress_type=zipfile.ZIP_STORED)
    print('wrote', dst)


if __name__ == '__main__':
    main()
