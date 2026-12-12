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


# --------------------------------------------------------------------------- F2 plan (2026-12-12)
# docs/plans/2026-12-12-f2-north-subkey-plan.md. Modes: selfcheck, kotlin, f2, f2report, f2svg.
# Everything here runs the CURRENT tree (m.current(g)) through m.trace_features / m.route_fast:
# one recognizer pass per trace and geometry, then every threshold pair from the kept features.

F2_OUT = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), 'build', 'f2')
F2_SVG = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), 'docs', 'plans', 'assets', '2026-12-12-f2')
CORPUS = os.path.expanduser('~/.cache/cleverkeys-test/futo_train100k.jsonl.gz')
ROW_DIV = 3.95  # Theme.kt: row height = screen height x keyboard height % / 3.95

#: (label, screen w px, screen h px, keyboard height %, density px/dp, note)
F2_GEOMS = (
    ('1080x2340 27%', 1080., 2340., 27, 2.625, 'reference; default portrait height'),
    ('1080x2340 20%', 1080., 2340., 20, 2.625, 'height slider minimum'),
    ('1080x2340 35%', 1080., 2340., 35, 2.625, ''),
    ('1080x2340 45%', 1080., 2340., 45, 2.625, ''),
    ('1080x2340 60%', 1080., 2340., 60, 2.625, 'height slider maximum'),
    ('720x1600 27%', 720., 1600., 27, 2.0, ''),
    ('1440x3120 27%', 1440., 3120., 27, 3.5, ''),
    ('landscape 2340x1080 40%', 2340., 1080., 40, 2.625, 'default landscape height'),
)
F2_REF = F2_GEOMS[0][0]
F2_LAYOUTS = (('default', None), ('swiftkey', SWIFTKEY), ('julow', JULOW))
#: Deliberate-flick length bands in dp: the audits' 60-110 / 110-170 / 170-260 px at 420 dpi.
F2_BANDS = (('short', 60 / 2.625, 110 / 2.625), ('medium', 110 / 2.625, 170 / 2.625), ('long', 170 / 2.625, 260 / 2.625))
F2_WATCH = ('see', 'by', 'hi', 'no', 'aw', 'we', 'as', 'it', 'the', 'be', 'on', 'up')
F2_CAP = {'diag': 205., 'mean': 300., 'dir': 300.}


def f2_geo(label):
    for lab, W, H, pct, dens, _ in F2_GEOMS:
        if lab == label:
            return m.Geo(W, H * pct / 100 / ROW_DIV, dens)
    raise KeyError(label)


def f2_grid(g_ref):
    """The threshold pairs replayed: {metric: {'joint': [(min, max)], 'max': [...], 'min': [...]}}.
    'diag' joint = bottom / default / proposed / top of each current slider and the import
    envelope's 95 % minimum. 'mean' joint = the same PHYSICAL cutoffs on the reference key
    (percent x diagonal / mean size), then the diagonal slider's own numbers read as percent of
    the mean size (140, 141, 200). Fine one-dimensional sweeps tune each metric on its own."""
    k = g_ref.diag / ((g_ref.kw + g_ref.rowH) / 2)
    dmins = (10, 28, 45, 60, 95)
    dmaxs = (50, 70, 90, 100, 120, 140, 141, 170, 200)
    grid = {}
    # 'proposed': the corners of the narrowed sliders the plan discusses (Min 15-40, Max 50-141),
    # a lower Max default candidate (90) and the shipped default.
    grid['diag'] = dict(proposed=[(a, b) for a in (15, 28, 40) for b in (50, 90, 141)],
                        joint=[(a, b) for a in dmins for b in dmaxs],
                        max=[(28, b) for b in range(40, 205, 5)], min=[(a, 141) for a in range(5, 100, 5)])
    eq = lambda v: round(v * k, 1)
    grid['mean'] = dict(joint=[(eq(a), eq(b)) for a in dmins for b in dmaxs] + [(eq(28), b) for b in (140, 141, 200)] + [(a, 200) for a in (10, 28, 40, 60)],
                        max=[(eq(28), b) for b in range(60, 300, 10)], min=[(a, eq(141)) for a in range(5, 140, 5)])
    grid['dir'] = dict(joint=[(a, b) for a in (10, 28, 34, 45, 60) for b in (50, 70, 90, 100, 120, 141, 170, 200)],
                       max=[(34, b) for b in range(40, 205, 5)], min=[(a, 141) for a in range(5, 100, 5)])
    return grid


def f2_px(g, metric, pct):
    """Effective distance of `pct` under `metric` on a letter key: px (north / east for 'dir')."""
    if metric == 'dir':
        return dict(n=pct / 100 * g.rowH, e=pct / 100 * g.kw, diag=pct / 100 * g.diag)
    ref = g.diag if metric == 'diag' else (g.kw + g.rowH) / 2
    v = pct / 100 * ref
    return dict(n=v, e=v, diag=v)


def f2_load(limit=0):
    """[(word, canvas (w, h) dp, pts normalised)] for corpus words of two or more letters."""
    raw = []
    with gzip.open(CORPUS, 'rt') as fh:
        for line in fh:
            r = json.loads(line)
            w = r['word']
            if len(w) >= 2 and w.isalpha():
                raw.append((w.lower(), (round(r['w'], 1), round(r['h'], 1)), r['pts']))
            if limit and len(raw) >= limit:
                break
    return raw


def f2_split(raw):
    """The corpus has no writer or device id. The recording canvas size (501 distinct in the
    100,000 rows) is the only device-like field, so it stands in for one: canvases are ranked by
    row count and dealt alternately to 'tune' and 'eval', and no canvas is in both."""
    cnt = collections.Counter(c for _, c, _ in raw)
    side = {}
    for i, (c, _) in enumerate(sorted(cnt.items(), key=lambda kv: (-kv[1], kv[0]))):
        side[c] = 'tune' if i % 2 == 0 else 'eval'
    return side


# ---- synthetic gestures (every one of them is SYNTHETIC; no recording of a deliberate flick,
# tap or hold exists in ~/.cache/cleverkeys-test)

def gen_drift(g, k, drift_px, dur, rnd, hz=120):
    """A press on key k that drifts drift_px in a random direction over dur ms (tap or hold)."""
    l, t, r, b = g.rect(k)
    x0 = (l + r) / 2 + rnd.uniform(-.3, .3) * (r - l)
    y0 = (t + b) / 2 + rnd.uniform(-.3, .3) * (b - t)
    a = rnd.uniform(0, 2 * math.pi)
    n = max(2, int(dur / (1000 / hz)))
    # A press settles early: 80 % of the drift happens in the first third.
    out = []
    for j in range(n + 1):
        f = j / n
        s = drift_px * min(1.0, 0.8 * min(1.0, f * 3) + 0.2 * f)
        out.append((x0 + s * math.cos(a), y0 + s * math.sin(a), round(f * dur)))
    return out


def gen_word(g, letters, dur, rnd, hz=120, dwell=50):
    """A swipe through the letters' keys: each waypoint uniform in the middle 60 % of its key,
    straight legs with a bow of up to 6 %, a pause of `dwell` ms on the last key."""
    wp = []
    for c in letters:
        cx, cy = g.center(c)
        wp.append((cx + rnd.uniform(-.3, .3) * g.kw, cy + rnd.uniform(-.3, .3) * g.rowH))
    legs = [math.hypot(b[0] - a[0], b[1] - a[1]) for a, b in zip(wp, wp[1:])]
    tot = sum(legs) or 1.0
    n = max(3, int(dur / (1000 / hz)))
    bow = [rnd.uniform(-.06, .06) for _ in legs]
    out = []
    for j in range(n + 1):
        s = tot * j / n
        i = 0
        while i < len(legs) - 1 and s > legs[i]:
            s -= legs[i]
            i += 1
        f = min(1.0, s / legs[i]) if legs[i] > 0 else 1.0
        (ax, ay), (bx, by) = wp[i], wp[i + 1]
        sag = bow[i] * legs[i] * math.sin(math.pi * f)
        ux, uy = ((bx - ax) / legs[i], (by - ay) / legs[i]) if legs[i] > 0 else (0.0, 0.0)
        out.append((ax + (bx - ax) * f - sag * uy, ay + (by - ay) * f + sag * ux, round(dur * j / n)))
    ex, ey, et = out[-1]
    for j in range(1, int(dwell / (1000 / hz)) + 1):
        out.append((ex, ey, et + round(j * 1000 / hz)))
    return out


F2_TAPS = (('clean tap, drift 0-4 dp, 40-120 ms', 0, 4, 40, 120), ('rolling tap, drift 4-10 dp, 60-150 ms', 4, 10, 60, 150),
           ('sliding tap, drift 10-20 dp, 60-150 ms', 10, 20, 60, 150),
           ('still hold, drift 0-3 dp, 700-900 ms', 0, 3, 700, 900), ('drifting hold, drift 8-14 dp, 700-900 ms', 8, 14, 700, 900))
F2_SYNWORDS = ('see', 'by', 'hi', 'no', 'aw', 'we', 'as', 'it', 'on', 'up')
F2_RETURN = ('pop', 'did', 'mom', 'dad', 'eye', 'wow')
F2_FLICKS = (('swiftkey north', 'swiftkey', SWIFTKEY, ('n',)), ('swiftkey north-east (top row)', 'swiftkey', SWIFTKEY, ('ne',)),
             ('default corners', 'default', m.SUB, ('nw', 'ne', 'sw', 'se')), ('julow cardinal shortcuts', 'julow', JULOW, ('n', 's', 'e', 'w')),
             ('julow corners', 'julow', JULOW, ('nw', 'ne', 'sw', 'se')))
F2_FSHAPES = (('straight', 0.06, 0.0), ('hook 20%', 0.10, 0.20))


