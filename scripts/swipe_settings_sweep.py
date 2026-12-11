#!/usr/bin/env python3
"""Outcome rates of real word swipes under non-default gesture settings.

For docs/audit/2026-12-10-swipe-robustness-and-settings-audit.md. Drives the route model
(scripts/short_swipe_route_model.py, rule 'shape2' + dwell 'entry' = the code after the
2026-12-10 fixes) over the FUTO corpus with one setting changed at a time and prints, per row,
how many word swipes end as a word, as a tap of the first letter, or as a subkey.

Usage: python3 scripts/swipe_settings_sweep.py [rows] [path/to/futo_train100k.jsonl.gz]
rows defaults to 30000 (the first N corpus rows; 0 = all, about 99,000 words).
Corpus: ~/.cache/cleverkeys-test/futo_train100k.jsonl.gz (local only, never committed).
"""
import collections, gzip, json, math, os, sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import short_swipe_route_model as m

# latn_qwerty_us_swiftkey_style.xml: a north subkey on every letter (digits, then symbols).
SWIFTKEY = {
    **{c: {'n': d, 'ne': s} for c, d, s in zip('qwertyuiop', '1234567890', '%^~|[]<>{}')},
    **{c: {'n': s} for c, s in zip('asdfghjkl', '@#&*-+=()')},
    **{c: {'n': s} for c, s in zip('zxcvbnm', '_$"\':;/')},
}
# Letter subkeys of the other shipped layouts with subkeys on the cardinal directions of
# letters, read off src/main/layouts (2026-12-10). `loc` subkeys are off by default and left
# out. The corpus geometry (QWERTY, rows staggered 0 / 0.5 / 1.5 keys) is kept for all of them:
# latn_qwerty_bqn and latn_qwerty_apl have the same letter order but no stagger on the second
# row and a digit row above, so their rows are an approximation of those layouts.
JULOW = {
    'q': {'ne': '1'}, 'w': {'nw': '~', 'ne': '2', 'sw': '@', 'se': 'we '}, 'e': {'nw': '!', 'ne': '3', 'sw': '#'},
    'r': {'ne': '4', 'sw': '$'}, 't': {'ne': '5', 'sw': '%', 'e': 'to '}, 'y': {'ne': '6', 'sw': '^'},
    'u': {'ne': '7', 'sw': '&', 'n': 'up '}, 'i': {'nw': '*', 'ne': '8', 'sw': "I'd ", 'w': 'it ', 'se': "I'm "},
    'o': {'nw': 'of ', 'ne': '9', 'sw': '(', 'se': ')', 's': 'on ', 'w': 'or '}, 'p': {'ne': '0'},
    'a': {'ne': '`', 'e': 'as ', 'w': 'at '}, 's': {'ne': 'so '}, 'd': {'ne': 'do '},
    'g': {'nw': '-', 'ne': 'go ', 'sw': '_'}, 'h': {'ne': '=', 'sw': '+', 'e': 'hi '}, 'j': {'se': '}', 'sw': '{'},
    'k': {'sw': '[', 'se': ']'}, 'l': {'ne': '|', 'sw': '\\'}, 'c': {'ne': '<', 'sw': '.'}, 'v': {'ne': '>', 'sw': ','},
    'b': {'nw': 'be ', 'ne': '?', 'sw': '/', 'n': 'by '}, 'n': {'ne': ':', 'sw': ';', 'n': 'no '},
    'm': {'nw': 'me ', 'ne': '"', 'sw': "'"},
}
BQN = {
    'q': {'nw': '⌽', 'ne': '˜'}, 'w': {'nw': '𝕨', 'sw': "'", 'se': '"'}, 'e': {'nw': '∊', 'ne': '⍷'},
    'r': {'nw': '↑', 'ne': '𝕣', 'sw': '←', 'se': '⇐'}, 't': {'nw': '∧', 'ne': '⍋', 'sw': '↩', 'se': '→'},
    'y': {'nw': '¬', 'ne': '√', 'se': '÷', 'sw': '-'}, 'u': {'nw': '⊔', 'ne': '⋆', 'se': '×', 'sw': '+'},
    'i': {'nw': '⊏', 'ne': '⊑', 'sw': '[', 'se': '{'}, 'o': {'nw': '⊐', 'ne': '⊒', 'sw': ']', 'se': '}'},
    'p': {'nw': 'π', 'ne': '⍳'}, 'a': {'ne': '⍉'}, 's': {'nw': '𝕤'}, 'd': {'nw': '↕', 'se': '∾'},
    'f': {'nw': '𝕗', 'se': '≍'}, 'g': {'nw': '𝕘', 's': '_'}, 'h': {'nw': '⊸', 'ne': '«'},
    'j': {'nw': '∘', 'w': '⊣', 'e': '⊢'}, 'k': {'nw': '○', 'ne': '⌾'}, 'l': {'nw': '⟜', 'ne': '»'},
    'z': {'nw': '⥊', 'ne': '⋈'}, 'x': {'nw': '𝕩'}, 'c': {'nw': '↓', 'ne': '˙', 'sw': '.', 'se': ':'},
    'v': {'nw': '∨', 'ne': '⍒', 's': '‿'}, 'b': {'s': '⌊', 'n': '⌈'},
    'n': {'nw': '≤', 'ne': '≥', 'n': '≠', 'sw': '<', 'se': '>', 's': '='}, 'm': {'nw': '≡', 'ne': '≢', 'sw': '/', 'se': '?'},
}
APL = {
    'q': {'ne': '?'}, 'w': {'ne': '⍵', 'sw': "'", 'se': '"'}, 'e': {'nw': '∊', 'ne': '⍷'}, 'r': {'nw': '⍴', 'sw': '←'},
    't': {'nw': '⍨', 'se': '→'}, 'y': {'nw': '↑', 'ne': '⌹', 'se': '÷', 'sw': '-'}, 'u': {'nw': '↓', 'ne': '⍮', 'se': '×', 'sw': '+'},
    'i': {'nw': '⍳', 'ne': '⍸', 'sw': '[', 'se': '{'}, 'o': {'nw': '○', 'ne': '⍥', 'sw': ']', 'se': '}'},
    'p': {'nw': '⍣', 'sw': '⍬'}, 'a': {'ne': '⍺'}, 's': {'nw': '⌈', 'ne': 'ᑈ', 'se': '«'}, 'd': {'nw': '⌊', 'ne': 'ᐵ', 'se': '»'},
    'f': {'s': '…'}, 'g': {'nw': '∇', 's': '_'}, 'h': {'nw': '∆'}, 'j': {'nw': '∘', 'ne': '⍤', 'w': '⊣', 'e': '⊢'},
    'k': {'ne': '⌸'}, 'l': {'nw': '⎕', 'ne': '⌷', 'se': '⍪'}, 'z': {'nw': '⊂', 'se': '⍝'}, 'x': {'nw': '⊃'},
    'c': {'nw': '∩', 'ne': '⍛', 'sw': '.', 'se': ':'}, 'v': {'nw': '∪', 'ne': '√'}, 'b': {'nw': '⊥', 'ne': '⍎', 'sw': '⌿', 'se': '⍀'},
    'n': {'nw': '⊤', 'ne': '⍕', 'sw': '/', 'se': '\\'}, 'm': {'nw': '≡', 'ne': '≢', 'sw': '∥', 'se': '⍠'},
}
# Backspace on the default layout (`ne` delete, `nw` delete_last_word); a 1.5-wide key.
BACKSPACE = {'backspace': {'ne': 'delete', 'nw': 'delete_last_word'}}
FIXED = dict(rule='shape2', dwell='entry')


