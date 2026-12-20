#!/usr/bin/env python3
"""Makes dvbsub.ts, the test stream with a DVB subtitle PID, a teletext PID and a data PID (SubtitleTracksTest).

1. A tiny video with two sound tracks, from ffmpeg:
   ffmpeg -f lavfi -i "testsrc2=size=96x54:rate=25" -f lavfi -i "sine=frequency=440:sample_rate=22050" \
     -f lavfi -i "sine=frequency=660:sample_rate=22050" -t 2 -map 0:v -map 1:a -map 2:a -c:v libx264 -preset ultrafast \
     -profile:v baseline -g 25 -b:v 30k -c:a aac -b:a 8k -ac 1 -metadata:s:a:0 language=eng -metadata:s:a:1 language=spa \
     -mpegts_flags +resend_headers -f mpegts base.ts
2. python3 make_dvbsub_ts.py base.ts dvbsub.ts

ffmpeg cannot write DVB subtitles from text, so this script adds them: the PMT gains three streams (DVB subtitles on
PID 0x103 with descriptor 0x59, teletext on 0x104 with descriptor 0x56, private data on 0x105), and a DVB subtitle
display set (page composition + end of display set) and a teletext packet follow every video keyframe, timed to it.
"""
import struct
import sys

PMT_PID, VIDEO_PID, SUB_PID, TTX_PID, DATA_PID = 0x1000, 0x100, 0x103, 0x104, 0x105


def crc32_mpeg(data):
    crc = 0xFFFFFFFF
    for b in data:
        crc ^= b << 24
        for _ in range(8):
            crc = ((crc << 1) ^ 0x04C11DB7) if crc & 0x80000000 else (crc << 1)
            crc &= 0xFFFFFFFF
    return crc


def pid_of(p):
    return ((p[1] & 0x1F) << 8) | p[2]


def payload_of(p):
    afc = (p[3] >> 4) & 3
    at = 4
    if afc & 2:
        at += 1 + p[4]
    return p[at:] if afc & 1 else b""


def packet(pid, payload, pusi, cc):
    assert len(payload) <= 184
    head = bytes([0x47, (0x40 if pusi else 0) | (pid >> 8), pid & 0xFF])
    if len(payload) == 184:
        return head + bytes([0x10 | cc]) + payload
    stuff = 184 - len(payload) - 1  # adaptation field length
    af = bytes([stuff]) + (bytes([0x00]) + b"\xff" * (stuff - 1) if stuff > 0 else b"")
    return head + bytes([0x30 | cc]) + af + payload


def pts_bytes(pts, prefix=0x2):
    return bytes([
        (prefix << 4) | (((pts >> 30) & 7) << 1) | 1,
        (pts >> 22) & 0xFF, (((pts >> 15) & 0x7F) << 1) | 1,
        (pts >> 7) & 0xFF, ((pts & 0x7F) << 1) | 1,
    ])


def read_pts(pes):
    if pes[:3] != b"\x00\x00\x01" or not (pes[7] & 0x80):
        return None
    b = pes[9:14]
    return (((b[0] >> 1) & 7) << 30) | (b[1] << 22) | ((b[2] >> 1) << 15) | (b[3] << 7) | (b[4] >> 1)


def new_pmt(section):
    # section: table_id .. CRC. Keep the header and streams, add ours, recompute the length and CRC.
    length = ((section[1] & 0x0F) << 8) | section[2]
    body = section[3:3 + length - 4]
    sub = bytes([0x06, 0xE0 | (SUB_PID >> 8), SUB_PID & 0xFF, 0xF0, 10, 0x59, 8]) + b"eng" + bytes([0x10, 0, 1, 0, 1])
    ttx = bytes([0x06, 0xE0 | (TTX_PID >> 8), TTX_PID & 0xFF, 0xF0, 7, 0x56, 5]) + b"eng" + bytes([(0x02 << 3) | 1, 0x00])
    data = bytes([0x05, 0xE0 | (DATA_PID >> 8), DATA_PID & 0xFF, 0xF0, 0])
    body = body + sub + ttx + data
    head = bytes([section[0], (section[1] & 0xF0) | ((len(body) + 4) >> 8), (len(body) + 4) & 0xFF])
    out = head + body
    return out + struct.pack(">I", crc32_mpeg(out))


def dvb_pes(pts, version):
    segs = bytes([0x20, 0x00])
    segs += bytes([0x0F, 0x10, 0x00, 0x01, 0x00, 0x02, 5, (version << 4) | (2 << 2) | 3])  # page composition, mode change
    segs += bytes([0x0F, 0x80, 0x00, 0x01, 0x00, 0x00])  # end of display set
    segs += b"\xff"
    head = bytes([0x84, 0x80, 5]) + pts_bytes(pts)
    return b"\x00\x00\x01\xbd" + struct.pack(">H", len(head) + len(segs)) + head + segs


def ttx_pes(pts):
    head = bytes([0x84, 0x80, 0x24]) + pts_bytes(pts) + b"\xff" * 31
    data = bytes([0x10]) + bytes([0x02, 0x2C]) + b"\xff" * 44
    return b"\x00\x00\x01\xbd" + struct.pack(">H", len(head) + len(data)) + head + data


def main(src, dst):
    raw = open(src, "rb").read()
    packets = [raw[i:i + 188] for i in range(0, len(raw), 188)]
    out = []
    cc = {SUB_PID: 0, TTX_PID: 0}
    version = 0
    for p in packets:
        pid = pid_of(p)
        if pid == PMT_PID and p[1] & 0x40:
            pl = payload_of(p)
            section = new_pmt(pl[1 + pl[0]:])
            out.append(packet(PMT_PID, b"\x00" + section + b"\xff" * (183 - len(section)), True, p[3] & 0x0F))
            continue
        out.append(p)
        pl = payload_of(p)
        afc = (p[3] >> 4) & 3
        keyframe = bool(afc & 2) and p[4] > 0 and bool(p[5] & 0x40)
        if pid == VIDEO_PID and p[1] & 0x40 and keyframe:
            pts = read_pts(pl)
            if pts is None:
                continue
            for spid, pes in ((SUB_PID, dvb_pes(pts, version)), (TTX_PID, ttx_pes(pts))):
                out.append(packet(spid, pes, True, cc[spid]))
                cc[spid] = (cc[spid] + 1) & 0x0F
            version = (version + 1) & 0x0F
    open(dst, "wb").write(b"".join(out))


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