def f2_synthetic(g, per=30, seed=11, shares=False):
    """Features of every synthetic set on geometry g. Flick lengths are PHYSICAL (dp x density),
    not scaled with the key: a finger does not flick farther because the keyboard is taller."""
    import random
    out = dict(flicks={}, taps={}, words={}, returns=[])
    for fam, lay, sub, dirs in F2_FLICKS:
        for band, lo, hi in F2_BANDS:
            for shape, bow, hook in F2_FSHAPES:
                rnd = random.Random(seed)
                rows = []
                for k, subs in sub.items():
                    for d, v in subs.items():
                        if d not in dirs:
                            continue
                        for _ in range(per):
                            pts = gen_flick(g, k, d, rnd.uniform(lo, hi) * g.density, rnd.uniform(60, 180), rnd.gauss(0, 8), rnd.uniform(-bow, bow), hook, rnd)
                            F = m.trace_features(pts, g, shares=shares)
                            if F is not None:
                                F['want'] = v
                                F['len'] = math.hypot(pts[-1][0] - pts[0][0], pts[-1][1] - pts[0][1]) if not hook else None
                                rows.append(F)
                out['flicks'][(fam, band, shape)] = rows
    for name, lo, hi, d0, d1 in F2_TAPS:
        rnd = random.Random(seed)
        rows = []
        for row in m.ROWS:
            for k in row:
                for _ in range(per):
                    F = m.trace_features(gen_drift(g, k, rnd.uniform(lo, hi) * g.density, rnd.uniform(d0, d1), rnd), g, shares=shares)
                    if F is not None:
                        rows.append(F)
        out['taps'][name] = rows
    for w in F2_SYNWORDS:
        rnd = random.Random(seed)
        out['words'][w] = [F for F in (m.trace_features(gen_word(g, w, rnd.uniform(150, 350), rnd), g, shares=shares) for _ in range(per * 10)) if F is not None]
    rnd = random.Random(seed)
    for w in F2_RETURN:
        out['returns'] += [F for F in (m.trace_features(gen_word(g, w, rnd.uniform(250, 500), rnd), g, shares=shares) for _ in range(per * 3)) if F is not None]
    return out


def f2_cls(F, mn, mx, metric, sub, signal=None):
    """('word' | 'subkey' | 'tap' | 'hold', value). The long-press timer comes first: a finger
    that stayed inside the hold radius for the whole timeout opened the popover (or repeated)."""
    if F['hold']:
        return 'hold', None
    o, v = m.route_fast(F, mn, mx, metric, sub, signal=signal)
    return ('word' if o.startswith('WORD') else 'subkey' if o == 'SUBKEY' else 'tap'), v


def f2_eval(feats, always, syn, cfgs, metric, signal=None, detail=True):
    """Counts for every (min, max) of `cfgs` under `metric`.

    feats: [(word, side, F)] for real word swipes whose outcome can depend on the thresholds;
    always: {(side, word): n} for those that latch as words under every pair replayed."""
    res = {}
    rt_always = collections.Counter()
    for (side, w), n in always.items():
        if len(w) >= 3 and w[0] == w[-1]:
            rt_always[side] += n
    tot_always = collections.Counter()
    for (side, w), n in always.items():
        tot_always[side] += n
    for mn, mx in cfgs:
        mn_eff = min(mn, mx)  # SettingsRanges.consistentShortGestureMin
        entry = dict(min=mn, max=mx, min_eff=mn_eff, words={}, flicks={}, taps={}, synwords={}, returns={})
        for lay, sub in F2_LAYOUTS:
            c = {s: collections.Counter() for s in ('tune', 'eval')}
            per = {w: collections.Counter() for w in F2_WATCH}
            rt = collections.Counter()
            vals = collections.Counter()
            latched = collections.Counter()
            for w, side, F in feats:
                cls, v = f2_cls(F, mn_eff, mx, metric, sub, signal)
                c[side][cls] += 1
                if cls == 'word' and F['typing'] and F['maxrel'][metric] > mx:
                    latched[side] += 1
                if w in per:
                    per[w][cls] += 1
                if len(w) >= 3 and w[0] == w[-1]:
                    rt[cls] += 1
                if cls == 'subkey':
                    vals[(w, v)] += 1
            for (side, w), n in always.items():
                if w in per:
                    per[w]['word'] += n
            e = dict(per={w: [sum(per[w].values()), per[w]['word'], per[w]['subkey'], per[w]['tap'], per[w]['hold']] for w in F2_WATCH},
                     returns=[sum(rt.values()) + sum(rt_always.values()), rt['word'] + sum(rt_always.values()), rt['subkey'], rt['tap'], rt['hold']],
                     top=[[w, v, n] for (w, v), n in vals.most_common(8)])
            for s in ('tune', 'eval'):
                n = sum(c[s].values()) + tot_always[s]
                e[s] = dict(n=n, word=c[s]['word'] + tot_always[s], subkey=c[s]['subkey'], tap=c[s]['tap'], hold=c[s]['hold'],
                            latched=latched[s] + tot_always[s])
            entry['words'][lay] = e
            # synthetic sets judged on this layout
            if detail:
                entry['taps'][lay] = {}
                for name, rows in syn['taps'].items():
                    cc = collections.Counter(f2_cls(F, mn_eff, mx, metric, sub, signal)[0] for F in rows)
                    entry['taps'][lay][name] = [len(rows), cc['tap'], cc['subkey'], cc['word'], cc['hold']]
                entry['synwords'][lay] = {}
                for w, rows in syn['words'].items():
                    cc = collections.Counter(f2_cls(F, mn_eff, mx, metric, sub, signal)[0] for F in rows)
                    entry['synwords'][lay][w] = [len(rows), cc['word'], cc['subkey'], cc['tap'], cc['hold']]
                cc = collections.Counter(f2_cls(F, mn_eff, mx, metric, sub, signal)[0] for F in syn['returns'])
                entry['returns'][lay] = [len(syn['returns']), cc['word'], cc['subkey'], cc['tap'], cc['hold']]
        for (fam, band, shape), rows in syn['flicks'].items():
            sub = dict(F2_LAYOUTS)[[f[1] for f in F2_FLICKS if f[0] == fam][0]] or m.SUB
            cc = collections.Counter()
            for F in rows:
                cls, v = f2_cls(F, mn_eff, mx, metric, sub, signal)
                cc['ok' if (cls == 'subkey' and v == F['want']) else 'wrong' if cls == 'subkey' else cls] += 1
            entry['flicks']['%s|%s|%s' % (fam, band, shape)] = [len(rows), cc['ok'], cc['wrong'], cc['word'], cc['tap'], cc['hold']]
        res['%s/%s' % (mn, mx)] = entry
    return res


def f2_features(raw, side, geo_of, shares=False):
    """(feats, always, n_nonletter): one recognizer pass per trace on its geometry."""
    feats = []
    always = collections.Counter()
    skipped = 0
    for w, canvas, pts in raw:
        g = geo_of(canvas)
        F = m.trace_features([(p[0] * g.W, p[1] * g.H, p[2]) for p in pts], g, shares=shares)
        if F is None:
            skipped += 1
            continue
        if F['typing'] and not F['hold'] and all(F['maxrel'][k] > F2_CAP[k] for k in m.METRICS):
            always[(side[canvas], w)] += 1
        else:
            feats.append((w, side[canvas], F))
    return feats, always, skipped


#: Candidate recognition signals for the one F2 decision (a straight word candidate about to
#: take the subkey of its release sector): name -> F -> True when it should be a word.
F2_SIGNALS = collections.OrderedDict((
    ('none (shipped)', None),
    ('C: release > 11.25 deg off the sector axis', lambda F: F['offaxis'] > 11.25),
    ('C8: release > 8 deg off axis', lambda F: F['offaxis'] > 8.0),
    ('C15: release > 15 deg off axis', lambda F: F['offaxis'] > 15.0),
    ('B: release in the middle 60 % box of another letter', lambda F: F['core']),
    ('B or C', lambda F: F['core'] or F['offaxis'] > 11.25),
    ('B and C', lambda F: F['core'] and F['offaxis'] > 11.25),
    ('containment: <= 50 % of the path inside the start key', lambda F: F.get('share0', 1.0) <= 0.5),
    ('slow lift: < 300 px/s over the last 40 ms', lambda F: F['vend'] < 300.0),
    ('slow lift: < 600 px/s over the last 40 ms', lambda F: F['vend'] < 600.0),
))


def f2_run(label, limit=0):
    """The benchmark on one geometry ('native' = every trace on its own recording aspect).
    Writes build/f2/<label>.json."""
    import time
    t0 = time.time()
    raw = f2_load(limit)
    side = f2_split(raw)
    native = label == 'native'
    g_ref = f2_geo(F2_REF)
    if native:
        cache = {}

        def geo_of(canvas):
            if canvas not in cache:
                cache[canvas] = m.Geo(canvas[0] * 2.625, canvas[1] / 3 * 2.625, 2.625)
            return cache[canvas]
        # Synthetic sets on the corpus's most common canvas (406.2 x 170.4 dp).
        g = geo_of((406.2, 170.4))
    else:
        g = f2_geo(label)
        geo_of = lambda canvas: g
    is_ref = label == F2_REF
    feats, always, skipped = f2_features(raw, side, geo_of, shares=is_ref)
    syn = f2_synthetic(g, shares=is_ref)
    print('%s: %d words (%d not on a letter), %d threshold-dependent, features in %.0f s' % (
        label, len(raw) - skipped, skipped, len(feats), time.time() - t0), flush=True)
    grid = f2_grid(g_ref)
    out = dict(label=label, key=[g.kw, g.rowH], density=g.density, diag=g.diag, mean=(g.kw + g.rowH) / 2, n=len(raw) - skipped,
               split={s: sum(1 for _, c, _ in raw if side[c] == s) for s in ('tune', 'eval')},
               canvases={s: sum(1 for c in side.values() if c == s) for s in ('tune', 'eval')}, metrics={})
    for metric in m.METRICS:
        mm = {}
        for kind in ('joint', 'max', 'min', 'proposed'):
            if kind not in grid[metric] or (kind == 'proposed' and not is_ref):
                continue
            # The minimum does not move word outcomes (section 7 of the robustness audit), so its
            # fine sweep runs where the synthetic taps are judged in detail: the reference only.
            if kind == 'min' and not is_ref:
                continue
            mm[kind] = f2_eval(feats, always, syn, grid[metric][kind], metric, detail=(kind == 'joint' or is_ref or native))
            print('  %s %s: %d pairs, %.0f s' % (metric, kind, len(grid[metric][kind]), time.time() - t0), flush=True)
        out['metrics'][metric] = mm
    if is_ref or native:
        # Candidate signals at the default thresholds and at the top of the Max slider.
        sig = {}
        for name, fn in F2_SIGNALS.items():
            sig[name] = f2_eval(feats, always, syn, [(28, 141), (28, 200), (28, 100)], 'diag', signal=fn)
        out['signals'] = sig
    if is_ref:
        out['examples'] = f2_examples(raw, g)
        out['separation'] = f2_separation(feats, syn)
    os.makedirs(F2_OUT, exist_ok=True)
    fn = os.path.join(F2_OUT, label.replace(' ', '_').replace('%', 'pct') + '.json')
    with open(fn, 'w') as fh:
        json.dump(out, fh)
    print('wrote %s in %.0f s' % (fn, time.time() - t0), flush=True)


