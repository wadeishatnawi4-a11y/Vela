#!/usr/bin/env python3
"""Puts one catalog region inside a finished, unsigned APK (SPEC 7.7), so it works with no download.

    bundle_region.py <region id> <in.apk> <out.apk>

Reads the published manifests, downloads the region's routing file, place pack and map, trims the
label fonts to the Latin and Arabic ranges, and adds them under assets/region/. Align and sign
the result afterward.
"""
import io, json, shutil, sys, urllib.request, zipfile

BASE = "https://github.com/PimpinPumpkin/Vela/releases/download/"
RANGES = {0, 256, 512, 768, 1536, 1792, 2048, 8192, 8448, 8704, 64256, 64512, 64768, 65024}


def get(url):
    with urllib.request.urlopen(url) as r:
        return r.read()


def row(manifest, rid):
    d = json.loads(get(BASE + manifest))
    rows = d if isinstance(d, list) else next(v for v in d.values() if isinstance(v, list))
    return next(r for r in rows if r["id"] == rid)


def fonts():
    src = zipfile.ZipFile(io.BytesIO(get(BASE + "map-fonts/map-fonts.zip")))
    out = io.BytesIO()
    with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
        for n in src.namelist():
            name = n.rsplit("/", 1)[-1]
            if name.endswith(".pbf") and int(name.split("-")[0]) in RANGES:
                z.writestr(n, src.read(n))
    return out.getvalue()


def main(rid, src, dst):
    obf, pack = row("obf-regions/obf-manifest.json", rid), row("poi-packs/poi-pack-manifest.json", rid)
    base = row("basemap-tiles/basemap-manifest.json", rid)
    files = {f"{rid}.obf": get(obf["url"]), "pack.zip": get(pack["url"]), f"{rid}.pmtiles": get(base["url"]), "fonts.zip": fonts()}
    info = {
        "id": rid, "name": obf["name"], "bbox": obf["bbox"],
        "obf": {"file": f"{rid}.obf", "rev": obf["rev"]},
        "pack": {"file": "pack.zip", "rev": pack["rev"]},
        "basemap": {"file": f"{rid}.pmtiles", "rev": base["rev"]},
        "fonts": "fonts.zip",
    }
    shutil.copyfile(src, dst)
    with zipfile.ZipFile(dst, "a") as z:
        z.writestr("assets/region/region.json", json.dumps(info))
        for n, b in files.items():
            # Stored: every one of them is compressed already.
            z.writestr(zipfile.ZipInfo("assets/region/" + n), b)
            print(n, len(b))


if __name__ == "__main__":
    main(*sys.argv[1:4])
