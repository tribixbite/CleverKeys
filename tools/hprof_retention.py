#!/usr/bin/env python3
"""
hprof_retention.py - what keeps an object (by default every CleverKeysService) alive in an
Android heap dump, and how much memory the retired ones hold.

Written for the memory suite's leak loops (docs/plans/2026-12-09-android17-memory-limits-test-plan.md
§6.2; ImeMemoryLeakInstrumentedTest writes `<test>.hprof.gz` on a failure or with
`-e memHeapDump 1`, and instrumented-full.yml uploads it as the `memory-heapdumps-*` artifact).
Pure Python 3 standard library, no install at run time: the HPROF reader below is a minimal one
for the Android 1.0.3 format (Debug.dumpHprofData / am dumpheap), including ART's extra root and
heap-info records. tools/hprof_analyzer.py is the shallow census; this one walks the graph.

Usage:
    python3 tools/hprof_retention.py dump.hprof[.gz] [--class FQCN ...] [--top 25]
    python3 tools/hprof_retention.py --self-test

For each instance of each --class (default tribixbite.cleverkeys.CleverKeysService) it prints:
  - whether it is the CURRENT one (held by a static field of its own class, e.g. `_instance`) or
    RETIRED;
  - its shortest STRONG path from a GC root, root type first (jni_global, java_frame, sticky_class,
    ...). Reference.referent edges are not strong and are skipped, as is the ART object header's
    `shadow$_klass_`;
then, for the retired instances together:
  - the bytes they retain (objects reachable from them that no root reaches without passing
    through one of them), and the classes that make up those bytes, largest first;
  - per instance, the bytes reachable from it inside that retained set, and its dominator tree
    two levels deep (retained bytes per field: what onDestroy should let go of).
Finally the largest classes of the app heap by shallow size (the census, for loops that retire
no service, e.g. B1 show/hide).

Sizes: an instance's size is the class dump's instance size; arrays are a 12-byte header plus their
elements (rounded up to 8). Image and zygote heap objects (pre-loaded, shared) are reachable but
never counted as retained.
"""

from __future__ import annotations

import argparse
import gzip
import io
import struct
import sys
from collections import defaultdict, deque
from typing import Dict, Iterator, List, Optional, Sequence, Set, Tuple

# Basic type -> byte size (2 = object, sized by the dump's id size).
BASIC_SIZES = {4: 1, 5: 2, 6: 4, 7: 8, 8: 1, 9: 2, 10: 4, 11: 8}
OBJECT = 2

# Heap-dump root sub-records: tag -> (name, bytes after the object id).
# The byte counts are in units resolved at parse time: "I" = one id, a number = that many bytes.
ROOT_RECORDS = {
    0xFF: ("unknown", ()),
    0x01: ("jni_global", ("I",)),
    0x02: ("jni_local", (4, 4)),
    0x03: ("java_frame", (4, 4)),
    0x04: ("native_stack", (4,)),
    0x05: ("sticky_class", ()),
    0x06: ("thread_block", (4,)),
    0x07: ("monitor_used", ()),
    0x08: ("thread_object", (4, 4)),
    0x89: ("interned_string", ()),
    0x8A: ("finalizing", ()),
    0x8B: ("debugger", ()),
    0x8C: ("reference_cleanup", ()),
    0x8D: ("vm_internal", ()),
    0x8E: ("jni_monitor", (4, 4)),
    0x90: ("unreachable", ()),
}
# Root types that do not keep anything alive in a live process: an `unreachable` root marks
# garbage ART had not collected when it dumped.
NON_ROOTS = {"unreachable"}

KIND_INSTANCE, KIND_OBJ_ARRAY, KIND_PRIM_ARRAY, KIND_CLASS = 0, 1, 2, 3
HEAP_NAMES = ("app", "image", "zygote", "other")
ARRAY_HEADER = 12

DEFAULT_CLASS = "tribixbite.cleverkeys.CleverKeysService"


class ClassInfo:
    """One CLASS_DUMP: name, super class, instance fields and the reference-typed statics."""

    __slots__ = ("cid", "name", "super_id", "instance_size", "fields", "static_refs", "_layout")

    def __init__(self, cid: int, super_id: int, instance_size: int,
                 fields: List[Tuple[str, int]], static_refs: List[Tuple[str, int]]):
        self.cid = cid
        self.name = "?"
        self.super_id = super_id
        self.instance_size = instance_size
        self.fields = fields
        self.static_refs = static_refs
        self._layout: Optional[List[Tuple[int, str, str]]] = None


