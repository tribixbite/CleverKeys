#!/usr/bin/env python3
"""Short-swipe route model for docs/audit/2026-12-10-short-swipe-subkey-audit.md.

A Python transcription of the gesture router as built at 5faf26e4d (Pointers.onTouchMove /
onTouchUp, ImprovedSwipeGestureRecognizer.addPoint, SwipeKeyRegistrar.offer,
GestureClassifier.classify) on the default QWERTY layout at 1080 x 2340 px, 27 % height
(keys 108 x 160 px). It exists to measure rule variants on 100,000 real swipes in minutes; the
evidence for the as-built behaviour is the Kotlin harness
the Kotlin harness that is now ShortWordSubkeyRouteTest, whose per-trace
outcomes on the first 15,000 rows this model reproduces (see the audit, section 4).

Usage: python3 scripts/short_swipe_route_model.py [path/to/futo_train100k.jsonl.gz]
Default corpus: ~/.cache/cleverkeys-test/futo_train100k.jsonl.gz (local only, never committed).
"""
import gzip, json, math, sys, collections

ROWS = ["qwertyuiop", "asdfghjkl", "zxcvbnm"]
SUB = {  # effective default latn_qwerty_us after LayoutModifier (extra keys placed)
 'q':{'ne':'1','nw':'~','sw':'`','se':'esc'}, 'w':{'ne':'2','nw':'@'}, 'e':{'ne':'3','nw':'#'},
 'r':{'ne':'4','nw':'$'}, 't':{'ne':'5','nw':'%'}, 'y':{'ne':'6','nw':'^'}, 'u':{'ne':'7','nw':'&'},
 'i':{'nw':'*','ne':'8'}, 'o':{'ne':'9','se':'_','nw':'-'}, 'p':{'ne':'0','se':'|'},
 'j':{'ne':'+','se':'='}, 'k':{'ne':'}','nw':'{','sw':'[','se':']'}, 'l':{'nw':'(','ne':')','se':'\\','sw':'/'},
 'z':{'se':'undo'}, 'x':{'se':'cut'}, 'c':{'sw':'.','se':'copy'}, 'v':{'sw':',','se':'paste'},
 'b':{'se':'>','sw':'<'}, 'n':{'se':':','sw':';'}, 'm':{'se':'!','ne':'"','nw':'?','sw':"'"},
}
DIR16 = ['n','ne','ne','e','e','se','se','s','s','sw','sw','w','w','nw','nw','n']