def load(path, limit):
    raw = []
    with gzip.open(path, 'rt') as fh:
        for line in fh:
            r = json.loads(line)
            w = r['word']
            if len(w) >= 2 and w.isalpha():
                raw.append((w.lower(), r['pts']))
            if limit and len(raw) >= limit:
                break
    return raw


def scaled(raw, g, tscale=1.0):
    return [(w, [(p[0] * g.W, p[1] * g.H, p[2] * tscale) for p in pts]) for w, pts in raw]


def run(title, rows, g, watch=('the', 'see', 'we', 'pool', 'it', 'pop'), **kw):
    out = collections.Counter()
    per = {w: collections.Counter() for w in watch}
    vals = collections.Counter()
    n = 0
    for w, pts in rows:
        o, i = m.route(pts, g, **{**FIXED, **kw})
        if o == 'NONLETTER':
            continue
        n += 1
        cls = 'word' if o.startswith('WORD') else o.lower()
        out[cls] += 1
        if w in per:
            per[w][cls] += 1
        if o == 'SUBKEY':
            vals[(w, i['val'])] += 1
        out['_' + o] += 1
    pct = lambda c: '%5.2f%%' % (100.0 * c / n)
    latch = out['_WORD_LATCH']
    print('%-46s n=%d word %s (latched mid-move %s) tap %s subkey %s' % (
        title, n, pct(out['word']), pct(latch), pct(out['tap']), pct(out['subkey'])))
    cells = []
    for w in watch:
        t = sum(per[w].values())
        if t:
            cells.append('%s %d: tap %d subkey %d' % (w, t, per[w]['tap'], per[w]['subkey']))
    print('      ' + '; '.join(cells))
    if vals:
        print('      top subkeys: ' + ', '.join('%s>%s x%d' % (w, v, c) for (w, v), c in vals.most_common(8)))
    return out