def f2_separation(feats, syn):
    """What a recording would have to beat: for the gestures at the F2 decision point (straight
    word candidates released between min and max in the North sector, default thresholds), the
    measures a signal could use. Real words on the SwiftKey-style table against synthetic
    SwiftKey-style north flicks."""
    rows = dict(words=[], flicks=[])
    for w, _, F in feats:
        if F['hold'] or F['dist'] == 0:
            continue
        o, v = m.route_fast(F, 28, 141, 'diag', SWIFTKEY)
        if o == 'SUBKEY' and F['promo'] and F['dir'] == 'n':
            rows['words'].append([w, round(F['dist'], 1), round(F['offaxis'], 1), round(F['dur']), round(F['vend']), round(F.get('share0', -1), 3), int(F['core']), round(F['dx'], 1), round(F['dy'], 1)])
    for (fam, band, shape), fl in syn['flicks'].items():
        if fam != 'swiftkey north' or shape != 'straight':
            continue
        for F in fl:
            o, v = m.route_fast(F, 28, 141, 'diag', SWIFTKEY)
            rows['flicks'].append([band, round(F['dist'], 1), round(F['offaxis'], 1), round(F['dur']), round(F['vend']), round(F.get('share0', -1), 3), int(F['core']), int(F['promo']), o, round(F['dx'], 1), round(F['dy'], 1)])
    return rows


def f2_examples(raw, g):
    """Captured traces for the figures (reference geometry, px): every real "see", "by" and "no"
    with its outcome on the SwiftKey-style table at the default thresholds, and for each slider
    position the real word swipe with the smallest farthest-from-start distance that is still
    committed as a word on the default layout."""
    ex = dict(words={}, shortest={})
    keep = {'see': 60, 'by': 60, 'no': 40, 'hi': 5, 'we': 30}
    pool = []
    for w, canvas, pts in raw:
        px = [(p[0] * g.W, p[1] * g.H, p[2]) for p in pts]
        F = m.trace_features(px, g)
        if F is None:
            continue
        if w in keep and len(ex['words'].setdefault(w, [])) < keep[w]:
            cls, v = f2_cls(F, 28, 141, 'diag', SWIFTKEY)
            ex['words'][w].append(dict(cls=cls, val=v, pts=[[round(x, 1), round(y, 1), t] for x, y, t in px]))
        if F['maxdisp'] < 1.2 * g.diag:
            pool.append((F['maxdisp'], w, F, px))
    pool.sort(key=lambda r: r[0])
    k = g.diag / ((g.kw + g.rowH) / 2)
    for metric, pairs in (('diag', ((10, 50), (28, 141), (60, 200), (60, 50), (10, 200))),
                          ('mean', ((round(10 * k, 1), round(50 * k, 1)), (round(28 * k, 1), round(141 * k, 1)), (round(60 * k, 1), round(200 * k, 1)), (10, 50), (28, 141), (60, 200)))):
        for mn, mx in pairs:
            for lay, sub in F2_LAYOUTS:
                for md, w, F, px in pool:
                    if f2_cls(F, min(mn, mx), mx, metric, sub)[0] == 'word':
                        o, _ = m.route_fast(F, min(mn, mx), mx, metric, sub)
                        ex['shortest']['%s|%s/%s|%s' % (metric, mn, mx, lay)] = dict(word=w, far=round(md, 1), chord=round(F['dist'], 1), route=o,
                                                                                 pts=[[round(x, 1), round(y, 1), t] for x, y, t in px])
                        break
    return ex


def f2_selfcheck(rows_n=4000):
    """route_fast(trace_features(t)) must equal route(t, **current(g)) for every threshold pair,
    metric and layout: on the first rows_n corpus words (three geometries) and every synthetic
    set (one geometry)."""
    import random
    raw = f2_load(rows_n)
    bad = n = 0
    pairs = {'diag': [(10, 50), (28, 141), (60, 200), (45, 90), (28, 70), (60, 50), (95, 141)], 'mean': [(14.4, 72), (40.3, 203.1), (86.4, 288.1), (28, 141), (28, 200)],
             'dir': [(10, 50), (28, 141), (34, 100), (60, 200)]}
    for label in (F2_REF, '1080x2340 45%', 'landscape 2340x1080 40%'):
        g = f2_geo(label)
        kw_cur = m.current(g)
        traces = [[(p[0] * g.W, p[1] * g.H, p[2]) for p in pts] for _, _, pts in raw]
        if label == F2_REF:
            rnd = random.Random(5)
            for fam, lay, sub, dirs in F2_FLICKS:
                for k, subs in sub.items():
                    for d in subs:
                        if d in dirs:
                            for hook in (0.0, 0.2, 0.33):
                                traces.append(gen_flick(g, k, d, rnd.uniform(20, 99) * g.density, rnd.uniform(60, 180), rnd.gauss(0, 8), rnd.uniform(-.15, .15), hook, rnd))
            for k in 'qsdvnm':
                for _ in range(40):
                    traces.append(gen_drift(g, k, rnd.uniform(0, 20) * g.density, rnd.uniform(40, 300), rnd))
            for w in F2_SYNWORDS + F2_RETURN:
                for _ in range(40):
                    traces.append(gen_word(g, w, rnd.uniform(150, 500), rnd))
        for pts in traces:
            F = m.trace_features(pts, g)
            for metric, pp in pairs.items():
                for mn, mx in pp:
                    for lay, sub in F2_LAYOUTS:
                        o, i = m.route(pts, g, **kw_cur, minPct=mn, maxPct=mx, metric=metric, sub=sub)
                        if F is None:
                            ok = o == 'NONLETTER'
                        else:
                            fo, fv = m.route_fast(F, mn, mx, metric, sub)
                            ok = fo == o and (o != 'SUBKEY' or fv == i['val'])
                        n += 1
                        if not ok:
                            bad += 1
                            if bad <= 5:
                                print('MISMATCH', label, metric, mn, mx, lay, o, i.get('val'), F and m.route_fast(F, mn, mx, metric, sub))
        print('%s: %d traces checked' % (label, len(traces)), flush=True)
    print('selfcheck: %d comparisons, %d mismatches' % (n, bad))
    return bad == 0


def f2_kotlin(tsv=None):
    """The model of the CURRENT tree against the real code: build/shortswipe/kotlin_outcomes.tsv
    is written by ShortWordSubkeyRouteTest.realTraces_wordsRarelyEndAsASubkey (the real Pointers
    on the first 15,000 corpus rows, default layout, 108 x 159.95 px keys)."""
    tsv = tsv or os.path.join(os.path.dirname(F2_OUT), 'shortswipe', 'kotlin_outcomes.tsv')
    g = m.Geo(1080., 2340. * 0.27 / ROW_DIV)
    kt = [l.rstrip('\n').split('\t') for l in open(tsv)]
    same = n = 0
    diff = collections.Counter()
    with gzip.open(CORPUS, 'rt') as fh:
        for line, row in zip(fh, kt):
            r = json.loads(line)
            pts = [(p[0] * g.W, p[1] * g.H, p[2]) for p in r['pts']]
            o, i = m.route(pts, g, **m.current(g))
            mine = 'Word' if o.startswith('WORD') else 'Subkey' if o == 'SUBKEY' else 'Tap' if o == 'TAP' else o
            mv = i.get('val', '') if o == 'SUBKEY' else ''
            n += 1
            if mine == row[2] and (mine != 'Subkey' or mv == row[3] or (mv, row[3]) in (('esc', 'Escape'),)):
                same += 1
            else:
                diff[(mine, mv, row[2], row[3])] += 1
    print('model (current tree) vs real code: %d of %d rows identical' % (same, n))
    for (a, av, b, bv), c in diff.most_common(12):
        print('   model %s %s / real %s %s: %d' % (a, av, b, bv, c))


# ---- report: markdown tables from build/f2/*.json

def f2_read(label):
    with open(os.path.join(F2_OUT, label.replace(' ', '_').replace('%', 'pct') + '.json')) as fh:
        return json.load(fh)


def _both(e, lay, field):
    return e['words'][lay]['tune'][field] + e['words'][lay]['eval'][field]


def _pct(a, b, digits=1):
    return ('%.' + str(digits) + 'f %%') % (100.0 * a / b) if b else 'n/a'


def _kept(e, fam, band, shape='straight'):
    n, ok, wrong, word, tap, hold = e['flicks']['%s|%s|%s' % (fam, band, shape)]
    return n, ok, wrong, word, tap


def f2_key(mn, mx):
    return '%s/%s' % (mn, mx)


def f2_word_row(e, n):
    """Cells: default subkey, default tap, swiftkey subkey, see, by, no, julow subkey, latched."""
    per = e['words']['swiftkey']['per']
    return [str(_both(e, 'default', 'subkey')), str(_both(e, 'default', 'tap')), str(_both(e, 'swiftkey', 'subkey')),
            '%d / %d' % (per['see'][2], per['see'][0]), '%d / %d' % (per['by'][2], per['by'][0]), '%d / %d' % (per['no'][2], per['no'][0]),
            str(_both(e, 'julow', 'subkey')), _pct(_both(e, 'default', 'latched'), n)]


def f2_flick_row(e):
    """Cells: SwiftKey north kept short/medium/long, where the lost ones went (long band), default corners."""
    cells = []
    for fam in ('swiftkey north', 'default corners'):
        ks = []
        for band, _, _ in F2_BANDS:
            n, ok, wrong, word, tap = _kept(e, fam, band)
            ks.append('%.1f' % (100.0 * ok / n))
        cells.append(' / '.join(ks))
        n, ok, wrong, word, tap = _kept(e, fam, 'long')
        cells.append('%.1f / %.1f / %.1f' % (100.0 * word / n, 100.0 * tap / n, 100.0 * wrong / n))
    return cells


def f2_tap_row(e, lay='swiftkey'):
    cells = []
    for name, *_ in F2_TAPS:
        n, tap, subkey, word, hold = e['taps'][lay][name]
        cells.append('%.1f / %.1f / %.1f' % (100.0 * subkey / n, 100.0 * word / n, 100.0 * hold / n))
    return cells


def f2_table(header, rows):
    print('| ' + ' | '.join(header) + ' |')
    print('|' + '---|' * len(header))
    for r in rows:
        print('| ' + ' | '.join(str(c) for c in r) + ' |')
    print()