class Heap:
    """A parsed HPROF: object index, classes, roots. Objects are decoded on demand from `buf`."""

    def __init__(self, data: bytes):
        self.buf = memoryview(data)
        self.id_size = 4
        self.strings: Dict[int, str] = {}
        self.class_names: Dict[int, str] = {}  # class object id -> name
        self.classes: Dict[int, ClassInfo] = {}
        # id -> (record position << 4) | (kind << 2) | heap index
        self.objects: Dict[int, int] = {}
        self.roots: Dict[int, str] = {}
        self._parse()

    # ── reading ───────────────────────────────────────────────────────────────────────────

    def _id(self, pos: int) -> int:
        if self.id_size == 4:
            return struct.unpack_from(">I", self.buf, pos)[0]
        return struct.unpack_from(">Q", self.buf, pos)[0]

    def _parse(self) -> None:
        buf = self.buf
        end_header = bytes(buf[:64]).index(b"\x00")
        version = bytes(buf[:end_header]).decode("latin1")
        if not version.startswith("JAVA PROFILE"):
            raise ValueError(f"not an HPROF file (header {version!r})")
        self.id_size = struct.unpack_from(">I", buf, end_header + 1)[0]
        pos = end_header + 1 + 4 + 8
        n = len(buf)
        while pos + 9 <= n:
            tag = buf[pos]
            length = struct.unpack_from(">I", buf, pos + 5)[0]
            body = pos + 9
            if tag == 0x01:  # STRING
                sid = self._id(body)
                self.strings[sid] = bytes(buf[body + self.id_size:body + length]).decode("utf-8", "replace")
            elif tag == 0x02:  # LOAD_CLASS: serial, class id, stack serial, name id
                cid = self._id(body + 4)
                self.class_names[cid] = self._id(body + 4 + self.id_size + 4)  # string id for now
            elif tag in (0x0C, 0x1C):  # HEAP_DUMP / HEAP_DUMP_SEGMENT
                self._parse_heap(body, body + length)
            pos = body + length
        for cid, sid in list(self.class_names.items()):
            self.class_names[cid] = self.strings.get(sid, f"class@{cid:x}").replace("/", ".")
        for cid, info in self.classes.items():
            info.name = self.class_names.get(cid, f"class@{cid:x}")

    def _parse_heap(self, pos: int, end: int) -> None:
        buf, ids = self.buf, self.id_size
        heap = 0
        objects, roots = self.objects, self.roots
        while pos < end:
            sub = buf[pos]
            pos += 1
            if sub in ROOT_RECORDS:
                name, extra = ROOT_RECORDS[sub]
                oid = self._id(pos)
                pos += ids + sum(ids if e == "I" else e for e in extra)
                if name not in NON_ROOTS and oid not in roots:
                    roots[oid] = name
            elif sub == 0xFE:  # HEAP_DUMP_INFO: heap type, name string id
                heap_name = self.strings.get(self._id(pos + 4), "")
                heap = HEAP_NAMES.index(heap_name) if heap_name in HEAP_NAMES[:3] else 3
                pos += 4 + ids
            elif sub == 0x20:  # CLASS_DUMP
                start = pos
                cid = self._id(pos)
                super_id = self._id(pos + ids + 4)
                pos += ids + 4 + 6 * ids
                instance_size = struct.unpack_from(">I", buf, pos)[0]
                pos += 4
                (cp,) = struct.unpack_from(">H", buf, pos)
                pos += 2
                for _ in range(cp):
                    t = buf[pos + 2]
                    pos += 3 + (ids if t == OBJECT else BASIC_SIZES[t])
                (statics,) = struct.unpack_from(">H", buf, pos)
                pos += 2
                static_refs = []
                for _ in range(statics):
                    sname = self._id(pos)
                    t = buf[pos + ids]
                    pos += ids + 1
                    if t == OBJECT:
                        value = self._id(pos)
                        if value:
                            static_refs.append((self.strings.get(sname, "?"), value))
                        pos += ids
                    else:
                        pos += BASIC_SIZES[t]
                (count,) = struct.unpack_from(">H", buf, pos)
                pos += 2
                fields = []
                for _ in range(count):
                    fields.append((self.strings.get(self._id(pos), "?"), buf[pos + ids]))
                    pos += ids + 1
                self.classes[cid] = ClassInfo(cid, super_id, instance_size, fields, static_refs)
                objects[cid] = (start << 4) | (KIND_CLASS << 2) | heap
            elif sub == 0x21:  # INSTANCE_DUMP: id, stack, class id, length, data
                objects[self._id(pos)] = (pos << 4) | (KIND_INSTANCE << 2) | heap
                length = struct.unpack_from(">I", buf, pos + 2 * ids + 4)[0]
                pos += 2 * ids + 8 + length
            elif sub == 0x22:  # OBJECT_ARRAY_DUMP: id, stack, count, array class id, ids
                objects[self._id(pos)] = (pos << 4) | (KIND_OBJ_ARRAY << 2) | heap
                count = struct.unpack_from(">I", buf, pos + ids + 4)[0]
                pos += 2 * ids + 8 + count * ids
            elif sub in (0x23, 0xC3):  # PRIMITIVE_ARRAY_DUMP / _NODATA: id, stack, count, type, data
                objects[self._id(pos)] = (pos << 4) | (KIND_PRIM_ARRAY << 2) | heap
                count = struct.unpack_from(">I", buf, pos + ids + 4)[0]
                t = buf[pos + ids + 8]
                pos += ids + 9 + (count * BASIC_SIZES[t] if sub == 0x23 else 0)
            else:
                raise ValueError(f"unknown heap sub-record 0x{sub:02x} at {pos - 1}")

    # ── objects ───────────────────────────────────────────────────────────────────────────

    def kind(self, oid: int) -> int:
        return (self.objects[oid] >> 2) & 3

    def heap_of(self, oid: int) -> str:
        return HEAP_NAMES[self.objects[oid] & 3]

    def class_of(self, oid: int) -> str:
        packed = self.objects.get(oid)
        if packed is None:
            return "?"
        pos, kind = packed >> 4, (packed >> 2) & 3
        ids = self.id_size
        if kind == KIND_INSTANCE:
            return self.class_names.get(self._id(pos + ids + 4), "?")
        if kind == KIND_OBJ_ARRAY:
            return self.class_names.get(self._id(pos + ids + 8), "Object[]")
        if kind == KIND_PRIM_ARRAY:
            t = self.buf[pos + ids + 8]
            return {4: "boolean[]", 5: "char[]", 6: "float[]", 7: "double[]", 8: "byte[]",
                    9: "short[]", 10: "int[]", 11: "long[]"}[t]
        return "java.lang.Class<" + self.classes[oid].name + ">"

    def size_of(self, oid: int) -> int:
        packed = self.objects[oid]
        pos, kind = packed >> 4, (packed >> 2) & 3
        ids = self.id_size
        if kind == KIND_INSTANCE:
            info = self.classes.get(self._id(pos + ids + 4))
            return info.instance_size if info else struct.unpack_from(">I", self.buf, pos + 2 * ids + 4)[0]
        count = struct.unpack_from(">I", self.buf, pos + ids + 4)[0]
        if kind == KIND_OBJ_ARRAY:
            return (ARRAY_HEADER + count * 4 + 7) & ~7  # ART compresses references to 4 bytes
        if kind == KIND_PRIM_ARRAY:
            return (ARRAY_HEADER + count * BASIC_SIZES[self.buf[pos + ids + 8]] + 7) & ~7
        info = self.classes[oid]
        return 64 + 4 * len(info.static_refs)

    def _layout(self, cid: int) -> List[Tuple[int, str, str]]:
        """Reference fields of an instance of `cid`: (byte offset in the instance data, declaring class, name)."""
        info = self.classes[cid]
        if info._layout is not None:
            return info._layout
        layout: List[Tuple[int, str, str]] = []
        offset = 0
        c: Optional[ClassInfo] = info
        while c is not None:
            for name, t in c.fields:
                if t == OBJECT:
                    layout.append((offset, c.name, name))
                    offset += self.id_size
                else:
                    offset += BASIC_SIZES[t]
            c = self.classes.get(c.super_id) if c.super_id else None
        info._layout = layout
        return layout

    def edges(self, oid: int) -> Iterator[Tuple[int, str]]:
        """The STRONG outgoing references of `oid`, with a label for printing."""
        packed = self.objects.get(oid)
        if packed is None:
            return
        pos, kind = packed >> 4, (packed >> 2) & 3
        ids = self.id_size
        if kind == KIND_INSTANCE:
            cid = self._id(pos + ids + 4)
            if cid not in self.classes:
                return
            data = pos + 2 * ids + 8
            for offset, declaring, name in self._layout(cid):
                if name == "shadow$_klass_" or (name == "referent" and declaring == "java.lang.ref.Reference"):
                    continue
                target = self._id(data + offset)
                if target:
                    yield target, name
        elif kind == KIND_OBJ_ARRAY:
            count = struct.unpack_from(">I", self.buf, pos + ids + 4)[0]
            base = pos + 2 * ids + 8
            for i in range(count):
                target = self._id(base + i * ids)
                if target:
                    yield target, f"[{i}]"
        elif kind == KIND_CLASS:
            info = self.classes[oid]
            for name, target in info.static_refs:
                yield target, f"static {name}"

    # ── graph walks ───────────────────────────────────────────────────────────────────────

    def shortest_paths(self, blocked: Set[int] = frozenset()) -> Dict[int, Tuple[int, str]]:
        """BFS from every root over strong edges, not entering `blocked`. Returns child -> (parent, label); roots map to (0, root type)."""
        parent: Dict[int, Tuple[int, str]] = {}
        queue: deque = deque()
        # Roots that are real program state first, so a path prefers them over sticky classes.
        order = {"jni_global": 0, "java_frame": 1, "jni_local": 1, "thread_object": 2, "native_stack": 2}
        for oid, rtype in sorted(self.roots.items(), key=lambda r: order.get(r[1], 5)):
            if oid in self.objects and oid not in blocked and oid not in parent:
                parent[oid] = (0, rtype)
                queue.append(oid)
        while queue:
            oid = queue.popleft()
            for target, label in self.edges(oid):
                if target not in parent and target not in blocked and target in self.objects:
                    parent[target] = (oid, label)
                    queue.append(target)
        return parent

    def reachable_from(self, starts: Sequence[int], excluded: Set[int] | Dict[int, object]) -> Set[int]:
        """Objects reachable from `starts` that are not in `excluded`."""
        seen: Set[int] = set()
        queue = deque(s for s in starts if s in self.objects)
        seen.update(queue)
        while queue:
            oid = queue.popleft()
            for target, _ in self.edges(oid):
                if target not in seen and target not in excluded and target in self.objects:
                    seen.add(target)
                    queue.append(target)
        return seen

    def instances_of(self, class_name: str) -> List[int]:
        cids = {cid for cid, info in self.classes.items() if info.name == class_name}
        ids = self.id_size
        out = []
        for oid, packed in self.objects.items():
            if (packed >> 2) & 3 == KIND_INSTANCE and self._id((packed >> 4) + ids + 4) in cids:
                out.append(oid)
        return sorted(out)