def hold_risk(rows, g, timeout_ms=600, still_px=15.0, max_pct=141):
    """Word swipes on which the long-press timer would act (Pointers.handleLongPress): the
    finger is within HOLD_STILLNESS_PX of the touch-down point when the timer fires and the
    swipe has not latched as a word (approximated as: never farther than the boundary so far).
    'late start' = the finger had not yet moved 15 px at all; 'came back' = it had."""
    late = back = n = 0
    max_b = max_pct / 100 * g.diag
    for w, pts in rows:
        if g.key_at(pts[0][0], pts[0][1]) is None or pts[-1][2] - pts[0][2] < timeout_ms:
            n += 1
            continue
        n += 1
        x0, y0, t0 = pts[0]
        far = 0.0
        pos = None
        for (x, y, t) in pts[1:]:
            if t - t0 >= timeout_ms:
                pos = (x, y)
                break
            far = max(far, math.hypot(x - x0, y - y0))
        if pos is None or far > max_b:
            continue
        if math.hypot(pos[0] - x0, pos[1] - y0) <= still_px:
            if far <= still_px:
                late += 1
            else:
                back += 1
    print('long-press at %d ms, stillness %.0f px: n=%d late start %d (%.3f%%), came back to the start %d (%.3f%%)' % (
        timeout_ms, still_px, n, late, 100.0 * late / n, back, 100.0 * back / n))


AXIS = {'n': -90.0, 'ne': -45.0, 'e': 0.0, 'se': 45.0, 's': 90.0, 'sw': 135.0, 'w': 180.0, 'nw': -135.0}


def in_key_core(g, x, y, k0, core=0.6):
    """Whether (x, y) is in the middle `core` box of a letter key other than k0."""
    k = g.key_at(x, y)
    if k is None or k == k0:
        return False
    cx, cy = g.center(k)
    return abs(x - cx) <= core / 2 * g.kw and abs(y - cy) <= core / 2 * g.rowH


def off_axis(dx, dy, d):
    a = math.degrees(math.atan2(dy, dx)) - AXIS[d]
    return abs((a + 180.0) % 360.0 - 180.0)