def f2_report():
    ref = f2_read(F2_REF)
    g = f2_geo(F2_REF)
    n = ref['n']
    k = g.diag / ((g.kw + g.rowH) / 2)
    print('# F2 benchmark tables (generated)\n')
    print('Generated by `python3 scripts/swipe_settings_sweep.py f2report` from `build/f2/*.json` (written by `... f2 all`).')
    print('Plan and reading guide: `docs/plans/2026-12-12-f2-north-subkey-plan.md`. Real = 98,695 FUTO word swipes; SYN = synthetic.\n')
    print('## R0. corpus and split\n')
    print('reference %s: key %.1f x %.1f px, diagonal %.1f, mean size %.1f, diag/mean %.4f; %d real word swipes; split %s rows over %s canvases\n' % (
        F2_REF, g.kw, g.rowH, g.diag, (g.kw + g.rowH) / 2, k, n, ref['split'], ref['canvases']))

    print('## R1. effective distances (letter key), every geometry\n')
    rows = []
    for lab, W, H, pct, dens, note in F2_GEOMS:
        gg = f2_geo(lab)
        mean = (gg.kw + gg.rowH) / 2
        for name, metric, pc in (('diag 10 %', 'diag', 10), ('diag 28 %', 'diag', 28), ('diag 60 %', 'diag', 60), ('diag 50 %', 'diag', 50), ('diag 141 %', 'diag', 141), ('diag 200 %', 'diag', 200),
                                 ('mean %.1f %% (= diag 28 on ref)' % (28 * k), 'mean', 28 * k), ('mean %.1f %% (= diag 141 on ref)' % (141 * k), 'mean', 141 * k),
                                 ('mean %.1f %% (= diag 200 on ref)' % (200 * k), 'mean', 200 * k), ('mean 141 %', 'mean', 141), ('mean 200 %', 'mean', 200)):
            px = f2_px(gg, metric, pc)['n']
            rows.append([lab, '%.0f x %.0f' % (gg.kw, gg.rowH), '%.2f' % (gg.diag / mean), name, '%.0f' % px, '%.1f' % (px / gg.density), '%.2f' % (px / gg.kw), '%.2f' % (px / gg.rowH)])
    f2_table(['geometry', 'key w x h px', 'diag / mean', 'setting', 'px', 'dp', 'x key width', 'x key height'], rows)

    for metric, title in (('diag', 'current metric: % of the key diagonal'), ('mean', 'mean key size (w+h)/2'), ('dir', 'directional extent (exploratory)')):
        J = ref['metrics'][metric]['joint']
        print('## R2-%s. joint min x max on the reference geometry, %s: real word swipes (%d)\n' % (metric, title, n))
        rows = []
        for key, e in J.items():
            px0 = f2_px(g, metric, e['min_eff'])
            px1 = f2_px(g, metric, e['max'])
            dist = ('%.0f-%.0f px N, %.0f-%.0f px E' % (px0['n'], px1['n'], px0['e'], px1['e'])) if metric == 'dir' else '%.0f-%.0f px' % (px0['n'], px1['n'])
            rows.append([e['min'] if e['min'] == e['min_eff'] else '%s (eff. %s)' % (e['min'], e['min_eff']), e['max'], dist,
                         '%.2f-%.2f' % (px0['e'] / g.kw, px1['e'] / g.kw), '%.2f-%.2f' % (px0['n'] / g.rowH, px1['n'] / g.rowH)] + f2_word_row(e, n))
        f2_table(['min %', 'max %', 'window', 'x key width', 'x key height', 'default: subkey', 'default: first letter', 'SwiftKey: subkey', 'see', 'by', 'no', 'julow: subkey', 'latched mid-move'], rows)
        print('## R3-%s. the same pairs: SYNTHETIC deliberate flicks, taps and holds\n' % metric)
        rows = []
        for key, e in J.items():
            rows.append([e['min'], e['max']] + f2_flick_row(e) + f2_tap_row(e))
        f2_table(['min %', 'max %', 'SwiftKey north kept % (short / medium / long)', 'long ones lost as word / first letter / other subkey %',
                  'default corners kept %', 'long corners lost as word / letter / other %'] + ['%s: subkey / word / hold %%' % t[0] for t in F2_TAPS], rows)

    print('## R4. synthetic two-letter words and return trips per layout (reference, diag)\n')
    rows = []
    for key in ('10/50', '28/141', '60/200', '28/100', '28/70', '28/200'):
        e = ref['metrics']['diag']['joint'][key]
        for lay, _ in F2_LAYOUTS:
            sw = e['synwords'][lay]
            rows.append([key, lay] + ['%d' % sw[w][2] for w in ('see', 'by', 'hi', 'no', 'aw', 'we', 'as', 'it')] + ['%d / %d' % (e['returns'][lay][1], e['returns'][lay][0])])
    f2_table(['min/max', 'layout'] + ['%s -> subkey (of 300)' % w for w in ('see', 'by', 'hi', 'no', 'aw', 'we', 'as', 'it')] + ['return trips kept as words'], rows)

    print('## R5. real words by layout at the slider ends (reference, diag)\n')
    rows = []
    for key in ('10/50', '28/141', '60/200', '10/200', '60/50'):
        e = ref['metrics']['diag']['joint'][key]
        for lay, _ in F2_LAYOUTS:
            w = e['words'][lay]
            rows.append([key, lay, _both(e, lay, 'word'), _both(e, lay, 'subkey'), _both(e, lay, 'tap'), _both(e, lay, 'hold'),
                         '%d / %d' % (w['returns'][1], w['returns'][0]), ', '.join('%s>%s x%d' % (a, b.strip() or b, c) for a, b, c in w['top'][:6])])
    f2_table(['min/max', 'layout', 'word', 'subkey', 'first letter', 'hold', 'real return-trip words kept', 'most frequent subkey outcomes'], rows)

    print('## R6. geometry breakout at the same SETTING (diag 28/141, mean %.1f/%.1f, dir 34/170)\n' % (28 * k, 141 * k))
    rows = []
    labels = [lab for lab, *_ in F2_GEOMS] + ['native']
    for lab in labels:
        try:
            d = f2_read(lab)
        except FileNotFoundError:
            continue
        for metric, key in (('diag', '28/141'), ('mean', f2_key(round(28 * k, 1), round(141 * k, 1))), ('dir', '34/170')):
            e = d['metrics'][metric]['joint'][key]
            gg = m.Geo(d['key'][0] * 10, d['key'][1], d['density'])
            px = f2_px(gg, metric, e['max'])
            fl = []
            for fam in ('swiftkey north', 'default corners'):
                fl.append(' / '.join('%.1f' % (100.0 * _kept(e, fam, b)[1] / _kept(e, fam, b)[0]) for b, _, _ in F2_BANDS))
            per = e['words']['swiftkey']['per']
            rows.append([lab, '%.0f x %.0f' % tuple(d['key']), metric, '%.0f N / %.0f E' % (px['n'], px['e']), '%.2f' % (px['n'] / gg.rowH), '%.2f' % (px['e'] / gg.kw),
                         _both(e, 'default', 'subkey'), _both(e, 'default', 'tap'), _both(e, 'swiftkey', 'subkey'), '%d / %d' % (per['see'][2], per['see'][0]),
                         '%d / %d' % (per['by'][2], per['by'][0]), _both(e, 'julow', 'subkey'), _pct(_both(e, 'default', 'latched'), d['n'])] + fl)
    f2_table(['geometry', 'key px', 'metric', 'max px', 'max x key height', 'max x key width', 'default: subkey', 'default: first letter', 'SwiftKey: subkey', 'see', 'by',
              'julow: subkey', 'latched', 'SYN SwiftKey north kept % s/m/l', 'SYN default corners kept % s/m/l'], rows)

    print('## R6b. geometry breakout at three Max values (diag, min 28): bottom of a narrowed range, default, slider top\n')
    rows = []
    for lab in labels:
        try:
            d = f2_read(lab)
        except FileNotFoundError:
            continue
        gg = m.Geo(d['key'][0] * 10, d['key'][1], d['density'])
        for key in ('28/50', '28/90', '28/141', '28/200'):
            e = d['metrics']['diag']['joint'][key]
            px = f2_px(gg, 'diag', e['max'])['n']
            per = e['words']['swiftkey']['per']
            fl = []
            for fam in ('swiftkey north', 'default corners'):
                fl.append(' / '.join('%.1f' % (100.0 * _kept(e, fam, b)[1] / _kept(e, fam, b)[0]) for b, _, _ in F2_BANDS))
            lost = _kept(e, 'swiftkey north', 'long')
            rows.append([lab, key, '%.0f px = %.0f dp' % (px, px / gg.density), '%.2f' % (px / gg.rowH), _both(e, 'default', 'subkey'), _both(e, 'default', 'tap'), _both(e, 'default', 'hold'),
                         _both(e, 'swiftkey', 'subkey'), '%d / %d' % (per['see'][2], per['see'][0]), '%d / %d' % (per['by'][2], per['by'][0]), '%d / %d' % (per['no'][2], per['no'][0]),
                         _both(e, 'julow', 'subkey')] + fl + ['%.1f / %.1f / %.1f' % (100.0 * lost[3] / lost[0], 100.0 * lost[4] / lost[0], 100.0 * lost[2] / lost[0])])
    f2_table(['geometry', 'min/max', 'max', 'max x key height', 'default: subkey', 'default: first letter', 'hold', 'SwiftKey: subkey', 'see', 'by', 'no', 'julow: subkey',
              'SYN SwiftKey north kept % s/m/l', 'SYN default corners kept % s/m/l', 'SYN long north flicks lost as word / letter / other subkey %'], rows)

    print('## R7. tuned on the tune canvases, reported on the held-out canvases\n')
    print('Objective: fewest SwiftKey-style word errors (subkey + first letter + hold) on the TUNE rows, among Max values that keep')
    print('synthetic SwiftKey-style north flicks (straight) of the stated bands within 2 points of the shipped setting.\n')
    rows = []
    for lab in (F2_REF, 'native'):
        try:
            d = f2_read(lab)
        except FileNotFoundError:
            continue
        base = d['metrics']['diag']['joint']['28/141']
        gg = m.Geo(d['key'][0] * 10, d['key'][1], d['density'])
        for hyp, bands in (('short only (<= 42 dp)', ('short',)), ('short + medium (<= 65 dp)', ('short', 'medium')), ('all three (<= 99 dp)', ('short', 'medium', 'long'))):
            for metric in m.METRICS:
                best = None
                for key, e in d['metrics'][metric]['max'].items():
                    if 'swiftkey north|short|straight' not in e['flicks']:
                        continue
                    ok = all(_kept(e, 'swiftkey north', b)[1] / _kept(e, 'swiftkey north', b)[0] >= _kept(base, 'swiftkey north', b)[1] / _kept(base, 'swiftkey north', b)[0] - 0.02 for b in bands)
                    if not ok:
                        continue
                    t = e['words']['swiftkey']['tune']
                    err = (t['subkey'] + t['tap'] + t['hold']) / t['n']
                    if best is None or err < best[0] - 1e-12:
                        best = (err, key, e)
                if best is None:
                    rows.append([lab, hyp, metric, 'none', '', '', '', '', '', ''])
                    continue
                err, key, e = best
                ev = e['words']['swiftkey']['eval']
                tu = e['words']['swiftkey']['tune']
                px = f2_px(gg, metric, e['max'])
                per = e['words']['swiftkey']['per']
                rows.append([lab, hyp, metric, key, '%.0f N / %.0f E' % (px['n'], px['e']), '%d of %d (%.3f %%)' % (tu['subkey'] + tu['tap'] + tu['hold'], tu['n'], 100 * err),
                             '%d of %d (%.3f %%)' % (ev['subkey'] + ev['tap'] + ev['hold'], ev['n'], 100.0 * (ev['subkey'] + ev['tap'] + ev['hold']) / ev['n']),
                             '%d / %d' % (per['see'][2], per['see'][0]), '%d / %d' % (per['by'][2], per['by'][0]),
                             ' / '.join('%.1f' % (100.0 * _kept(e, 'swiftkey north', b)[1] / _kept(e, 'swiftkey north', b)[0]) for b, _, _ in F2_BANDS)])
        tb = base['words']['swiftkey']
        rows.append([lab, 'shipped', 'diag', '28/141', '', '%d of %d' % (tb['tune']['subkey'] + tb['tune']['tap'] + tb['tune']['hold'], tb['tune']['n']),
                     '%d of %d' % (tb['eval']['subkey'] + tb['eval']['tap'] + tb['eval']['hold'], tb['eval']['n']), '%d / %d' % (tb['per']['see'][2], tb['per']['see'][0]),
                     '%d / %d' % (tb['per']['by'][2], tb['per']['by'][0]), ' / '.join('%.1f' % (100.0 * _kept(base, 'swiftkey north', b)[1] / _kept(base, 'swiftkey north', b)[0]) for b, _, _ in F2_BANDS)])
    f2_table(['replay', 'flick lengths assumed real', 'metric', 'chosen min/max', 'max px', 'TUNE word errors', 'HELD-OUT word errors', 'see (all rows)', 'by (all rows)', 'SYN north flicks kept % s/m/l'], rows)

    print('## R8. candidate recognition signals (reference, diag; rule applied to straight word candidates only)\n')
    rows = []
    for name, sg in ref['signals'].items():
        for key in ('28/141', '28/200', '28/100'):
            e = sg[key]
            per = e['words']['swiftkey']['per']
            cells = [name, key, _both(e, 'default', 'subkey'), _both(e, 'swiftkey', 'subkey'), '%d / %d' % (per['see'][2], per['see'][0]), '%d / %d' % (per['by'][2], per['by'][0]),
                     _both(e, 'julow', 'subkey')]
            for fam in ('swiftkey north', 'swiftkey north-east (top row)', 'default corners', 'julow cardinal shortcuts'):
                cells.append(' / '.join('%.1f' % (100.0 * _kept(e, fam, b)[1] / _kept(e, fam, b)[0]) for b, _, _ in F2_BANDS))
            cells.append(' / '.join('%.1f' % (100.0 * _kept(e, 'swiftkey north', b, 'hook 20%')[1] / _kept(e, 'swiftkey north', b, 'hook 20%')[0]) for b, _, _ in F2_BANDS))
            sw = e['synwords']['swiftkey']
            cells.append(' / '.join(str(sw[w][2]) for w in ('see', 'by', 'aw')))
            rows.append(cells)
    f2_table(['signal', 'min/max', 'default: subkey', 'SwiftKey: subkey', 'see', 'by', 'julow: subkey', 'SYN SwiftKey north kept % s/m/l', 'SYN SwiftKey NE kept %',
              'SYN default corners kept %', 'SYN julow cardinal kept %', 'SYN north, 20 % hook, kept %', 'SYN see / by / aw -> subkey (of 300)'], rows)

    print('## R9. what separates them at the decision point (reference, default thresholds, North sector, SwiftKey-style)\n')
    sep = ref['separation']
    q = lambda xs, p: sorted(xs)[min(len(xs) - 1, int(p * len(xs)))] if xs else float('nan')
    rows = []
    groups = [('REAL word candidates about to type a north subkey', sep['words'], 1, 2, 3, 4, 5, 6)]
    for band, _, _ in F2_BANDS:
        fl = [r for r in sep['flicks'] if r[0] == band]
        groups.append(('SYNTHETIC north flicks, %s, all' % band, fl, 1, 2, 3, 4, 5, 6))
        groups.append(('SYNTHETIC north flicks, %s, word candidates only' % band, [r for r in fl if r[7]], 1, 2, 3, 4, 5, 6))
    for name, rs, ci, oi, di, vi, si, bi in groups:
        if not rs:
            continue
        rows.append([name, len(rs)] + ['%.0f / %.0f / %.0f' % (q([r[ci] for r in rs], .1), q([r[ci] for r in rs], .5), q([r[ci] for r in rs], .9)),
                                       '%.2f / %.2f / %.2f' % tuple(q([r[ci] / g.rowH for r in rs], p) for p in (.1, .5, .9)),
                                       '%.1f / %.1f / %.1f' % tuple(q([r[oi] for r in rs], p) for p in (.1, .5, .9)),
                                       '%.0f / %.0f / %.0f' % tuple(q([r[di] for r in rs], p) for p in (.1, .5, .9)),
                                       '%.0f / %.0f / %.0f' % tuple(q([r[vi] for r in rs], p) for p in (.1, .5, .9)),
                                       '%.2f / %.2f / %.2f' % tuple(q([r[si] for r in rs], p) for p in (.1, .5, .9)),
                                       _pct(sum(r[bi] for r in rs), len(rs))])
    f2_table(['group', 'n', 'chord px p10 / p50 / p90', 'chord in key heights', 'degrees off North', 'duration ms', 'lift speed px/s (last 40 ms)', 'path share inside start key', 'release in another key\'s middle box'], rows)
    words = collections.Counter(r[0] for r in sep['words'])
    print('words in the first group: ' + ', '.join('%s x%d' % wc for wc in words.most_common(20)) + '\n')

    print('## R12. the corners of the narrowed sliders discussed in the plan (reference, diag)\n')
    rows = []
    for key, e in ref['metrics']['diag'].get('proposed', {}).items():
        px0, px1 = f2_px(g, 'diag', e['min'])['n'], f2_px(g, 'diag', e['max'])['n']
        per = e['words']['swiftkey']['per']
        cells = [key, '%.0f-%.0f px = %.0f-%.0f dp' % (px0, px1, px0 / g.density, px1 / g.density), '%.2f-%.2f' % (px0 / g.kw, px1 / g.kw), '%.2f-%.2f' % (px0 / g.rowH, px1 / g.rowH),
                 _both(e, 'default', 'subkey'), _both(e, 'default', 'tap'), _both(e, 'swiftkey', 'subkey'), '%d / %d' % (per['see'][2], per['see'][0]), '%d / %d' % (per['by'][2], per['by'][0]),
                 _both(e, 'julow', 'subkey')]
        for fam in ('swiftkey north', 'default corners'):
            cells.append(' / '.join('%.1f' % (100.0 * _kept(e, fam, b)[1] / _kept(e, fam, b)[0]) for b, _, _ in F2_BANDS))
        for name in (F2_TAPS[1][0], F2_TAPS[2][0], F2_TAPS[4][0]):
            cells.append(' / '.join('%.1f' % (100.0 * e['taps'][lay][name][2] / e['taps'][lay][name][0]) for lay in ('default', 'swiftkey')))
        rows.append(cells)
    f2_table(['min/max', 'window', 'x key width', 'x key height', 'default: subkey', 'default: first letter', 'SwiftKey: subkey', 'see', 'by', 'julow: subkey',
              'SYN SwiftKey north kept % s/m/l', 'SYN default corners kept % s/m/l', 'SYN rolling tap -> subkey %, default / SwiftKey', 'SYN sliding tap -> subkey %', 'SYN drifting hold -> subkey %'], rows)

    print('## R10. fine Max sweep on the reference geometry (curves: f2-max-curves.svg)\n')
    for metric in m.METRICS:
        rows = []
        for key, e in ref['metrics'][metric]['max'].items():
            px = f2_px(g, metric, e['max'])
            per = e['words']['swiftkey']['per']
            rows.append([e['max'], '%.0f' % px['n'], '%.2f' % (px['n'] / g.rowH), _both(e, 'swiftkey', 'subkey'), per['see'][2], per['by'][2], per['no'][2], _both(e, 'default', 'subkey'),
                         _both(e, 'default', 'tap'), _both(e, 'julow', 'subkey')] +
                        ['%.1f' % (100.0 * _kept(e, 'swiftkey north', b)[1] / _kept(e, 'swiftkey north', b)[0]) for b, _, _ in F2_BANDS] +
                        ['%.1f' % (100.0 * _kept(e, 'default corners', b)[1] / _kept(e, 'default corners', b)[0]) for b, _, _ in F2_BANDS])
        print('metric %s (min %s)\n' % (metric, list(ref['metrics'][metric]['max'].values())[0]['min']))
        f2_table(['max %', 'px (north)', 'x key height', 'SwiftKey: subkey', 'see /43', 'by /828', 'no /131', 'default: subkey', 'default: first letter', 'julow: subkey',
                  'SYN north short', 'medium', 'long', 'SYN corners short', 'medium', 'long'], rows)

    print('## R11. fine Min sweep on the reference geometry, diag (curves: f2-min-curves.svg)\n')
    rows = []
    for key, e in ref['metrics']['diag']['min'].items():
        px = f2_px(g, 'diag', e['min'])['n']
        cells = [e['min'], '%.0f' % px, '%.1f' % (px / g.density), _both(e, 'default', 'tap'), _both(e, 'swiftkey', 'subkey')]
        for name, *_ in F2_TAPS:
            nn, tap, subkey, word, hold = e['taps']['swiftkey'][name]
            cells.append('%.1f' % (100.0 * subkey / nn))
        for name, *_ in F2_TAPS[:3]:
            nn, tap, subkey, word, hold = e['taps']['default'][name]
            cells.append('%.1f' % (100.0 * subkey / nn))
        for fam in ('swiftkey north', 'default corners'):
            nn, ok, wrong, word, tap = _kept(e, fam, 'short')
            cells.append('%.1f / %.1f' % (100.0 * ok / nn, 100.0 * tap / nn))
        rows.append(cells)
    f2_table(['min %', 'px', 'dp', 'real words: first letter (default)', 'real words: subkey (SwiftKey)'] + ['SwiftKey ' + t[0] + ' -> subkey %' for t in F2_TAPS] +
             ['default ' + t[0] + ' -> subkey %' for t in F2_TAPS[:3]] + ['SYN short north flick kept / typed the letter %', 'SYN short corner flick kept / typed the letter %'], rows)


