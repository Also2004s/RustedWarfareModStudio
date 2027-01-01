# -*- coding: utf-8 -*-
"""
静态/脚本校验：单单位演示地图（RwxSessionController.writeDemoMap 生成的 single_water.tmx /
single_plain.tmx）是否满足原版引擎 TileMap / MapLayer / Tileset / MapTile 的加载与通行判定要求。

不构建、不连设备。仅解析 Kotlin 源码里的 XML 模板，复刻 gzip+base64 编码，按引擎规则对账：
- 地图 orientation=orthogonal、tile 20、Ground/Items 层齐全（TileMap.java:1090-1134）
- tileset firstgid / gid 归属（TileMap.java:1328-1336 Tileset.containsGid）
- 每 tile properties 解析（Tileset.java:278-297）；water 属性 -> MapTile.isWater（MapTile.java:209-211）
- 通行：WATER 单位仅能走 isWater / water-bridge（PathCostMap.java:354）
- 贴图 / .tsx 在 APK assets 中真实存在（LegacyAssetPaths.vanilla 前缀 engine/vanilla/）

对账依据（原版文件:行号）：
- Tileset.java:111-120  元素构造：读 firstgid；有 source 则加载外部 .tsx，否则内联 parseTileset
- Tileset.java:253      imageKey = getFilename(source)（剥目录）
- Tileset.java:278-297 <tile id=..> + <property> 收集进 propertiesByTileId(id+firstGid)
- MapTile.java:105      getPropertiesByTileId(firstGid + localIndex)
- MapTile.java:209-211  property "water" 存在 -> isWater=true
- MapLayer.java:416-429 层名：ground(忽略大小写)、items 判定
- MapLayer.java:477-511 4 字节小端 gid，低 29 位掩码，gid 0 跳过
- PathCostMap.java:354  WATER 单位：!isWater && !isWaterBridge -> 阻挡 -1
"""

import base64
import gzip
import os
import re
import struct
import sys
import xml.etree.ElementTree as ET

ROOT = r"D:\ALSO2004\android-tool\RustedWarfareModStudio"
CONTROLLER = os.path.join(ROOT, r"rwx-android\src\main\kotlin\io\github\rwx\RwxSessionController.kt")
ASSETS_VANILLA = os.path.join(ROOT, r"app\src\main\assets\engine\vanilla")

failures = []
passes = []


def check(cond, msg):
    (passes if cond else failures).append(msg)
    print(("[PASS] " if cond else "[FAIL] ") + msg)


def encode_layer(gid, w, h):
    """复刻 Kotlin：4 字节小端 int32，gzip，Base64 NO_WRAP。"""
    raw = b"".join(struct.pack("<i", gid) for _ in range(w * h))
    return base64.b64encode(gzip.compress(raw)).decode("ascii")


def decode_layer(b64, w, h):
    raw = gzip.decompress(base64.b64decode(b64))
    return [struct.unpack_from("<i", raw, i * 4)[0] & 0x1FFFFFFF for i in range(w * h)]


def extract_xml_template(kotlin_src):
    m = re.search(r'val xml = """(.*?)"""', kotlin_src, re.S)
    if not m:
        raise SystemExit("未在源码中找到 writeDemoMap 的 XML 模板")
    return m.group(1)


def build_tmx(template, w, h, ground_gid):
    b64 = encode_layer(ground_gid, w, h)
    zero = encode_layer(0, w, h)
    xml = (template
           .replace("$w", str(w))
           .replace("$h", str(h))
           .replace("$b64", b64)
           .replace("$zeroB64", zero))
    return xml


def basename(p):
    return p.rsplit("/", 1)[-1]