def rule_options(title, rows, g, sub):
    """Fix options for F2 (a straight two-letter word released in an occupied sector), on word
    swipes: how many candidate subkey outcomes each rule turns into words.
    B = the release lies in the middle 60 % box of another letter key; C = the release vector
    is more than 11.25 degrees off the sector's axis."""
    tot = b = c = both = n = 0
    for w, pts in rows:
        o, i = m.route(pts, g, **FIXED, sub=sub)
        if o == 'NONLETTER':
            continue
        n += 1
        if o != 'SUBKEY' or not i.get('cand'):
            continue
        tot += 1
        rb = in_key_core(g, pts[-1][0], pts[-1][1], i['k0'])
        rc = off_axis(i['dx'], i['dy'], i['dir']) > 11.25
        b += rb
        c += rc
        both += rb or rc
    print('%-34s n=%d candidate subkeys %d (%.2f%%): rule B rescues %d, rule C %d, either %d' % (
        title, n, tot, 100.0 * tot / n, b, c, both))


def flick_cost(title, g, sub, dirs):
    """The same rules on synthetic deliberate flicks (the previous audit's generator, plus the
    cardinal directions): how many intended subkeys each rule would turn into word decodes."""
    import random
    vec = {'n': (0, -1), 's': (0, 1), 'e': (1, 0), 'w': (-1, 0), 'nw': (-1, -1), 'ne': (1, -1), 'sw': (-1, 1), 'se': (1, 1)}
    for lo, hi in ((60, 110), (110, 170), (170, 260)):
        rnd = random.Random(11)
        n = ok = b = c = 0
        for k, subs in sub.items():
            for d, v in subs.items():
                if d not in dirs:
                    continue
                for _ in range(60):
                    cx, cy = g.center(k)
                    x0 = cx + rnd.uniform(-.3, .3) * g.kw
                    y0 = cy + rnd.uniform(-.3, .3) * g.rowH
                    vx, vy = vec[d]
                    a = math.atan2(vy, vx) + math.radians(rnd.gauss(0, 8))
                    length = rnd.uniform(lo, hi)
                    dur = rnd.uniform(60, 180)
                    steps = max(2, int(dur / (1000 / 120)))
                    pts = [(x0 + length * j / steps * math.cos(a), y0 + length * j / steps * math.sin(a), round(dur * j / steps)) for j in range(steps + 1)]
                    o, i = m.route(pts, g, **FIXED, sub=sub)
                    n += 1
                    if o == 'SUBKEY' and i['val'] == v:
                        ok += 1
                        if i.get('cand'):
                            b += in_key_core(g, pts[-1][0], pts[-1][1], i['k0'])
                            c += off_axis(i['dx'], i['dy'], i['dir']) > 11.25
        print('%-34s flicks %3d-%3d px: intended subkey %.1f%%; rule B would take %.1f%%, rule C %.1f%%' % (
            title, lo, hi, 100.0 * ok / n, 100.0 * b / n, 100.0 * c / n))


# --------------------------------------------------------------------------- F2 containment

#: Policies compared by `containment`: (label, shape test on, containment threshold or None).
POLICY_THRESHOLDS = (0.2, 0.25, 0.3, 0.35, 0.4, 0.5, 0.6)


def decide(o, i, shape_on, thr, margin, by):
    """The outcome of a probed route (`route(..., probe=True)`) under a policy: the shape test
    on or off, and the containment rule at `thr` (None = off) with `margin` key widths, for word
    candidates only. Gestures outside the short-swipe zone and non-candidates keep the routed
    outcome (the rule is not applied to them)."""
    if 'shares' not in i or not i.get('cand'):
        if o == 'WORD_SHAPE':  # cannot happen without a candidate; kept for completeness
            return 'word', None
        return ('word' if o.startswith('WORD') else 'subkey' if o == 'SUBKEY' else 'tap'), i.get('val')
    if shape_on and i.get('shape_word'):
        return 'word', None
    if thr is not None and i['shares'][(by, margin)] <= thr:
        return 'word', None
    if i.get('v'):
        return 'subkey', i['v']
    return 'word', None


def policies():
    yield 'shape only (as built)', True, None, 0.0, 'length'
    for mg in m.PROBE_MARGINS:
        for thr in POLICY_THRESHOLDS:
            yield 'containment alone <= %.0f%%, margin %.1f key, length' % (thr * 100, mg), False, thr, mg, 'length'
    for thr in POLICY_THRESHOLDS:
        yield 'containment alone <= %.0f%%, margin 0.0 key, samples' % (thr * 100), False, thr, 0.0, 'samples'
    for mg in m.PROBE_MARGINS:
        for thr in POLICY_THRESHOLDS:
            yield 'shape + containment <= %.0f%%, margin %.1f key, length' % (thr * 100, mg), True, thr, mg, 'length'


