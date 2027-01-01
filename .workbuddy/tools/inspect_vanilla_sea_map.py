# -*- coding: utf-8 -*-
"""解码原版海图 Ground 层 gid 分布，核对海洋到底用哪个 tileset/tile（只读分析）。"""
import base64, gzip, os, struct, xml.etree.ElementTree as ET
from collections import Counter

ROOT = r"D:\ALSO2004\android-tool\RustedWarfareModStudio\app\src\main\assets\engine\vanilla\maps"

def decode_layer(b64, w, h):
    raw = gzip.decompress(base64.b64decode(b64))
    return [struct.unpack_from("<i", raw, i*4)[0] & 0x1FFFFFFF for i in range(w*h)]

def inspect(path):
    tree = ET.parse(path)
    root = tree.getroot()
    w = int(root.get("width")); h = int(root.get("height"))
    tss = root.findall("tileset")
    meta = []
    for i, ts in enumerate(tss):
        fg = int(ts.get("firstgid"))
        nxt = int(tss[i+1].get("firstgid"))-1 if i+1 < len(tss) else 0x7FFFFFFF
        img = ts.find("image")
        img_src = img.get("source") if img is not None else None
        src = ts.get("source")
        # tile properties
        props = {}
        for t in ts.findall("tile"):
            pe = t.find("properties")
            if pe is not None:
                props[int(t.get("id"))] = [p.get("name") for p in pe.findall("property")]
        meta.append((fg, nxt, ts.get("name"), src, os.path.basename(img_src) if img_src else None, props))

    def resolve(gid):
        if gid == 0: return None
        for fg, nxt, name, src, img, props in meta:
            if fg <= gid <= nxt:
                return name, src, img, props.get(gid-fg)
        return ("??未归属", None, None, None)

    ground = next(l for l in root.findall("layer") if l.get("name").lower()=="ground")
    gids = decode_layer(ground.find("data").text.strip(), w, h)
    c = Counter(gids)
    print("\n=== %s  (%dx%d) 地面 gid 分布 ===" % (os.path.basename(path), w, h))
    for gid, n in c.most_common(12):
        name, src, img, props = resolve(gid)
        print("  gid=%-5d 次数=%-6d tileset=%s img=%s props=%s" % (gid, n, name, img, props))

for rel in [r"skirmish\[p2]Big Island (2p).tmx",
            r"skirmish\[z;p10]Crossing Large (10p).tmx",
            r"skirmish\[p4]Islands (4p).tmx"]:
    p = os.path.join(ROOT, rel)
    if os.path.isfile(p):
        inspect(p)
