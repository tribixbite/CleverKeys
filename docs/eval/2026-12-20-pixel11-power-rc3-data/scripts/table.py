"""Print one line per run dir from summary.json."""
import json, sys
for d in sys.argv[1:]:
    s = json.load(open(f"{d}/summary.json")); p = s["power_mW"]; f = s["frames"]
    print(f"{s['name']:18s} tot {p['total']:7.1f} disp {p['display']:6.1f} cpu {p['cpu']:6.1f} gpu {p['gpu']:5.1f} mem {p['mem']:5.1f} gmc {p['gmc']:5.1f} ldo {p['ldo']:6.1f} radio {p['radio']:5.1f} | cpu_s {s['cpu_s']:5.2f} pss {s['pss_MB']} gfx {s['graphics_MB']} fr {f['total']}({f['janky']}) passes {s['passes']} pid {s['pid']}/{s['pid_end']} shown {s['ime_shown_end']}")