# ---- figures: hand-written SVG (no plotting library on the build box), dark surface

SV = dict(bg='#191919', ink='#efefef', ink2='#9c9c9c', grid='#303030', axis='#474747', key='#232323', keyline='#474747',
          blue='#338ced', orange='#e76624', aqua='#00a888', yellow='#d28e05', good='#0aac23', bad='#dc3c3d', warn='#fbb315')


def _esc(t):
    return str(t).replace('&', '&amp;').replace('<', '&lt;').replace('>', '&gt;')


def _t(x, y, text, size=12, fill=None, anchor='start', weight='normal', rot=None):
    tr = ' transform="rotate(%s %.1f %.1f)"' % (rot, x, y) if rot is not None else ''
    return '<text x="%.1f" y="%.1f" font-size="%d" fill="%s" text-anchor="%s" font-weight="%s"%s>%s</text>' % (x, y, size, fill or SV['ink'], anchor, weight, tr, _esc(text))


def _svg(w, h, body, title):
    return ('<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 %d %d" width="%d" height="%d" font-family="system-ui, -apple-system, Segoe UI, Roboto, sans-serif">\n'
            '<title>%s</title>\n<rect width="%d" height="%d" fill="%s"/>\n%s\n</svg>\n') % (w, h, w, h, _esc(title), w, h, SV['bg'], '\n'.join(body))