class Dominators:
    """Dominator tree of the subgraph `members` (plus `starts`), entered only through `starts`
    (Cooper, Harvey & Kennedy, "A Simple, Fast Dominance Algorithm"). Sizes count app-heap bytes."""

    def __init__(self, heap: Heap, starts: Sequence[int], members: Set[int]):
        self.heap = heap
        root = 0  # virtual root above every start
        order: List[int] = [root]
        index = {root: 0}
        preds: Dict[int, List[int]] = defaultdict(list)
        self.label: Dict[int, str] = {}
        # Iterative DFS for a reverse post-order.
        post: List[int] = []
        seen = {root}
        stack: List[Tuple[int, Iterator[Tuple[int, str]]]] = [(root, iter([(s, "(retired)") for s in starts]))]
        while stack:
            node, it = stack[-1]
            advanced = False
            for target, label in it:
                if target not in members:
                    continue
                preds[target].append(node)
                if target not in seen:
                    seen.add(target)
                    self.label.setdefault(target, label)
                    stack.append((target, heap.edges(target)))
                    advanced = True
                    break
            if not advanced:
                post.append(node)
                stack.pop()
        rpo = list(reversed(post))
        index = {n: i for i, n in enumerate(rpo)}
        idom: Dict[int, int] = {root: root}

        def intersect(a: int, b: int) -> int:
            while a != b:
                while index[a] > index[b]:
                    a = idom[a]
                while index[b] > index[a]:
                    b = idom[b]
            return a

        changed = True
        while changed:
            changed = False
            for node in rpo[1:]:
                new = None
                for p in preds[node]:
                    if p in idom:
                        new = p if new is None else intersect(p, new)
                if new is not None and idom.get(node) != new:
                    idom[node] = new
                    changed = True
        self.idom = idom
        kids: Dict[int, List[int]] = defaultdict(list)
        for node, parent in idom.items():
            if node != root:
                kids[parent].append(node)
        self.kids = kids
        # Retained size = own size + children's, in post-order (children before parents).
        retained: Dict[int, int] = {}
        for node in post:
            own = heap.size_of(node) if node != root and heap.heap_of(node) == "app" else 0
            retained[node] = own + sum(retained.get(c, 0) for c in kids.get(node, ()))
        self.retained = retained

    def children(self, node: int) -> List[Tuple[int, int]]:
        """Immediately dominated objects of `node`, largest retained size first."""
        return sorted(((c, self.retained.get(c, 0)) for c in self.kids.get(node, ())), key=lambda r: -r[1])