def gen_flick(g, k, d, length, dur, aim_deg, bow, hook, rnd, hz=120):
    """A deliberate flick from a random point in the middle 60 % of key k toward direction d
    (any of the eight), aim noise aim_deg, a lateral bow of bow x length, and an optional hook
    back of hook x length before the lift (3 samples, +/-15 degrees)."""
    vec = {'n': (0, -1), 's': (0, 1), 'e': (1, 0), 'w': (-1, 0), 'nw': (-1, -1), 'ne': (1, -1), 'sw': (-1, 1), 'se': (1, 1)}
    l, t, r, b = g.rect(k)
    x0 = (l + r) / 2 + rnd.uniform(-.3, .3) * (r - l)
    y0 = (t + b) / 2 + rnd.uniform(-.3, .3) * (b - t)
    vx, vy = vec[d]
    a = math.atan2(vy, vx) + math.radians(aim_deg)
    n = max(2, int(dur / (1000 / hz)))
    pts = []
    for j in range(n + 1):
        f = j / n
        sag = bow * length * math.sin(math.pi * f)
        pts.append((x0 + length * f * math.cos(a) - sag * math.sin(a), y0 + length * f * math.sin(a) + sag * math.cos(a), round(f * dur)))
    if hook > 0:
        ex, ey, et = pts[-1]
        ha = a + math.radians(rnd.gauss(0, 15))
        for j in range(1, 4):
            pts.append((ex - hook * length * j / 3 * math.cos(ha), ey - hook * length * j / 3 * math.sin(ha), et + 8 * j))
    return pts


#: The synthetic deliberate-flick sets of both audits: (label, bow range, hook).
FLICK_SHAPES = (('straight (bow <= 6 %)', 0.06, 0.0), ('bowed <= 15 %', 0.15, 0.0),
                ('bow <= 10 %, hook back 20 %', 0.10, 0.20), ('bow <= 10 %, hook back 33 %', 0.10, 0.33))
FLICK_BANDS = ((60, 110), (110, 170), (170, 260))


def flick_sets(g):
    """(label, subkey table, directions) for every flick family measured."""
    corners = ('nw', 'ne', 'sw', 'se')
    return (
        ('default layout, corner subkeys', m.SUB, corners),
        ('SwiftKey-style, north subkeys', SWIFTKEY, ('n',)),
        ('SwiftKey-style, north-east subkeys', SWIFTKEY, ('ne',)),
        ('julow, cardinal word shortcuts', JULOW, ('n', 's', 'e', 'w')),
        ('Backspace (1.5 wide) nw / ne', BACKSPACE, ('nw', 'ne')),
    )


def flick_runs(g, sub, dirs, seed=11, per=60):
    """Routes every synthetic flick once (probed); yields (shape, band, intended, outcome, info)."""
    import random
    for label, bow, hook in FLICK_SHAPES:
        for lo, hi in FLICK_BANDS:
            rnd = random.Random(seed)
            for k, subs in sub.items():
                for d, v in subs.items():
                    if d not in dirs:
                        continue
                    for _ in range(per):
                        pts = gen_flick(g, k, d, rnd.uniform(lo, hi), rnd.uniform(60, 180), rnd.gauss(0, 8),
                                        rnd.uniform(-bow, bow), hook, rnd)
                        o, i = m.route(pts, g, **FIXED, sub=sub, probe=True, specials=True)
                        yield label, (lo, hi), v, o, i


