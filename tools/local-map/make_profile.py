#!/usr/bin/env python3
"""Usage: make_profile.py app.apk path/to/dexdump
Writes OsmAnd/baseline-profile/map-and-routes.txt: the methods of the map and the routes, which Android then compiles ahead of
time. The build takes no wildcards. Entries that no longer exist do no harm: run it again now and then."""
import pathlib, re, subprocess, sys, tempfile, zipfile

PACKAGES = re.compile(r"Lnet/osmand/(router|render|data|binary/BinaryMap|binary/Route|binary/OsmandOdb|plus/render|plus/routing|plus/resources"
                      r"|plus/views/(OsmandMap|AnimateDragging|MultiTouch|layers/(MapVector|Route|Point|MyLocation|MapText|base))"
                      r"|shared/routing|util/(MapUtils|MapAlgorithms|LongIdSet|TIntArray))"
                      r"|Lgnu/trove/(map/hash/T(Int|Long)|set/hash/T(Int|Long)|list/array/T(Int|Long)|impl/hash)"
                      r"|Lcom/google/protobuf/(CodedInput|WireFormat)")
rules = set()
with tempfile.TemporaryDirectory() as folder, zipfile.ZipFile(sys.argv[1]) as apk:
    for name in apk.namelist():
        if not re.fullmatch(r"classes\d*\.dex", name):
            continue
        out = subprocess.run([sys.argv[2], apk.extract(name, folder)], capture_output=True, text=True, errors="replace").stdout
        owner = method = None
        for line in out.splitlines():
            if "Class descriptor" in line:
                owner = line.split("'")[1]
                owner = owner if PACKAGES.match(owner) else None
                if owner:
                    rules.add(owner)
            elif owner and (m := re.match(r"\s+name\s+: '(.*)'", line)):
                method = m[1]
            elif owner and (m := re.match(r"\s+type\s+: '(\(.*)'", line)):
                rules.add(f"HSP{owner}->{method}{m[1]}")
target = pathlib.Path(__file__).resolve().parents[2] / "OsmAnd/baseline-profile/map-and-routes.txt"
target.write_text("\n".join(sorted(rules, key=lambda r: (r.removeprefix("HSP"), r))) + "\n")
print(len(rules), "rules")
