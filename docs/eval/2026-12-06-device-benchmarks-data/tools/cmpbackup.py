"""cmpbackup.py ORIG_DIR AFTER_DIR : compare two unzipped full backups (before the benchmark, and
re-exported after the restore): preferences (key by key), short-swipe customizations,
dictionaries, clipboard entries (content multiset per section), media file names."""
import json, os, sys
from collections import Counter
a, b = sys.argv[1], sys.argv[2]
def j(d, n):
    p = os.path.join(d, n)
    return json.load(open(p)) if os.path.exists(p) else None
ca, cb = j(a, "config.json"), j(b, "config.json")
pa, pb = ca.get("preferences", {}), cb.get("preferences", {})
diff = [k for k in sorted(set(pa) | set(pb)) if pa.get(k) != pb.get(k)]
print(f"preferences: {len(pa)} before, {len(pb)} after, {len(diff)} differ")
for k in diff:
    print(f"  {k}: {pa.get(k, '<absent>')!r} -> {pb.get(k, '<absent>')!r}")
print("short_swipe_customizations equal:", ca.get("short_swipe_customizations") == cb.get("short_swipe_customizations"))
da, db = j(a, "dictionaries.json"), j(b, "dictionaries.json")
strip = lambda d: {k: v for k, v in (d or {}).items() if k not in ("export_date", "metadata", "exported_at")}
print("dictionaries equal (ignoring export date):", strip(da) == strip(db))
if strip(da) != strip(db):
    for k in sorted(set(strip(da)) | set(strip(db))):
        if strip(da).get(k) != strip(db).get(k):
            print("  differs:", k)
xa, xb = j(a, "clipboard_history.json") or {}, j(b, "clipboard_history.json") or {}
for sec in ("active_entries", "pinned_entries", "todo_entries"):
    A = Counter(e.get("content") for e in xa.get(sec, []))
    B = Counter(e.get("content") for e in xb.get(sec, []))
    print(f"clipboard {sec}: {sum(A.values())} before, {sum(B.values())} after, missing {sum((A - B).values())}, extra {sum((B - A).values())}")
    for c in list((B - A).elements())[:3]:
        print("   extra:", repr(c)[:100])
ma = sorted(n for n in os.listdir(a) if n.startswith("clipboard_media"))