class Geo:
    def __init__(s, W=1080., rowH=160., density=2.625):
        s.W=W; s.kw=W/10; s.rowH=rowH; s.H=3*rowH
        s.diag=math.hypot(s.kw,rowH)
        # px per dp (420 dpi by default): only the hold radius and physical flick lengths use it.
        s.density=density
    def ref_len(s,c,metric,dx=0.,dy=0.):
        """The length a short-gesture percentage is taken of, for key c (F2 plan, 2026-12-12).
        'diag': the key diagonal (as built, Keyboard2View.getKeyHypotenuse). 'mean': the mean key
        size (w+h)/2. 'dir': the key's extent along the gesture's own direction (dx, dy), which is
        h due north, w due east and the diagonal along the key's diagonal (exploratory)."""
        l,t,r,b=s.rect(c); w=r-l; h=b-t
        if metric=='diag': return math.hypot(w,h)
        if metric=='mean': return (w+h)/2
        if metric=='dir':
            d=math.hypot(dx,dy)
            return math.hypot(w,h) if d==0 else (abs(dx)*w+abs(dy)*h)/d
        raise ValueError(metric)
    def key_at(s,x,y):
        r=int(y//s.rowH)
        if r<0 or r>2: return None
        if r==0:
            i=min(9,max(0,int(x//s.kw))); return 'qwertyuiop'[i]
        if r==1:
            i=int((x-0.5*s.kw)//s.kw); i=min(8,max(0,i)); return 'asdfghjkl'[i]
        if x<1.5*s.kw: return None  # shift
        i=int((x-1.5*s.kw)//s.kw)
        return 'zxcvbnm'[i] if i<7 else None  # backspace
    def center(s,c):
        if c in SPECIAL_KEYS:
            l,t,r,b=s.rect(c); return ((l+r)/2,(t+b)/2)
        for r,row in enumerate(ROWS):
            if c in row:
                off=[0,0.5,1.5][r]
                return ((row.index(c)+off+0.5)*s.kw,(r+0.5)*s.rowH)
    def rect(s,c):
        """The key's own bounds (left, top, right, bottom) in px, as drawn: the gap left of `a`
        and right of `l` is not part of them (it is part of their touch area,
        KeyboardGeometry.keyAt, but not of the key the diagonal and containment measure)."""
        if c=='shift': return (0.,2*s.rowH,1.5*s.kw,3*s.rowH)
        if c=='backspace': return (8.5*s.kw,2*s.rowH,10*s.kw,3*s.rowH)
        for r,row in enumerate(ROWS):
            if c in row:
                off=[0,0.5,1.5][r]; i=row.index(c)
                l=(i+off)*s.kw; rr=l+s.kw
                return (l,r*s.rowH,rr,(r+1)*s.rowH)
    def diag_of(s,c):
        l,t,r,b=s.rect(c); return math.hypot(r-l,b-t)
    def key_at_any(s,x,y):
        """key_at, plus the two wide keys of the third row (flick tests on Backspace/Shift)."""
        k=s.key_at(x,y)
        if k is not None: return k
        r=int(y//s.rowH)
        if r!=2: return None
        return 'shift' if x<1.5*s.kw else ('backspace' if x>=8.5*s.kw else None)


SPECIAL_KEYS=('shift','backspace')


def contained_share(pts, rect, margin, by='length'):
    """Share of a gesture's path inside `rect` grown by `margin` px on every side.

    by='length': the length of every segment clipped to the box over the path length (robust
    to the sampling rate: a dense stretch of slow samples weighs no more than its length).
    by='samples': the share of samples inside the box. A path with no length is all inside."""
    l,t,r,b=rect[0]-margin,rect[1]-margin,rect[2]+margin,rect[3]+margin
    inside=lambda x,y: l<=x<=r and t<=y<=b
    if by=='samples':
        return sum(1 for (x,y) in pts if inside(x,y))/len(pts)
    tot=ins=0.
    for (ax,ay),(bx,by_) in zip(pts,pts[1:]):
        seg=math.hypot(bx-ax,by_-ay)
        if seg==0: continue
        tot+=seg
        # Liang-Barsky clip of the segment to the box.
        t0,t1=0.,1.; dx,dy=bx-ax,by_-ay; ok=True
        for pp,qq in ((-dx,ax-l),(dx,r-ax),(-dy,ay-t),(dy,b-ay)):
            if pp==0:
                if qq<0: ok=False; break
            else:
                u=qq/pp
                if pp<0: t0=max(t0,u)
                else: t1=min(t1,u)
        if ok and t1>t0: ins+=seg*(t1-t0)
    return 1. if tot==0 else ins/tot

def direction(dx,dy):
    a=math.atan2(dy,dx)+math.pi
    return (int(a*8/math.pi)+12)%16

PROBE_MARGINS=(0.0,0.1,0.2,0.3,0.4,0.5)


def route(pts, g, maxPct=141, minPct=28, swipe_dist_px=None, tap_ms=150, min_swipe=72., min_key=15., noise=1.26, detail=False, rule='current', ratio_min=1.3, bend_min=0.3, over_min=0.6, dwell='gap', short_gestures=True, sub=None,
          contain=None, contain_margin=0.0, contain_by='length', contain_scope='cand', probe=False, specials=False,
          metric='diag', min_cap='all', rescue='time', nonchar_max=None):
    """pts: [(x,y,t_ms)] px. Returns (outcome, info).

    rule: 'current' (as built at 5faf26e4d) or 'shape2' (fix A, the bend/overshoot test).
    dwell: 'gap' (as built: SwipeKeyRegistrar gate 2 compares the gap since the last accepted
    sample with 7 ms) or 'entry' (fix C: the time on the key, from the last sample not on it).
    The release is the last sample, which is also the UP position in this corpus, so fix D
    changes nothing here; fix B is the as-built path (the 'path withheld' table is route 2).
    short_gestures: the `short_gestures_enabled` setting (False skips the short-swipe branch,
    as Pointers.onTouchUp does). sub: a subkey table replacing SUB (another layout).

    Path containment (maintainer, 2026-12-10, robustness audit F2): `contain` is the share of
    the gesture's path (touch-down point, accepted samples, release) that must lie inside the
    starting key's bounds grown by `contain_margin` key widths for the gesture to take a
    subkey; at or below it a word candidate is a word. None = off. `contain_by` 'length' or
    'samples'. `contain_scope` 'cand' (word candidates only) or 'all' (a non-candidate that
    fails it types its key). probe=True records the share at every PROBE_MARGINS margin in
    info['shares'] without acting on it, and the exact-sector subkey in info['v'], so policies
    can be compared on one routing pass. specials=True lets a gesture start on Shift or
    Backspace (never a word candidate; flick tests).

    The tree after the robustness audit's fixes (2026-12-10, section 11) is CURRENT / current(g):
    min_cap='wide' (F5: the swipe_dist_px x 0.8 cap of the short-swipe minimum only on keys wider
    than one unit, never below a one-unit key's minimum; 'all' = every key, as built before),
    rescue='path' (F4: the return-trip rescue needs a key width of path, no time test; 'time' =
    the old duration test), nonchar_max=141 (F6: a non-character key keeps the default boundary
    at release whatever the slider says), min_swipe = 67 % of the key width (F3).
    metric: what minPct / maxPct are percentages of, see Geo.ref_len ('diag' as built).
    """
    if sub is None: sub=SUB
    if swipe_dist_px is None: swipe_dist_px=23/25*g.kw
    x0,y0,t0=pts[0]
    k0=g.key_at_any(x0,y0) if specials else g.key_at(x0,y0)
    if k0 is None: return ('NONLETTER',{})
    is_letter=k0 not in SPECIAL_KEYS
    diag=g.diag_of(k0)
    raw=[(x0,y0)]; sm=[(x0,y0)]; total=0.; last_t=t0
    touched=[k0] if is_letter else []; recent=collections.deque(touched,maxlen=5); lastreg=(x0,y0)
    under=k0; entry=None; prev_t=None  # fix C: key under the finger and its entry bound
    typing=False; left=False; latched=False
    lx,ly=x0,y0; maxdisp=0.
    for (x,y,t) in pts[1:]:
        lx,ly=x,y
        d0=math.hypot(x-x0,y-y0); maxdisp=max(maxdisp,d0)
        if latched: continue
        if d0>maxPct/100*g.ref_len(k0,metric,x-x0,y-y0): left=True
        # addPoint
        dt=t-last_t
        if dt<=0: pass
        elif dt>500: last_t=t
        else:
            px,py=raw[-1]; d=math.hypot(x-px,y-py)
            if d>=noise:
                vel=d/dt*1000; raw.append((x,y)); last_t=t; total+=d
                if len(raw)<3: sm.append((x,y))
                else:
                    w=raw[-3:]; sm.append((sum(p[0] for p in w)/3,sum(p[1] for p in w)/3))
                if not typing and total>min_swipe: typing = len(touched)>=2
                k=g.key_at(x,y)
                if dwell=='entry':
                    if k!=under: under=k; entry=prev_t if prev_t is not None else t
                    if entry is None: entry=t
                    on_key=t-entry
                else:
                    on_key=dt
                prev_t=t
                if k is not None and (not touched or k!=touched[-1]) and not (on_key<7 and vel>1000) and k not in recent \
                   and math.hypot(x-lastreg[0],y-lastreg[1])>=min_key:
                    touched.append(k); recent.append(k); lastreg=(x,y)
        if typing and left and is_letter: latched=True
    info=dict(keys=''.join(touched),total=total,maxdisp=maxdisp,left=left,k0=k0)
    if latched: return ('WORD_LATCH',info)
    dur=pts[-1][2]-t0
    smd=sum(math.hypot(sm[i][0]-sm[i-1][0],sm[i][1]-sm[i-1][1]) for i in range(1,len(sm)))
    def promote():
        nonlocal typing
        if not is_letter: return False
        if not typing and len(touched)>=2 and total>min_swipe: typing=True
        return typing
    cls = 'SWIPE' if (left and (smd>=g.kw/2 or dur>tap_ms)) else 'TAP'
    if cls=='SWIPE' and promote(): return ('WORD_CLASSIFY',info)
    dx,dy=lx-x0,ly-y0; dist=math.hypot(dx,dy)
    info.update(dx=dx,dy=dy,dist=dist,dur=dur,ratio=(total/dist if dist>0 else 99))
    # The containment path: touch-down point, accepted samples, release.
    cpath=raw+([(lx,ly)] if raw[-1]!=(lx,ly) else [])
    rect=g.rect(k0)
    def share(margin_keys, by):
        return contained_share(cpath, rect, margin_keys*g.kw, by)
    if short_gestures and (not left or not is_letter) and dist>0:
        ref=g.ref_len(k0,metric,dx,dy)
        if min_cap=='wide':
            # F5: only a key wider than one unit is capped, and never below a one-unit key's minimum.
            l_,t_,r_,b_=rect; unit=g.ref_len('q',metric,dx,dy) if (r_-l_)>g.kw*1.001 else ref
            mind=minPct/100*ref if not ref>unit else min(minPct/100*ref, max(swipe_dist_px*0.8, minPct/100*unit))
        else:
            mind=min(minPct/100*ref, swipe_dist_px*0.8)
        maxB=maxPct/100*ref
        if not is_letter and nonchar_max is not None: maxB=nonchar_max/100*diag  # F6
        if mind<=dist<=maxB:
            d=direction(dx,dy); info['dir']=DIR16[d]
            cand=promote(); info['cand']=cand
            if probe:
                info['shares']={(by,mg):share(mg,by) for by in ('length','samples') for mg in PROBE_MARGINS}
                info['v']=sub.get(k0,{}).get(DIR16[d])
            if cand:
                ux,uy=dx/dist,dy/dist; bend=0.; over=0.
                for (px,py) in raw:
                    rx,ry=px-x0,py-y0; along=rx*ux+ry*uy; perp=abs(rx*uy-ry*ux)
                    bend=max(bend,perp); over=max(over,along-dist,-along)
                info['bend']=bend/dist; info['over']=over/dist
                info['shape_word']=info['bend']>=bend_min or info['over']>=over_min
                if rule=='shape2' and info['shape_word']:
                    return ('WORD_SHAPE',info)
                if contain is not None and share(contain_margin,contain_by)<=contain:
                    return ('WORD_CONTAIN',info)
            elif contain is not None and contain_scope=='all' and share(contain_margin,contain_by)<=contain:
                return ('TAP_CONTAIN',info)
            if cand:
                v=sub.get(k0,{}).get(DIR16[d])
            else:
                v=None
                for i in (0,-1,1):
                    v=sub.get(k0,{}).get(DIR16[(d+i)%16])
                    if v: break
            if v: return ('SUBKEY',dict(info,val=v))
            if cand: return ('WORD_FALLBACK',info)
    if rescue=='path':
        l_,t_,r_,b_=rect
        if promote() and smd>=(r_-l_) and dist<smd/2: return ('WORD_RETURN',info)
    elif promote() and dur>tap_ms and dist<smd/2: return ('WORD_RETURN',info)
    return ('TAP',info)


#: The router after the 2026-12-10 fixes of both audits (F3's min_swipe needs the geometry: current(g)).
CURRENT=dict(rule='shape2', dwell='entry', min_cap='wide', rescue='path', nonchar_max=141)
#: swipe_min_distance_percent default (Defaults.SWIPE_MIN_DISTANCE_PERCENT), % of a one-unit key's width.
SWIPE_MIN_DISTANCE_PERCENT=67
#: Config.HOLD_STILLNESS_DP and Defaults.LONGPRESS_TIMEOUT.
HOLD_STILLNESS_DP=8.; LONGPRESS_TIMEOUT_MS=600


def current(g, **kw):
    """route() keyword arguments for the current tree on geometry g, overridden by kw."""
    return {**CURRENT, 'min_swipe': SWIPE_MIN_DISTANCE_PERCENT/100*g.kw, **kw}

AXIS_DEG={'n':-90.,'ne':-45.,'e':0.,'se':45.,'s':90.,'sw':135.,'w':180.,'nw':-135.}
METRICS=('diag','mean','dir')


def trace_features(pts, g, min_swipe=None, min_key=15., noise=1.26, dwell='entry', bend_min=0.3, over_min=0.6,
                   timeout_ms=LONGPRESS_TIMEOUT_MS, shares=False):
    """One recognizer pass over a letter-start gesture, keeping everything the router's verdict
    depends on EXCEPT the short-gesture thresholds, so that route_fast() can give the outcome
    under any (minPct, maxPct, metric, subkey table) without replaying the trace (F2 plan,
    2026-12-12: joint threshold sweeps). The loop is route()'s; `selfcheck` in
    swipe_settings_sweep.py asserts route_fast(trace_features(..)) == route(.., **current(g)).

    Why one pass is enough: the recognizer never reads the thresholds, and the mid-move latch is
    "word candidacy in the loop AND some sample farther than max from the touch-down point", which
    is `typing and maxrel > maxPct` once the farthest sample is known.

    Returns None for a start that is not on a letter. Distances relative to each metric's
    reference length are percentages (`maxrel`, `rel`). Extra measures for candidate signals:
    `offaxis` (degrees between the release vector and its sector's axis), `core` (release inside
    the middle 60 % box of another letter key), `vend` (px/s over the last 40 ms before the lift),
    `share0` (path share inside the start key, with shares=True), `hold` (the finger stayed
    within the hold radius for the whole long-press timeout: Pointers.handleLongPress)."""
    if min_swipe is None: min_swipe=SWIPE_MIN_DISTANCE_PERCENT/100*g.kw
    x0,y0,t0=pts[0]
    k0=g.key_at(x0,y0)
    if k0 is None: return None
    raw=[(x0,y0)]; sm=[(x0,y0)]; total=0.; last_t=t0
    touched=[k0]; recent=collections.deque(touched,maxlen=5); lastreg=(x0,y0)
    under=k0; entry=None; prev_t=None
    typing=False; lx,ly=x0,y0
    l,t_,r,b=g.rect(k0); w=r-l; h=b-t_; dg=math.hypot(w,h); mean=(w+h)/2
    maxdisp=0.; maxdir=0.; far_hold=0.
    for (x,y,t) in pts[1:]:
        lx,ly=x,y
        ddx=x-x0; ddy=y-y0
        d0=math.hypot(ddx,ddy)
        if d0>maxdisp: maxdisp=d0
        if d0>0:
            rd=d0*d0/(abs(ddx)*w+abs(ddy)*h)
            if rd>maxdir: maxdir=rd
        if t-t0<timeout_ms and d0>far_hold: far_hold=d0
        dt=t-last_t
        if dt<=0: pass
        elif dt>500: last_t=t
        else:
            px,py=raw[-1]; d=math.hypot(x-px,y-py)
            if d>=noise:
                vel=d/dt*1000; raw.append((x,y)); last_t=t; total+=d
                if len(raw)<3: sm.append((x,y))
                else:
                    w3=raw[-3:]; sm.append((sum(p[0] for p in w3)/3,sum(p[1] for p in w3)/3))
                if not typing and total>min_swipe: typing = len(touched)>=2
                k=g.key_at(x,y)
                if dwell=='entry':
                    if k!=under: under=k; entry=prev_t if prev_t is not None else t
                    if entry is None: entry=t
                    on_key=t-entry
                else:
                    on_key=dt
                prev_t=t
                if k is not None and (not touched or k!=touched[-1]) and not (on_key<7 and vel>1000) and k not in recent \
                   and math.hypot(x-lastreg[0],y-lastreg[1])>=min_key:
                    touched.append(k); recent.append(k); lastreg=(x,y)
    dur=pts[-1][2]-t0
    smd=sum(math.hypot(sm[i][0]-sm[i-1][0],sm[i][1]-sm[i-1][1]) for i in range(1,len(sm)))
    dx,dy=lx-x0,ly-y0; dist=math.hypot(dx,dy)
    F=dict(k0=k0,keys=''.join(touched),typing=typing,promo=len(touched)>=2 and total>min_swipe,total=total,smd=smd,
           dur=dur,dx=dx,dy=dy,dist=dist,maxdisp=maxdisp,kw=g.kw,kw0=w,
           maxrel={'diag':100*maxdisp/dg,'mean':100*maxdisp/mean,'dir':100*maxdir},
           hold=dur>=timeout_ms and far_hold<=HOLD_STILLNESS_DP*g.density)
    if dist>0:
        ext=(abs(dx)*w+abs(dy)*h)/dist
        F['rel']={'diag':100*dist/dg,'mean':100*dist/mean,'dir':100*dist/ext}
        d=direction(dx,dy); F['d']=d; F['dir']=DIR16[d]
        ux,uy=dx/dist,dy/dist; bend=0.; over=0.
        for (px,py) in raw:
            rx,ry=px-x0,py-y0; along=rx*ux+ry*uy; perp=abs(rx*uy-ry*ux)
            bend=max(bend,perp); over=max(over,along-dist,-along)
        F['bend']=bend/dist; F['over']=over/dist
        F['shape_word']=F['bend']>=bend_min or F['over']>=over_min
        a=math.degrees(math.atan2(dy,dx))-AXIS_DEG[DIR16[d]]
        F['offaxis']=abs((a+180.)%360.-180.)
        ke=g.key_at(lx,ly); core=False
        if ke is not None and ke!=k0:
            cx,cy=g.center(ke); core=abs(lx-cx)<=0.3*g.kw and abs(ly-cy)<=0.3*g.rowH
        F['core']=core
        te=pts[-1][2]; j=len(pts)-1
        while j>0 and te-pts[j-1][2]<=40: j-=1
        j=max(0,min(j,len(pts)-2))
        span=te-pts[j][2]
        F['vend']=(sum(math.hypot(pts[i+1][0]-pts[i][0],pts[i+1][1]-pts[i][1]) for i in range(j,len(pts)-1))/span*1000) if span>0 else 0.
        if shares:
            cpath=raw+([(lx,ly)] if raw[-1]!=(lx,ly) else [])
            F['share0']=contained_share(cpath,(l,t_,r,b),0.)
    return F


def route_fast(F, minPct=28, maxPct=141, metric='diag', sub=None, tap_ms=150, signal=None):
    """The current tree's outcome for a letter-start gesture from its trace_features():
    (outcome, subkey value or None), outcome named as route() names it. `signal` adds one
    candidate rule at the only point F2 is decided, a straight word candidate about to take the
    subkey of its release sector: a callable F -> True when the gesture should be a word instead
    (outcome 'WORD_SIGNAL'). None = the shipped tree."""
    if sub is None: sub=SUB
    left=F['maxrel'][metric]>maxPct
    if F['typing'] and left: return ('WORD_LATCH',None)
    promo=F['promo']
    if left:
        if (F['smd']>=F['kw']/2 or F['dur']>tap_ms) and promo: return ('WORD_CLASSIFY',None)
    elif F['dist']>0 and minPct<=F['rel'][metric]<=maxPct:
        subs=sub.get(F['k0'],{})
        if promo:
            if F['shape_word']: return ('WORD_SHAPE',None)
            v=subs.get(F['dir'])
            if v:
                if signal is not None and signal(F): return ('WORD_SIGNAL',None)
                return ('SUBKEY',v)
            return ('WORD_FALLBACK',None)
        d=F['d']
        for i in (0,-1,1):
            v=subs.get(DIR16[(d+i)%16])
            if v: return ('SUBKEY',v)
    if promo and F['smd']>=F['kw0'] and F['dist']<F['smd']/2: return ('WORD_RETURN',None)
    return ('TAP',None)


def load(path, g, words=None, limit=None):
    n=0
    with gzip.open(path,'rt') as fh:
        for line in fh:
            r=json.loads(line); w=r['word']
            if words and w.lower() not in words: continue
            pts=[(p[0]*g.W,p[1]*g.H,p[2]) for p in r['pts']]
            yield w,pts
            n+=1
            if limit and n>=limit: return


def resample(pts, step):
    """Linear resampling of a trace to one sample every `step` ms (a faster touch panel)."""
    out=[pts[0]]; j=0; t=pts[0][2]+step
    while t<=pts[-1][2]:
        while pts[j+1][2]<t: j+=1
        (xa,ya,ta),(xb,yb,tb)=pts[j],pts[j+1]
        f=0. if tb==ta else (t-ta)/(tb-ta)
        out.append((xa+(xb-xa)*f, ya+(yb-ya)*f, t)); t+=step
    if out[-1][2]!=pts[-1][2]: out.append(pts[-1])
    return out


def synthetic_flick(g, k, d, length, dur, angle_noise, curv, hook, rnd, hz=120):
    """A deliberate corner flick: straight line toward corner d, with a lateral bow of
    curv x length and an optional hook back of hook x length before the lift."""
    dirv = {'nw': (-1, -1), 'ne': (1, -1), 'sw': (-1, 1), 'se': (1, 1)}
    cx, cy = g.center(k)
    x0 = cx + rnd.uniform(-.3, .3) * g.kw
    y0 = cy + rnd.uniform(-.3, .3) * g.rowH
    vx, vy = dirv[d]
    a = math.atan2(vy, vx) + math.radians(angle_noise)
    n = max(2, int(dur / (1000 / hz)))
    pts = []
    for j in range(n + 1):
        f = j / n
        s = length * f
        sag = curv * length * math.sin(math.pi * f)
        pts.append((x0 + s * math.cos(a) - sag * math.sin(a), y0 + s * math.sin(a) + sag * math.cos(a), round(f * dur)))
    if hook > 0:
        ex, ey, et = pts[-1]
        ha = a + math.radians(rnd.gauss(0, 15))
        for j in range(1, 4):
            pts.append((ex - (hook * length * j / 3) * math.cos(ha), ey - (hook * length * j / 3) * math.sin(ha), et + 8 * j))
    return pts


def main():
    import os, random
    path = sys.argv[1] if len(sys.argv) > 1 else os.path.expanduser('~/.cache/cleverkeys-test/futo_train100k.jsonl.gz')
    g = Geo(1080, 160)
    rows = [(w, pts) for w, pts in load(path, g) if len(w) >= 2 and w.isalpha()]

    def table(title, **kw):
        out = collections.Counter(); the = collections.Counter(); vals = collections.Counter(); res = []
        for w, pts in rows:
            o, i = route(pts, g, **kw)
            out[o] += 1
            if w.lower() == 'the':
                the[o + (':' + i['val'] if o == 'SUBKEY' else '')] += 1
            if o == 'SUBKEY':
                vals[(w.lower(), i['val'])] += 1
                res.append((w.lower(), i['val'], i['keys'], i.get('cand')))
        print(title, 'n=%d' % len(rows), dict(out))
        print('   the:', dict(the))
        print('   top subkeys:', vals.most_common(12))
        return res

    table('A. as built')
    table('B. no recognizer path (second pointer, route 2)', noise=1e9)
    res = table('C. shape test (bend >= 0.30 or overshoot >= 0.60)', rule='shape2', bend_min=0.3, over_min=0.6)
    print('   residual:', res)
    table('D. all fixes (shape test + time on key)', rule='shape2', dwell='entry')
    real = rows
    rows = [(w, resample(pts, 6)) for w, pts in real]
    table('E. resampled every 6 ms, as built', )
    table('F. resampled every 6 ms, all fixes', rule='shape2', dwell='entry')
    rows = real
    for curv, hook, label in [(0.06, 0.0, 'near-straight'), (0.15, 0.0, 'bowed <= 15 %'),
                              (0.10, 0.20, 'bow <= 10 % + 20 % hook back'), (0.10, 0.33, 'bow <= 10 % + 33 % hook back')]:
        for lo, hi in [(60, 110), (110, 170), (170, 260)]:
            cells = []
            for rule in ('current', 'shape2'):
                rnd = random.Random(11)
                c = collections.Counter(); n = 0
                for k, subs in SUB.items():
                    for d, v in subs.items():
                        for _ in range(60):
                            pts = synthetic_flick(g, k, d, rnd.uniform(lo, hi), rnd.uniform(60, 180), rnd.gauss(0, 8), rnd.uniform(-curv, curv), hook, rnd)
                            o, i = route(pts, g, rule=rule, dwell='entry' if rule == 'shape2' else 'gap')
                            n += 1
                            c['ok' if (o == 'SUBKEY' and i['val'] == v) else o] += 1
                cells.append('%s: intended subkey %.1f %%, taken as word shape %.1f %%' % (rule, c['ok'] / n * 100, c['WORD_SHAPE'] / n * 100))
            print('flicks %s, %d-%d px | %s' % (label, lo, hi, ' | '.join(cells)))


if __name__ == '__main__':
    main()