def containment(limit=0):
    """F2 (maintainer, 2026-12-10): may a gesture take a subkey only when most of its path lies
    inside its starting key? Real word swipes on every layout with letter subkeys in cardinal
    directions, synthetic deliberate flicks, every policy; plus where flicks and words lie."""
    path = os.path.expanduser('~/.cache/cleverkeys-test/futo_train100k.jsonl.gz')
    raw = load(path, limit)
    g = m.Geo(1080, 160)
    rows = scaled(raw, g)
    layouts = (('default', m.SUB), ('SwiftKey-style', SWIFTKEY), ('julow', JULOW), ('bqn', BQN), ('apl', APL))
    pols = list(policies())
    # One probed routing pass per layout.
    probed = {}
    for name, sub in layouts:
        probed[name] = [(w, *m.route(pts, g, **FIXED, sub=sub, probe=True)) for w, pts in rows]
    n = sum(1 for _, o, _ in probed['default'] if o != 'NONLETTER')
    print('== F2 containment: %d real word swipes; subkey outcomes per layout under each policy' % n)
    print('%-58s %s' % ('policy', '  '.join('%-15s' % name for name, _ in layouts)))
    watch = ('see', 'by', 'the', 'we', 'as', 'de', 'lo', 'it')
    for label, shape_on, thr, mg, by in pols:
        cells = []
        for name, _ in layouts:
            c = 0; per = collections.Counter()
            for w, o, i in probed[name]:
                if o == 'NONLETTER':
                    continue
                cls, _v = decide(o, i, shape_on, thr, mg, by)
                if cls == 'subkey':
                    c += 1
                    if w in watch:
                        per[w] += 1
            cells.append('%5d (%.3f%%)' % (c, 100.0 * c / n))
        print('%-58s %s' % (label, '  '.join(cells)))
    # Per-word detail for the as-built and the 50 % no-margin rule.
    for name, _ in layouts:
        for label, shape_on, thr, mg, by in (pols[0], ('shape + containment <= 30%, margin 0.0', True, 0.3, 0.0, 'length'), ('shape + containment <= 50%, margin 0.0', True, 0.5, 0.0, 'length')):
            per = collections.Counter(); tot = collections.Counter()
            for w, o, i in probed[name]:
                if o == 'NONLETTER':
                    continue
                tot[w] += 1
                if decide(o, i, shape_on, thr, mg, by)[0] == 'subkey':
                    per[(w, decide(o, i, shape_on, thr, mg, by)[1])] += 1
            print('   %-15s %-42s %s' % (name, label, ', '.join('%s>%s %d/%d' % (w, v, c, tot[w]) for (w, v), c in per.most_common(10))))
    # Where word candidates that reach a subkey lie: share inside the start key (length, margin 0).
    print('== containment share of real word candidates that would take a subkey without any rule (default + SwiftKey-style)')
    for name in ('default', 'SwiftKey-style'):
        sh = sorted(i['shares'][('length', 0.0)] for _, o, i in probed[name] if 'shares' in i and i.get('cand') and i.get('v'))
        if sh:
            q = lambda p: sh[min(len(sh) - 1, int(p * len(sh)))]
            print('   %-15s n=%d  p5 %.2f  p25 %.2f  median %.2f  p75 %.2f  p95 %.2f' % (name, len(sh), q(.05), q(.25), q(.5), q(.75), q(.95)))
    # Does containment subsume the shape test? Shape-word candidates with a subkey in their sector.
    for name in ('default', 'SwiftKey-style'):
        sw_ = [i for _, o, i in probed[name] if 'shares' in i and i.get('cand') and i.get('shape_word') and i.get('v')]
        for thr in POLICY_THRESHOLDS:
            kept = sum(1 for i in sw_ if i['shares'][('length', 0.0)] > thr)
            print('   %-15s shape-word candidates with a subkey in their sector: %d; containment <= %.0f%% (margin 0) alone would leave %d as subkeys' % (name, len(sw_), thr * 100, kept))

    print('== synthetic deliberate flicks: intended subkey kept, per policy (rule on word candidates only)')
    sel = [p for p in pols if p[0].startswith('shape only') or (p[3] in (0.0, 0.1) and p[2] in (0.25, 0.3, 0.35, 0.5))]
    for fam, sub, dirs in flick_sets(g):
        runs = list(flick_runs(g, sub, dirs))
        print('-- %s (%d flicks)' % (fam, len(runs)))
        # Where flicks lie: share inside the start key (length, margin 0), candidates only.
        for (lo, hi) in FLICK_BANDS:
            sh = sorted(i['shares'][('length', 0.0)] for _, b, _, o, i in runs if b == (lo, hi) and 'shares' in i)
            cand = sum(1 for _, b, _, o, i in runs if b == (lo, hi) and i.get('cand'))
            tot = sum(1 for _, b, _, o, i in runs if b == (lo, hi))
            if sh:
                q = lambda p: sh[min(len(sh) - 1, int(p * len(sh)))]
                print('   %3d-%3d px: word candidates %4.1f%%; share inside the key p5 %.2f p25 %.2f median %.2f' % (lo, hi, 100.0 * cand / tot, q(.05), q(.25), q(.5)))
        for label, shape_on, thr, mg, by in sel:
            cells = []
            for shape_label, _, _ in FLICK_SHAPES:
                for band in FLICK_BANDS:
                    sub_runs = [(v, o, i) for s_, b, v, o, i in runs if s_ == shape_label and b == band]
                    ok = sum(1 for v, o, i in sub_runs if decide(o, i, shape_on, thr, mg, by) == ('subkey', v))
                    cells.append('%5.1f' % (100.0 * ok / len(sub_runs)))
            print('   %-56s %s' % (label, ' '.join(cells)))
        print('   (columns: %s x %s)' % ([s_ for s_, _, _ in FLICK_SHAPES], ['%d-%d' % b for b in FLICK_BANDS]))
        if fam.startswith('Backspace'):
            # scope 'all': the rule applied to non-candidates too (Backspace is never one).
            for thr in (0.4, 0.5):
                for mg in (0.0, 0.2):
                    lost = sum(1 for _, b, v, o, i in runs if 'shares' in i and i['shares'][('length', mg)] <= thr)
                    print('   scope all gestures, containment <= %.0f%%, margin %.1f: %d of %d Backspace flicks would type Backspace' % (thr * 100, mg, lost, len(runs)))


