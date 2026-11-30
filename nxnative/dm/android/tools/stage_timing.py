"""How long a build stage took and how many cores it kept busy: its wall seconds, its CPU seconds (this process and the children it has waited for, os.times;
the children are 0 where the system does not tell, as on Windows) and the cores busy (CPU / wall). One line when a stage ends, where the builder asks for it:
porter/pipeline.py says its stages' (the app's log) and writes them all into <build folder>/logs/timing.log; shader_vk.py prints its passes' (the porter passes
them on). A stage that raises is recorded too.
   stage timing: Vulkan shaders: wall 61.0 s, cpu 430.2 s, 7.1 of 8 cores busy, 8 workers"""
import os, time

CORES = os.cpu_count() or 1
START = time.monotonic()   # a port's total runs from here
RECORDS = []   # (label, name, wall, cpu, workers) per stage, and the lines noted as they came


def cpu_seconds():
    t = os.times()
    return t.user + t.system + t.children_user + t.children_system


def text(label, name, wall, cpu, workers=None):
    busy = cpu / wall if wall > 0 else 0.0
    return (f'{label} timing: {name}: wall {wall:.1f} s, cpu {cpu:.1f} s, {busy:.1f} of {CORES} cores busy'
            + (f', {workers} workers' if workers else ''))


class Stage:
    """with Stage(name, out, workers, label): ... → the stage's line through out(text) and into RECORDS, also when the body raises"""

    def __init__(self, name, out=None, workers=None, label='stage'):
        self.name, self.out, self.workers, self.label = name, out or (lambda _: None), workers, label

    def __enter__(self):
        self.t0, self.c0 = time.monotonic(), cpu_seconds(); return self

    def __exit__(self, *exc):
        self.wall, self.cpu = time.monotonic() - self.t0, cpu_seconds() - self.c0
        RECORDS.append((self.label, self.name, self.wall, self.cpu, self.workers)); self.out(text(self.label, self.name, self.wall, self.cpu, self.workers))


def note(line):
    RECORDS.append(line)   # a line another process measured (shader_vk.py's), as it came


def summary():
    """[] when nothing was measured; else the port's total and its stages (wall seconds, in order), then every line measured"""
    if not RECORDS: return []
    stages = [r for r in RECORDS if isinstance(r, tuple)]
    return [f'port timing: total {time.monotonic() - START:.1f} s: ' + '; '.join(f'{r[1]} {r[2]:.1f} s' for r in stages)] + [
        r if isinstance(r, str) else text(*r) for r in RECORDS]