# ── report ──────────────────────────────────────────────────────────────────────────────────

def mib(n: int) -> str:
    return f"{n / 1048576:.2f} MiB"


def describe(heap: Heap, oid: int) -> str:
    return f"{heap.class_of(oid)}@{oid:x}"


def path_lines(heap: Heap, parent: Dict[int, Tuple[int, str]], oid: int) -> List[str]:
    chain = []
    cur = oid
    while cur:
        prev, label = parent[cur]
        chain.append((cur, label, prev == 0))
        cur = prev
    chain.reverse()
    lines = []
    for node, label, is_root in chain:
        lines.append(f"    [{label}] {describe(heap, node)}" if is_root else f"      .{label} -> {describe(heap, node)}")
    return lines


def class_histogram(heap: Heap, objs: Set[int], counted_heaps=("app",)) -> List[Tuple[str, int, int]]:
    by_class: Dict[str, List[int]] = defaultdict(lambda: [0, 0])
    for oid in objs:
        if heap.heap_of(oid) not in counted_heaps:
            continue
        entry = by_class[heap.class_of(oid)]
        entry[0] += 1
        entry[1] += heap.size_of(oid)
    return sorted(((c, n, b) for c, (n, b) in by_class.items()), key=lambda r: -r[2])


def report(heap: Heap, class_names: Sequence[str], top: int, out=sys.stdout) -> Dict[str, object]:
    """Prints the report; returns its key figures (used by --self-test)."""
    figures: Dict[str, object] = {}
    app = [o for o in heap.objects if heap.objects[o] & 3 == 0]
    print(f"objects: {len(heap.objects)} (app heap {len(app)}), roots: {len(heap.roots)}, id size {heap.id_size}", file=out)
    parent = heap.shortest_paths()
    for class_name in class_names:
        instances = heap.instances_of(class_name)
        print(f"\n== {class_name}: {len(instances)} instance(s)", file=out)
        statics = {}
        for info in heap.classes.values():
            if info.name == class_name:
                statics = {target: name for name, target in info.static_refs}
        retired = []
        for oid in instances:
            current = oid in statics
            state = f"CURRENT (static {statics[oid]})" if current else "RETIRED"
            if not current:
                retired.append(oid)
            print(f"\n  {describe(heap, oid)} {state}, shallow {heap.size_of(oid)} B", file=out)
            if oid in parent:
                print("\n".join(path_lines(heap, parent, oid)), file=out)
            else:
                print("    not strongly reachable (garbage the dump still held, or only weakly reachable)", file=out)
        figures[class_name] = {"instances": len(instances), "retired": len(retired)}
        strongly_retired = [o for o in retired if o in parent]
        if not strongly_retired:
            continue
        roots_of = defaultdict(int)
        for oid in strongly_retired:
            chain = path_lines(heap, parent, oid)
            roots_of[chain[0].strip()] += 1
        print(f"\n  roots of the {len(strongly_retired)} strongly reachable retired instance(s):", file=out)
        for root, count in sorted(roots_of.items(), key=lambda r: -r[1]):
            print(f"    {count} x {root}", file=out)
        without = heap.shortest_paths(blocked=set(strongly_retired))
        retained = heap.reachable_from(strongly_retired, without)
        hist = class_histogram(heap, retained)
        total = sum(b for _, _, b in hist)
        figures[class_name]["retained_bytes"] = total
        print(f"\n  retained by the retired instances together: {mib(total)} in {sum(n for _, n, _ in hist)} app-heap objects", file=out)
        for name, count, size in hist[:top]:
            print(f"    {size:>12,} B  {count:>8}  {name}", file=out)
        for oid in strongly_retired:
            own = heap.reachable_from([oid], without)
            own_bytes = sum(heap.size_of(o) for o in own if heap.heap_of(o) == "app")
            print(f"  reachable from {describe(heap, oid)} inside that set: {mib(own_bytes)}", file=out)
        # What inside that set each retired instance holds, as a dominator tree: an object's
        # retained size is everything only reachable through it. Printed two levels deep under
        # each instance, labelled with the field that leads there: what onDestroy should drop.
        dom = Dominators(heap, strongly_retired, retained)
        figures[class_name]["by_field"] = []
        for oid in strongly_retired:
            print(f"\n  dominator tree under {describe(heap, oid)} (retained bytes, app heap):", file=out)
            for child, size in dom.children(oid)[:top]:
                label = dom.label.get(child, "?")
                if oid == strongly_retired[0]:
                    figures[class_name]["by_field"].append((label, size))
                print(f"    {size:>12,} B  .{label} -> {describe(heap, child)}", file=out)
                for grandchild, gsize in dom.children(child)[:5]:
                    if gsize * 20 < size:
                        break
                    print(f"      {gsize:>12,} B  .{dom.label.get(grandchild, '?')} -> {describe(heap, grandchild)}", file=out)
    census = class_histogram(heap, set(app))
    print(f"\n== app heap census (shallow), top {top} of {len(census)} classes, total {mib(sum(b for _, _, b in census))}", file=out)
    for name, count, size in census[:top]:
        print(f"    {size:>12,} B  {count:>8}  {name}", file=out)
    return figures