def main():
    if len(sys.argv) > 1 and sys.argv[1] == 'containment':
        containment(int(sys.argv[2]) if len(sys.argv) > 2 else 0)
        return
    if len(sys.argv) > 1 and sys.argv[1] == 'options':
        path = os.path.expanduser('~/.cache/cleverkeys-test/futo_train100k.jsonl.gz')
        raw = load(path, 0)
        g = m.Geo(1080, 160)
        rows = scaled(raw, g)
        print('== 16. fix options for straight two-letter words released in an occupied sector')
        rule_options('default layout', rows, g, m.SUB)
        rule_options('SwiftKey-style', rows, g, SWIFTKEY)
        flick_cost('default layout (corners)', g, m.SUB, ('nw', 'ne', 'sw', 'se'))
        flick_cost('SwiftKey-style (north)', g, SWIFTKEY, ('n',))
        return
    if len(sys.argv) > 1 and sys.argv[1] == 'hold':
        path = os.path.expanduser('~/.cache/cleverkeys-test/futo_train100k.jsonl.gz')
        raw = load(path, 0)
        g = m.Geo(1080, 160)
        rows = scaled(raw, g)
        print('== 15. the long-press timer under a word swipe (subkey popover on hold is on by default)')
        for timeout in (200, 400, 600, 1000):
            hold_risk(rows, g, timeout_ms=timeout)
        return
    limit = int(sys.argv[1]) if len(sys.argv) > 1 else 30000
    path = sys.argv[2] if len(sys.argv) > 2 else os.path.expanduser('~/.cache/cleverkeys-test/futo_train100k.jsonl.gz')
    raw = load(path, limit)
    g = m.Geo(1080, 160)
    rows = scaled(raw, g)

    print('== 1. defaults (1080 px wide, 27 % height: keys 108 x 160 px)')
    run('defaults', rows, g)

    print('== 2. short_gestures_enabled')
    run('short gestures OFF', rows, g, short_gestures=False)
    for mx in (50, 100, 200):
        run('short gestures OFF, max distance %d %%' % mx, rows, g, short_gestures=False, maxPct=mx)

    print('== 3. short_gesture_max_distance (short gestures on)')
    for mx in (50, 75, 100, 120, 141, 170, 200):
        run('max distance %d %%' % mx, rows, g, maxPct=mx)

    print('== 4. short_gesture_min_distance (cap = swipe_dist_px x 0.8 = %.0f px)' % (23 / 25 * g.kw * 0.8))
    for mn in (10, 28, 41, 60, 95):
        run('min distance %d %%' % mn, rows, g, minPct=mn)

    print('== 5. swipe_dist (min-distance cap follows it)')
    for sd in (5, 10, 15, 23, 35, 50):
        run('swipe_dist %d (%.0f px)' % (sd, sd / 25 * g.kw), rows, g, swipe_dist_px=sd / 25 * g.kw)

    print('== 6. swipe_min_distance (px; slider 20..100)')
    for ms in (20, 30, 72, 80, 100, 150, 300):
        run('swipe_min_distance %d px' % ms, rows, g, min_swipe=float(ms))

    print('== 7. swipe_min_key_distance (px; slider 15..80)')
    for mk in (15, 40, 60, 80):
        run('swipe_min_key_distance %d px' % mk, rows, g, min_key=float(mk))

    print('== 8. tap_duration_threshold (ms; slider 50..500)')
    for tp in (50, 150, 300, 500):
        run('tap duration %d ms' % tp, rows, g, tap_ms=tp)

    print('== 9. swipe_noise_threshold (px; slider 0.5..10)')
    for nz in (0.5, 1.26, 5.0, 10.0):
        run('noise %.2f px' % nz, rows, g, noise=nz)

    print('== 10. sensitivity presets (min distance, min key distance; dwell is fixed at 7 ms in the model)')
    run('LOW preset (80 px, 60 px)', rows, g, min_swipe=80., min_key=60.)
    run('HIGH preset (30 px, 15 px)', rows, g, min_swipe=30., min_key=15.)

    print('== 11. geometry: the writer scales the gesture with the keys')
    for label, W, rowH in (
        ('720 px wide phone, 27 % (72 x 107 px)', 720., 107.),
        ('1080 px, height 20 % (108 x 118 px)', 1080., 118.),
        ('1080 px, height 35 % (108 x 207 px)', 1080., 207.),
        ('1080 px, height 45 % (108 x 267 px)', 1080., 267.),
        ('1440 px, 27 % (144 x 213 px)', 1440., 213.),
        ('one-handed 70 % width (76 x 160 px)', 756., 160.),
        ('landscape 2340 px wide, 50 % of 1080 (234 x 137 px)', 2340., 137.),
        ('number row on, 27 % (108 x 128 px)', 1080., 128.),
    ):
        gg = m.Geo(W, rowH)
        # swipe_dist_px follows the SCREEN's short side (Config.refresh), not the key.
        screen_short = 1080. if W in (756., 2340.) else W
        run(label, scaled(raw, gg), gg, swipe_dist_px=23 / 25 * screen_short / 10)

    print('== 12. speed: the same paths played faster and slower')
    for ts in (0.35, 0.5, 1.0, 2.0, 3.0):
        run('time x %.2f' % ts, scaled(raw, g, ts), g)

    print('== 13. other shipped layouts (cardinal subkeys on letters)')
    run('SwiftKey-style (n= on every letter)', rows, g, sub=SWIFTKEY)
    run('SwiftKey-style, height 35 %', scaled(raw, m.Geo(1080, 207.)), m.Geo(1080, 207.), sub=SWIFTKEY)

    print('== 14. shape thresholds (bend, overshoot)')
    for b, o in ((0.2, 0.4), (0.3, 0.6), (0.4, 0.8), (9., 9.)):
        run('bend %.2f overshoot %.2f' % (b, o), rows, g, bend_min=b, over_min=o)
        run('  same on SwiftKey-style', rows, g, bend_min=b, over_min=o, sub=SWIFTKEY)


if __name__ == '__main__':
    main()