def _write(name, w, h, body, title):
    os.makedirs(F2_SVG, exist_ok=True)
    with open(os.path.join(F2_SVG, name), 'w') as fh:
        fh.write(_svg(w, h, body, title))
    print('wrote', os.path.join(F2_SVG, name))


def _keys(g, ox, oy, sc, letters, sub, hi=None):
    """Key rectangles (the touch hitboxes of the model: full cells) with centre and north labels."""
    out = []
    for c in letters:
        l, t, r, b = g.rect(c)
        out.append('<rect x="%.1f" y="%.1f" width="%.1f" height="%.1f" rx="5" fill="%s" stroke="%s" stroke-width="%s"/>' % (
            ox + l * sc, oy + t * sc, (r - l) * sc, (b - t) * sc, '#2c2c2c' if c == hi else SV['key'], SV['ink'] if c == hi else SV['keyline'], 2 if c == hi else 1))
        out.append(_t(ox + (l + r) / 2 * sc, oy + (t + b) / 2 * sc + 5, c, 15, SV['ink2'], 'middle'))
        n = (sub or {}).get(c, {}).get('n')
        if n:
            out.append(_t(ox + (l + r) / 2 * sc, oy + t * sc + 13, n.strip(), 10, SV['ink2'], 'middle'))
        ne = (sub or {}).get(c, {}).get('ne')
        if ne:
            out.append(_t(ox + r * sc - 8, oy + t * sc + 13, ne.strip(), 10, SV['ink2'], 'middle'))
    return out


def _path(pts, ox, oy, sc, color, width=1.6, dash=None, opacity=0.9, dx=0.0, dy=0.0):
    d = ' '.join('%s%.1f %.1f' % ('M' if i == 0 else 'L', ox + (p[0] + dx) * sc, oy + (p[1] + dy) * sc) for i, p in enumerate(pts))
    ex, ey = ox + (pts[-1][0] + dx) * sc, oy + (pts[-1][1] + dy) * sc
    return ('<path d="%s" fill="none" stroke="%s" stroke-width="%s" stroke-linejoin="round" stroke-linecap="round" opacity="%s"%s/>' % (
        d, color, width, opacity, ' stroke-dasharray="%s"' % dash if dash else '') +
        '<circle cx="%.1f" cy="%.1f" r="2.6" fill="%s" opacity="%s"/>' % (ex, ey, color, opacity))


def _sector(cx, cy, r0, r1, a0, a1, fill, opacity=0.25):
    """Annulus sector between radii r0 and r1 and angles a0..a1 (degrees clockwise from north)."""
    def pt(r, a):
        return cx + r * math.sin(math.radians(a)), cy - r * math.cos(math.radians(a))
    (x0, y0), (x1, y1), (x2, y2), (x3, y3) = pt(r0, a0), pt(r1, a0), pt(r1, a1), pt(r0, a1)
    return '<path d="M%.1f %.1f L%.1f %.1f A%.1f %.1f 0 0 1 %.1f %.1f L%.1f %.1f A%.1f %.1f 0 0 0 %.1f %.1f Z" fill="%s" opacity="%s"/>' % (
        x0, y0, x1, y1, r1, r1, x2, y2, x3, y3, r0, r0, x0, y0, fill, opacity)


def _legend(x, y, items, size=12):
    out = []
    for i, (color, label, dash) in enumerate(items):
        yy = y + i * (size + 7)
        out.append('<line x1="%.1f" y1="%.1f" x2="%.1f" y2="%.1f" stroke="%s" stroke-width="2.5"%s/>' % (x, yy - 4, x + 22, yy - 4, color, ' stroke-dasharray="%s"' % dash if dash else ''))
        out.append(_t(x + 28, yy, label, size, SV['ink2']))
    return out


def _chart(x, y, w, h, xr, yr, series, xlabel, ylabel, vmarks=(), xticks=None, yticks=None, title=None):
    """One line chart: series = [(label, color, [(x, y)], dash)]; direct labels at the right end."""
    out = []
    X = lambda v: x + (v - xr[0]) / (xr[1] - xr[0]) * w
    Y = lambda v: y + h - (v - yr[0]) / (yr[1] - yr[0]) * h
    if title:
        out.append(_t(x, y - 12, title, 13, SV['ink'], weight='600'))
    for v in (yticks or []):
        out.append('<line x1="%.1f" y1="%.1f" x2="%.1f" y2="%.1f" stroke="%s" stroke-width="1"/>' % (x, Y(v), x + w, Y(v), SV['grid']))
        out.append(_t(x - 8, Y(v) + 4, ('%g' % v), 11, SV['ink2'], 'end'))
    for v in (xticks or []):
        out.append('<line x1="%.1f" y1="%.1f" x2="%.1f" y2="%.1f" stroke="%s" stroke-width="1"/>' % (X(v), y + h, X(v), y + h + 5, SV['axis']))
        out.append(_t(X(v), y + h + 19, ('%g' % v), 11, SV['ink2'], 'middle'))
    out.append('<line x1="%.1f" y1="%.1f" x2="%.1f" y2="%.1f" stroke="%s" stroke-width="1"/>' % (x, y + h, x + w, y + h, SV['axis']))
    for v, label in vmarks:
        out.append('<line x1="%.1f" y1="%.1f" x2="%.1f" y2="%.1f" stroke="%s" stroke-width="1" stroke-dasharray="4 4"/>' % (X(v), y, X(v), y + h, SV['ink2']))
        near_end = X(v) > x + w - 90
        out.append(_t(X(v) + (-4 if near_end else 4), y + 11, label, 10, SV['ink2'], 'end' if near_end else 'start'))
    ends = []
    for label, color, pts, dash in series:
        d = ' '.join('%s%.1f %.1f' % ('M' if i == 0 else 'L', X(px), Y(py)) for i, (px, py) in enumerate(pts))
        out.append('<path d="%s" fill="none" stroke="%s" stroke-width="2" stroke-linejoin="round"%s/>' % (d, color, ' stroke-dasharray="%s"' % dash if dash else ''))
        for px, py in pts:
            out.append('<circle cx="%.1f" cy="%.1f" r="5" fill="transparent"><title>%s: %g at %g</title></circle>' % (X(px), Y(py), _esc(label), py, px))
        ends.append([Y(pts[-1][1]), label, color])
    ends.sort()
    for i in range(1, len(ends)):  # keep the end labels 13 px apart
        if ends[i][0] - ends[i - 1][0] < 13:
            ends[i][0] = ends[i - 1][0] + 13
    for yy, label, color in ends:
        out.append('<circle cx="%.1f" cy="%.1f" r="4" fill="%s"/>' % (x + w + 10, yy - 4, color))
        out.append(_t(x + w + 18, yy, label, 11, SV['ink2']))
    out.append(_t(x + w / 2, y + h + 38, xlabel, 12, SV['ink2'], 'middle'))
    out.append(_t(x - 44, y + h / 2, ylabel, 12, SV['ink2'], 'middle', rot=-90))
    return out