def load(path: str) -> bytes:
    with open(path, "rb") as f:
        head = f.read(2)
    if head == b"\x1f\x8b":
        with gzip.open(path, "rb") as f:
            return f.read()
    with open(path, "rb") as f:
        return f.read()


# ── self-test: a synthetic dump with a known answer ─────────────────────────────────────────

def _synthetic() -> bytes:
    """A tiny HPROF: a JNI global holds a wrapper whose `mStrongRef` holds a retired service (with
    a 1,000-byte array it alone holds); a WeakReference to a second retired service (not strong);
    the service class's static `_instance` holds the current one; a sticky-class root."""
    ids = 4
    out = io.BytesIO()
    out.write(b"JAVA PROFILE 1.0.3\x00")
    out.write(struct.pack(">IQ", ids, 0))
    strings = {}

    def string(s: str) -> int:
        if s not in strings:
            sid = 0x1000 + len(strings)
            strings[s] = sid
            data = struct.pack(">I", sid) + s.encode()
            out.write(struct.pack(">BII", 0x01, 0, len(data)) + data)
        return strings[s]

    classes = {"java.lang.Object": 0x10, "java.lang.ref.Reference": 0x11, "java.lang.ref.WeakReference": 0x12,
               "tribixbite.cleverkeys.CleverKeysService": 0x13, "Wrapper": 0x14, "byte[]": 0x15, "app": None}
    string("app")
    for serial, (name, cid) in enumerate(classes.items()):
        if cid is None:
            continue
        data = struct.pack(">IIII", serial + 1, cid, 0, string(name.replace(".", "/")))
        out.write(struct.pack(">BII", 0x02, 0, len(data)) + data)
    field_names = {n: string(n) for n in ("referent", "mStrongRef", "payload", "_instance")}
    heap = io.BytesIO()
    heap.write(struct.pack(">BII", 0xFE, 0, string("app")))

    def class_dump(cid, super_id, size, statics, fields):
        heap.write(struct.pack(">BIII", 0x20, cid, 0, super_id) + b"\x00" * (5 * ids))
        heap.write(struct.pack(">IH", size, 0))
        heap.write(struct.pack(">H", len(statics)))
        for name, value in statics:
            heap.write(struct.pack(">IBI", field_names[name], OBJECT, value))
        heap.write(struct.pack(">H", len(fields)))
        for name in fields:
            heap.write(struct.pack(">IB", field_names[name], OBJECT))

    class_dump(0x10, 0, 8, [], [])
    class_dump(0x11, 0x10, 12, [], ["referent"])
    class_dump(0x12, 0x11, 12, [], [])
    class_dump(0x13, 0x10, 200, [("_instance", 0x301)], ["payload"])
    class_dump(0x14, 0x10, 16, [], ["mStrongRef"])

    def instance(oid, cid, refs):
        data = b"".join(struct.pack(">I", r) for r in refs)
        heap.write(struct.pack(">BIIII", 0x21, oid, 0, cid, len(data)) + data)

    instance(0x200, 0x14, [0x300])          # wrapper -> retired service A
    instance(0x300, 0x13, [0x400])          # service A -> its payload
    instance(0x301, 0x13, [0])              # current service
    instance(0x302, 0x13, [0x401])          # service B, only weakly held
    instance(0x500, 0x12, [0x302])          # WeakReference.referent -> B
    heap.write(struct.pack(">BIIIB", 0x23, 0x400, 0, 1000, 8) + b"\x00" * 1000)
    heap.write(struct.pack(">BIIIB", 0x23, 0x401, 0, 500, 8) + b"\x00" * 500)
    heap.write(struct.pack(">BII", 0x01, 0x200, 0x9999))   # JNI global -> wrapper
    heap.write(struct.pack(">BI", 0x05, 0x13))              # sticky class: the service class
    heap.write(struct.pack(">BIII", 0x03, 0x500, 1, 0))     # a frame holds the WeakReference
    body = heap.getvalue()
    out.write(struct.pack(">BII", 0x1C, 0, len(body)) + body)
    return out.getvalue()