def verify(branch, xml, expect_gid, expect_water):
    print("\n===== 分支: %s (expect gid=%d, water=%s) =====" % (branch, expect_gid, expect_water))
    root = ET.fromstring(xml)

    check(root.get("orientation") == "orthogonal", "map orientation=orthogonal")
    check(root.get("tilewidth") == "20" and root.get("tileheight") == "20", "tile 尺寸 20x20")

    layers = {l.get("name").lower(): l for l in root.findall("layer")}
    check("ground" in layers, "存在 Ground 层")
    check("items" in layers, "存在 Items 层（pathingOverrideLayer，原版强制要求）")

    # ground 层 gid 解码
    ground = layers["ground"]
    data = ground.find("data")
    gids = decode_layer(data.text.strip(), int(root.get("width")), int(root.get("height")))
    check(all(g == expect_gid for g in gids), "Ground 层全部 gid=%d（实际去重=%s）" %
          (expect_gid, sorted(set(gids))))

    tilesets = root.findall("tileset")
    # 按顺序重建 lastGid（TileMap.java:1084-1085）
    last_gids = []
    for i, ts in enumerate(tilesets):
        fg = int(ts.get("firstgid"))
        nxt = int(tilesets[i + 1].get("firstgid")) - 1 if i + 1 < len(tilesets) else 0x7FFFFFFF
        last_gids.append((fg, nxt))

    def resolve(gid):
        for i, (fg, lg) in enumerate(last_gids):
            if fg <= gid <= lg:
                return i, gid - fg
        return None, None

    ti, local = resolve(expect_gid)
    check(ti is not None, "gid=%d 能归属到某个 tileset" % expect_gid)
    ts = tilesets[ti]
    src = ts.get("source")
    image = ts.find("image")
    img_src = image.get("source") if image is not None else None
    print("       tileset[%d] firstgid=%d source=%s image=%s local=%s" %
          (ti, int(ts.get("firstgid")), src, img_src, local))

    if expect_water:
        check(ts.get("name") == "Shallow Water", "水面 tileset 名=Shallow Water（对齐原版 Big Island）")
        check(basename(img_src or "") == "shallowwater.png", "水面位图=shallowwater.png")
        check(ts.get("tilecount") == "1" and ts.get("columns") == "1",
              "水面 tileset tilecount=1 columns=1（对齐原版内联写法）")

    # 该 gid 对应 tile 的 properties
    prop_map = {}
    for tile in ts.findall("tile"):
        tid = int(tile.get("id"))
        props = {}
        pe = tile.find("properties")
        if pe is not None:
            for p in pe.findall("property"):
                props[p.get("name")] = p.get("value")
        prop_map[tid] = props
    props = prop_map.get(local, {})
    if expect_water:
        check("water" in props, "地面 tile(local=%d) 带 water 属性 -> isWater=true（MapTile.java:209）" % local)
    else:
        check("water" not in props, "平原地面 tile 不带 water 属性")

    # 资产存在性
    if src:  # 外部 .tsx
        tsx_path = os.path.join(ASSETS_VANILLA, "tilesets", src)
        check(os.path.isfile(tsx_path), "外部 .tsx 存在: tilesets/%s" % src)
    if img_src:
        img_path = os.path.join(ASSETS_VANILLA, "tilesets", "bitmaps", basename(img_src))
        check(os.path.isfile(img_path), "位图存在: tilesets/bitmaps/%s" % basename(img_src))

    # 通行结论（PathCostMap.java:354）
    if expect_water:
        check(expect_water and "water" in props, "WATER 海军单位可在该地面通行（isWater=true）")
    return root


def main():
    with open(CONTROLLER, encoding="utf-8") as f:
        src = f.read()
    tpl = extract_xml_template(src)

    # 复刻 writeDemoMap 的 w/h 与 groundGid（RwxSessionController.kt:520-521）
    W = H = 60
    plain = build_tmx(tpl, W, H, 1)
    water = build_tmx(tpl, W, H, 1000)

    verify("plain", plain, 1, expect_water=False)
    verify("water", water, 1000, expect_water=True)

    print("\n===== 汇总 =====")
    print("PASS %d / FAIL %d" % (len(passes), len(failures)))
    if failures:
        print("失败项：")
        for fmsg in failures:
            print("  - " + fmsg)
        sys.exit(1)


if __name__ == "__main__":
    main()