def f2_svg():
    ref = f2_read(F2_REF)
    g = f2_geo(F2_REF)
    k = g.diag / ((g.kw + g.rowH) / 2)
    ex = ref['examples']
    N = ref['n']

    # 1, 2: a start key, its neighbours, the accepted north-subkey region, captured paths.
    for word, start, letters, fname in (('see', 's', 'qwertasdfgzxcv', 'f2-key-see-swiftkey.svg'), ('by', 'b', 'rtyuifghjkvbnm', 'f2-key-by-swiftkey.svg')):
        traces = ex['words'].get(word, [])
        sub_n = sum(1 for t in traces if t['cls'] == 'subkey')
        body = [_t(24, 30, 'Real "%s" swipes on the SwiftKey-style layout, shipped settings (min 28 %%, max 141 %% of the key diagonal)' % word, 16, weight='600'),
                _t(24, 50, 'Reference keys 108 x 160 px. %d captured traces shown: %d typed the north subkey of "%s" (red), %d were words (green). Dashed blue: ILLUSTRATIVE north flicks, not recordings.' % (
                    len(traces), sub_n, start, len(traces) - sub_n), 12, SV['ink2'])]
        sc = 0.62
        l0 = min(g.rect(c)[0] for c in letters)
        ox, oy = 30 - l0 * sc, 80
        body.append(_t(30, 74, 'A. On the keyboard (cells = touch hitboxes; small labels = n, ne subkeys)', 12, SV['ink2']))
        body += _keys(g, ox, oy, sc, letters, SWIFTKEY, hi=start)
        for t in traces:
            body.append(_path(t['pts'], ox, oy, sc, SV['bad'] if t['cls'] == 'subkey' else SV['good'], 1.4, opacity=0.75))
        # B: start-aligned
        cx, cy, sb = 760, 470, 0.9
        mn, mx = 0.28 * g.diag, 1.41 * g.diag
        body.append(_t(520, 74, 'B. The same paths with every touch-down moved to one point: the exact boundaries', 12, SV['ink2']))
        body.append(_sector(cx, cy, mn * sb, mx * sb, -22.5, 22.5, SV['blue'], 0.22))
        for a in range(8):
            ang = 22.5 + 45 * a
            body.append('<line x1="%.1f" y1="%.1f" x2="%.1f" y2="%.1f" stroke="%s" stroke-width="1" stroke-dasharray="2 5"/>' % (
                cx, cy, cx + mx * sb * 1.08 * math.sin(math.radians(ang)), cy - mx * sb * 1.08 * math.cos(math.radians(ang)), SV['axis']))
        for r, lab in ((mn, 'min 28 %% = %.0f px' % mn), (mx, 'max 141 %% = %.0f px' % mx)):
            body.append('<circle cx="%.1f" cy="%.1f" r="%.1f" fill="none" stroke="%s" stroke-width="1.2"/>' % (cx, cy, r * sb, SV['ink2']))
            body.append(_t(cx + r * sb * 0.72 + 6, cy + r * sb * 0.72 + 12, lab, 11, SV['ink2']))
        # the key outline for a touch-down at the key centre
        body.append('<rect x="%.1f" y="%.1f" width="%.1f" height="%.1f" rx="5" fill="none" stroke="%s" stroke-width="1" stroke-dasharray="6 4"/>' % (
            cx - g.kw / 2 * sb, cy - g.rowH / 2 * sb, g.kw * sb, g.rowH * sb, SV['ink']))
        body.append(_t(cx, cy + g.rowH / 2 * sb + 14, 'key outline for a touch-down at its centre', 10, SV['ink2'], 'middle'))
        for t in traces:
            p0 = t['pts'][0]
            body.append(_path(t['pts'], cx, cy, sb, SV['bad'] if t['cls'] == 'subkey' else SV['good'], 1.3, opacity=0.7, dx=-p0[0], dy=-p0[1]))
        for L in (33, 54, 82):  # dp: the middle of each synthetic band
            body.append(_path([(0, 0), (0, -L * g.density)], cx - 14 + (L - 54) * 0.5, cy, sb, SV['blue'], 2, dash='5 4', opacity=1))
        c0, c1 = g.center(start), g.center(word[-1])
        body.append('<circle cx="%.1f" cy="%.1f" r="5" fill="none" stroke="%s" stroke-width="1.5"/>' % (cx + (c1[0] - c0[0]) * sb, cy + (c1[1] - c0[1]) * sb, SV['ink']))
        body.append(_t(cx + (c1[0] - c0[0]) * sb + 9, cy + (c1[1] - c0[1]) * sb + 4, 'centre of "%s" from the centre of "%s"' % (word[-1], start), 10, SV['ink2']))
        body.append(_t(cx, cy - mx * sb - 10, 'North sector (+/- 22.5 deg)', 11, SV['ink2'], 'middle'))
        body += _legend(560, 800, ((SV['bad'], 'real "%s": typed the north subkey (word -> flick error)' % word, None), (SV['good'], 'real "%s": committed as a word' % word, None),
                                   (SV['blue'], 'illustrative straight north flicks of 33, 54 and 82 dp (the middles of the synthetic bands)', '5 4')))
        body.append(_t(560, 866, 'Shaded: where a straight word candidate released types the north subkey.', 11, SV['ink2']))
        body.append(_t(560, 881, 'Past the outer ring the gesture is a word swipe; inside the inner ring it is a tap.', 11, SV['ink2']))
        _write(fname, 1180, 900, body, 'Real %s swipes against the north-subkey region' % word)

    # 3: the two metrics side by side at the bottom / default / top of the sliders.
    body = [_t(24, 30, 'Short-swipe window at the bottom, default and top of both sliders: key diagonal (as built) against mean key size', 16, weight='600'),
            _t(24, 50, 'Reference keys 108 x 160 px, touch-down at the centre of "s". Inner ring = Min Distance, outer ring = Max Distance. Shaded: the north sector between them.', 12, SV['ink2']),
            _t(24, 68, 'Green path: the real word swipe with the smallest reach that is still committed as a word on the SwiftKey-style layout under that setting (captured trace).', 12, SV['ink2'])]
    cols = ((10, 50, 'bottom of both sliders'), (28, 141, 'defaults'), (60, 200, 'top of both sliders'))
    letters = 'qwertyasdfgzxcv'
    sc = 0.42
    for ri, (metric, refl, name) in enumerate((('diag', g.diag, 'percent of the key DIAGONAL (%.0f px)' % g.diag), ('mean', (g.kw + g.rowH) / 2, 'the same numbers as percent of the MEAN key size (%.0f px)' % ((g.kw + g.rowH) / 2)))):
        body.append(_t(24, 100 + ri * 360, name, 13, weight='600'))
        for ci, (mn, mx, lab) in enumerate(cols):
            ox, oy = 40 + ci * 400, 160 + ri * 360
            body += _keys(g, ox, oy, sc, letters, None, hi='s')
            cx, cy = g.center('s')
            rmn, rmx = mn / 100 * refl, mx / 100 * refl
            clip = 'c%d%d' % (ri, ci)
            body.append('<clipPath id="%s"><rect x="%d" y="%d" width="380" height="250"/></clipPath>' % (clip, ox - 10, oy - 16))
            grp = [_sector(ox + cx * sc, oy + cy * sc, rmn * sc, rmx * sc, -22.5, 22.5, SV['blue'], 0.25)]
            for r in (rmn, rmx):
                grp.append('<circle cx="%.1f" cy="%.1f" r="%.1f" fill="none" stroke="%s" stroke-width="1.3"/>' % (ox + cx * sc, oy + cy * sc, r * sc, SV['ink']))
            sh = ex['shortest'].get('%s|%s/%s|swiftkey' % (metric, mn, mx))
            if sh:
                p0 = sh['pts'][0]
                grp.append(_path(sh['pts'], ox, oy, sc, SV['good'], 2, dx=cx - p0[0], dy=cy - p0[1]))
            body.append('<g clip-path="url(#%s)">%s</g>' % (clip, ''.join(grp)))
            body.append(_t(ox, oy - 38, '%s: min %d %%, max %d %%' % (lab, mn, mx), 12, SV['ink']))
            body.append(_t(ox, oy - 23, '%.0f to %.0f px = %.2f to %.2f key widths = %.2f to %.2f key heights' % (rmn, rmx, rmn / g.kw, rmx / g.kw, rmn / g.rowH, rmx / g.rowH), 10, SV['ink2']))
            if sh:
                body.append(_t(ox, oy + 3 * g.rowH * sc + 50, 'shortest accepted word: "%s", reach %.0f px (%s)' % (sh['word'], sh['far'], sh['route'].replace('WORD_', '').lower()), 10, SV['ink2']))
    _write('f2-metric-sliders.svg', 1240, 850, body, 'Diagonal against mean key size at the slider ends')

    # 4: the three metrics across keyboard heights at one setting.
    body = [_t(24, 30, 'One setting, five keyboard heights: where the short/long boundary falls under each metric', 16, weight='600'),
            _t(24, 50, 'Setting: max = 141 %% of the diagonal, %.1f %% of the mean size, 170 %% of the directional extent (all three give 272 px due north on the reference key).' % (141 * k), 12, SV['ink2']),
            _t(24, 68, '1080 px wide phone, key 108 px wide; touch-down at the key centre. The key above and the key to the right are outlined.', 12, SV['ink2'])]
    sc = 0.3
    for i, pct in enumerate((20, 27, 35, 45, 60)):
        gg = f2_geo('1080x2340 %d%%' % pct)
        cx, cy = 150 + i * 250, 420
        for (dxk, dyk) in ((0, 0), (0.5, -1), (-0.5, -1), (1, 0), (-1, 0), (0.5, 1), (-0.5, 1)):
            body.append('<rect x="%.1f" y="%.1f" width="%.1f" height="%.1f" rx="3" fill="%s" stroke="%s"/>' % (
                cx + (dxk - 0.5) * gg.kw * sc, cy + (dyk - 0.5) * gg.rowH * sc, gg.kw * sc, gg.rowH * sc, '#2c2c2c' if (dxk, dyk) == (0, 0) else SV['key'], SV['keyline']))
        rd, rm = 1.41 * gg.diag, 141 * k / 100 * (gg.kw + gg.rowH) / 2
        body.append('<circle cx="%.1f" cy="%.1f" r="%.1f" fill="none" stroke="%s" stroke-width="2"/>' % (cx, cy, rd * sc, SV['blue']))
        body.append('<circle cx="%.1f" cy="%.1f" r="%.1f" fill="none" stroke="%s" stroke-width="2" stroke-dasharray="7 4"/>' % (cx, cy, rm * sc, SV['orange']))
        pts = []
        for a in range(0, 361, 3):
            th = math.radians(a)
            r = 1.70 * (abs(math.cos(th)) * gg.kw + abs(math.sin(th)) * gg.rowH)
            pts.append((r * math.cos(th), r * math.sin(th)))
        body.append('<path d="%s Z" fill="none" stroke="%s" stroke-width="2" stroke-dasharray="2 3"/>' % (' '.join('%s%.1f %.1f' % ('M' if j == 0 else 'L', cx + px * sc, cy + py * sc) for j, (px, py) in enumerate(pts)), SV['aqua']))
        body.append(_t(cx, 110, 'height %d %%: key 108 x %.0f px' % (pct, gg.rowH), 12, SV['ink'], 'middle'))
        body.append(_t(cx, 126, 'diagonal %.0f px = %.2f key heights' % (rd, rd / gg.rowH), 10, SV['ink2'], 'middle'))
        body.append(_t(cx, 140, 'mean %.0f px = %.2f key heights' % (rm, rm / gg.rowH), 10, SV['ink2'], 'middle'))
        body.append(_t(cx, 154, 'directional %.0f px N, %.0f px E' % (1.7 * gg.rowH, 1.7 * gg.kw), 10, SV['ink2'], 'middle'))
    body += _legend(40, 700, ((SV['blue'], 'diagonal (as built)', None), (SV['orange'], 'mean key size (w + h) / 2', '7 4'), (SV['aqua'], 'directional extent (exploratory): percent of the key height due north, of its width due east', '2 3')))
    _write('f2-metric-by-height.svg', 1280, 770, body, 'The short/long boundary under three metrics across keyboard heights')

    # 5: error rate against Max Distance.
    M = ref['metrics']['diag']['max']
    xs = [e['max'] for e in M.values()]
    per = lambda w: [(e['max'], 100.0 * e['words']['swiftkey']['per'][w][2] / e['words']['swiftkey']['per'][w][0]) for e in M.values()]
    body = [_t(24, 30, 'Max Distance against both errors, reference keys, SwiftKey-style layout (min 28 %)', 16, weight='600'),
            _t(24, 50, 'Top: REAL word swipes that type a north subkey. Bottom: SYNTHETIC straight north flicks that still type their subkey, by assumed flick length.', 12, SV['ink2'])]
    vm = ((50, 'slider min 50'), (141, 'default 141'), (200, 'slider max 200'))
    body += _chart(80, 100, 760, 230, (40, 200), (0, 80), [('"see" (43 traces)', SV['blue'], per('see'), None), ('"by" (828)', SV['orange'], per('by'), None), ('"no" (131)', SV['aqua'], per('no'), None)],
                   'Max Distance, % of key diagonal (193 px)', '% typed a subkey', vm, xticks=range(40, 201, 20), yticks=(0, 20, 40, 60, 80), title='Real words -> north subkey (word -> flick error)')
    fl = lambda band: [(e['max'], 100.0 * _kept(e, 'swiftkey north', band)[1] / _kept(e, 'swiftkey north', band)[0]) for e in M.values()]
    body += _chart(80, 440, 760, 230, (40, 200), (0, 100), [('short, 23-42 dp', SV['blue'], fl('short'), None), ('medium, 42-65 dp', SV['orange'], fl('medium'), None), ('long, 65-99 dp', SV['aqua'], fl('long'), None)],
                   'Max Distance, % of key diagonal (193 px)', '% kept their subkey', vm, xticks=range(40, 201, 20), yticks=(0, 25, 50, 75, 100), title='Synthetic north flicks kept (the rest become a word or the plain letter)')
    _write('f2-max-curves.svg', 1010, 730, body, 'Error rates against Max Distance')

    # 6: Min Distance.
    Mi = ref['metrics']['diag']['min']
    tp = lambda name, lay='swiftkey': [(e['min'], 100.0 * e['taps'][lay][name][2] / e['taps'][lay][name][0]) for e in Mi.values()]
    lost = [(e['min'], 100.0 * _kept(e, 'swiftkey north', 'short')[4] / _kept(e, 'swiftkey north', 'short')[0]) for e in Mi.values()]
    body = [_t(24, 30, 'Min Distance against tap and flick errors, reference keys, SwiftKey-style layout (max 141 %); all gestures SYNTHETIC', 16, weight='600'),
            _t(24, 50, 'A press that drifts past the minimum types a subkey; a flick shorter than the minimum types the plain letter. 8 dp is Android\'s touch slop.', 12, SV['ink2'])]
    body += _chart(80, 100, 720, 300, (5, 95), (0, 100), [
        (F2_TAPS[1][0].split(',')[0] + ' 4-10 dp -> subkey', SV['blue'], tp(F2_TAPS[1][0]), None),
        (F2_TAPS[2][0].split(',')[0] + ' 10-20 dp -> subkey', SV['orange'], tp(F2_TAPS[2][0]), None),
        (F2_TAPS[4][0].split(',')[0] + ' 8-14 dp -> subkey', SV['aqua'], tp(F2_TAPS[4][0]), None),
        ('short north flick 23-42 dp -> plain letter', SV['yellow'], lost, '6 3')],
        'Min Distance, % of key diagonal (193 px; 10 % = 7.4 dp, 28 % = 20.6 dp, 60 % = 44 dp)', '% of gestures', ((10, 'slider min 10'), (28, 'default 28'), (60, 'slider max 60'), (95, 'import max 95')),
        xticks=range(10, 96, 10), yticks=(0, 25, 50, 75, 100))
    _write('f2-min-curves.svg', 1100, 470, body, 'Error rates against Min Distance')

    # 7: joint heat maps.
    J = ref['metrics']['diag']['joint']
    mins = sorted({e['min'] for e in J.values()})
    maxs = sorted({e['max'] for e in J.values()})
    body = [_t(24, 30, 'Min x Max jointly, reference keys, key-diagonal metric', 16, weight='600'),
            _t(24, 50, 'Left: REAL word swipes (98,695) typing a subkey on the SwiftKey-style layout. Right: SYNTHETIC medium north flicks (42-65 dp) keeping their subkey, %. Min above Max is clamped to Max.', 12, SV['ink2'])]

    def heat(x0, y0, val, fmt, lo, hi, hue, title):
        out = [_t(x0, y0 - 28, title, 13, weight='600')]
        cw, ch = 52, 40
        for j, mx in enumerate(maxs):
            out.append(_t(x0 + 60 + j * cw + cw / 2, y0 - 6, 'max %s' % mx, 10, SV['ink2'], 'middle'))
        for i, mn in enumerate(mins):
            out.append(_t(x0 + 52, y0 + i * ch + ch / 2 + 4, 'min %s' % mn, 10, SV['ink2'], 'end'))
            for j, mx in enumerate(maxs):
                v = val(J[f2_key(mn, mx)])
                f = max(0.0, min(1.0, (v - lo) / (hi - lo) if hi > lo else 0))
                out.append('<rect x="%.1f" y="%.1f" width="%d" height="%d" fill="%s" opacity="%.2f"><title>min %s max %s: %s</title></rect>' % (
                    x0 + 60 + j * cw + 1, y0 + i * ch + 1, cw - 2, ch - 2, hue, 0.12 + 0.78 * f, mn, mx, fmt % v))
                out.append(_t(x0 + 60 + j * cw + cw / 2, y0 + i * ch + ch / 2 + 4, fmt % v, 11, SV['ink'], 'middle'))
        return out
    vals = [_both(e, 'swiftkey', 'subkey') for e in J.values()]
    body += heat(30, 120, lambda e: _both(e, 'swiftkey', 'subkey'), '%d', min(vals), max(vals), SV['bad'], 'Real words -> subkey (count; darker = more errors)')
    body += heat(590, 120, lambda e: 100.0 * _kept(e, 'swiftkey north', 'medium')[1] / _kept(e, 'swiftkey north', 'medium')[0], '%.0f', 0, 100, SV['blue'], 'Synthetic medium north flicks kept, % (darker = more kept)')
    _write('f2-joint-heatmap.svg', 1160, 350, body, 'Joint Min x Max sweep')

    # 8: the decision point: chord length against degrees off north.
    sep = ref['separation']
    body = [_t(24, 30, 'Straight gestures released in the North sector between Min and Max (SwiftKey-style, shipped settings)', 16, weight='600'),
            _t(24, 50, 'Orange: REAL word candidates that type a north subkey today (%d).' % len(sep['words']), 12, SV['ink2']),
            _t(24, 66, 'Blue: SYNTHETIC straight north flicks (aim noise 8 deg; every 6th shown). A rule must split the two clouds.', 12, SV['ink2'])]
    x0, y0, w, h = 80, 100, 780, 330
    X = lambda v: x0 + v / 1.8 * w
    Y = lambda v: y0 + h - v / 22.5 * h
    for v in (0, 5, 10, 15, 20, 22.5):
        body.append('<line x1="%.1f" y1="%.1f" x2="%.1f" y2="%.1f" stroke="%s"/>' % (x0, Y(v), x0 + w, Y(v), SV['grid']))
        body.append(_t(x0 - 8, Y(v) + 4, '%g' % v, 11, SV['ink2'], 'end'))
    for v in (0, 0.3, 0.6, 0.9, 1.2, 1.5, 1.8):
        body.append(_t(X(v), y0 + h + 18, '%g' % v, 11, SV['ink2'], 'middle'))
    for v, lab in ((0.28 * g.diag / g.rowH, 'min 28 %'), (1.41 * g.diag / g.rowH, 'max 141 %'), (math.hypot(54, g.rowH) / g.rowH, 's to e, centre to centre')):
        body.append('<line x1="%.1f" y1="%.1f" x2="%.1f" y2="%.1f" stroke="%s" stroke-dasharray="4 4"/>' % (X(v), y0, X(v), y0 + h, SV['ink2']))
        body.append(_t(X(v) + 4, y0 + 12, lab, 10, SV['ink2']))
    body.append('<line x1="%.1f" y1="%.1f" x2="%.1f" y2="%.1f" stroke="%s" stroke-dasharray="4 4"/>' % (x0, Y(11.25), x0 + w, Y(11.25), SV['ink2']))
    body.append(_t(x0 + w - 4, Y(11.25) - 5, 'rule C: 11.25 deg', 10, SV['ink2'], 'end'))
    for i, r in enumerate(sep['flicks']):
        if i % 6 == 0 and r[8] == 'SUBKEY':
            body.append('<circle cx="%.1f" cy="%.1f" r="2.4" fill="%s" opacity="0.55"/>' % (X(r[1] / g.rowH), Y(min(22.5, r[2])), SV['blue']))
    for r in sep['words']:
        body.append('<circle cx="%.1f" cy="%.1f" r="4.2" fill="%s" stroke="%s" stroke-width="1"><title>%s: %.0f px, %.1f deg, %d ms</title></circle>' % (
            X(r[1] / g.rowH), Y(min(22.5, r[2])), SV['orange'], SV['bg'], r[0], r[1], r[2], r[3]))
    body.append(_t(x0 + w / 2, y0 + h + 38, 'release distance from the touch-down point, in key heights (160 px)', 12, SV['ink2'], 'middle'))
    body.append(_t(x0 - 44, y0 + h / 2, 'degrees off due North', 12, SV['ink2'], 'middle', rot=-90))
    body += _legend(x0, y0 + h + 66, ((SV['orange'], 'real word swipe (see, by, as, ...) typing a north subkey', None), (SV['blue'], 'synthetic deliberate north flick, typed its subkey', None)))
    _write('f2-separation.svg', 900, 545, body, 'Words and flicks at the F2 decision point')


def main():
    if len(sys.argv) > 1 and sys.argv[1] == 'selfcheck':
        sys.exit(0 if f2_selfcheck(int(sys.argv[2]) if len(sys.argv) > 2 else 4000) else 1)
    if len(sys.argv) > 1 and sys.argv[1] == 'kotlin':
        f2_kotlin(sys.argv[2] if len(sys.argv) > 2 else None)
        return
    if len(sys.argv) > 1 and sys.argv[1] == 'f2':
        # f2 <geometry label | native | all> [rows]
        which = sys.argv[2] if len(sys.argv) > 2 else 'all'
        limit = int(sys.argv[3]) if len(sys.argv) > 3 else 0
        for label in ([lab for lab, *_ in F2_GEOMS] + ['native'] if which == 'all' else [which]):
            f2_run(label, limit)
        return
    if len(sys.argv) > 1 and sys.argv[1] == 'f2report':
        f2_report()
        return
    if len(sys.argv) > 1 and sys.argv[1] == 'f2svg':
        f2_svg()
        return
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