def self_test() -> int:
    heap = Heap(_synthetic())
    text = io.StringIO()
    figures = report(heap, [DEFAULT_CLASS], top=5, out=text)
    output = text.getvalue()
    checks = [
        (figures[DEFAULT_CLASS]["instances"] == 3, "three service instances"),
        (figures[DEFAULT_CLASS]["retired"] == 2, "two retired (A strongly, B weakly)"),
        ("CURRENT (static _instance)" in output, "the static _instance one is current"),
        ("[jni_global] Wrapper@200" in output and ".mStrongRef -> tribixbite.cleverkeys.CleverKeysService@300" in output,
         "A's path is jni_global -> Wrapper.mStrongRef"),
        ("not strongly reachable" in output, "B (weak only) has no strong path"),
        (figures[DEFAULT_CLASS]["retained_bytes"] == 200 + ((12 + 1000 + 7) & ~7), "A retains itself + its 1,000-byte array"),
        (figures[DEFAULT_CLASS]["by_field"] == [("payload", (12 + 1000 + 7) & ~7)], "A's bytes are dominated through its `payload` field"),
    ]
    failed = [name for ok, name in checks if not ok]
    if failed:
        print(output)
        print("SELF-TEST FAILED: " + "; ".join(failed))
        return 1
    print(f"self-test ok ({len(checks)} checks)")
    return 0


def main(argv: Optional[Sequence[str]] = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0], formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("dump", nargs="?", help=".hprof or .hprof.gz")
    parser.add_argument("--class", dest="classes", action="append", help=f"class to explain (repeatable; default {DEFAULT_CLASS})")
    parser.add_argument("--top", type=int, default=25, help="rows of each class table (default 25)")
    parser.add_argument("--self-test", action="store_true", help="check the parser and walks on a synthetic dump")
    args = parser.parse_args(argv)
    if args.self_test:
        return self_test()
    if not args.dump:
        parser.error("a dump path is required (or --self-test)")
    heap = Heap(load(args.dump))
    report(heap, args.classes or [DEFAULT_CLASS], args.top)
    return 0


if __name__ == "__main__":
    sys.exit(main())
