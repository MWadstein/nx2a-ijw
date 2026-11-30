# The device's free memory, and how many translation workers it can afford.
#
# The shader translation stage cuts the shaders into batches and runs one translation process per batch: as many as the device has cores.
# Each of those processes holds the .NET runtime and its own batch, so a phone with little memory free runs out of it and the system
# kills the build (the player sees the port interrupted, with nothing to read). The number of processes therefore follows the memory
# the device has free when the stage starts: plenty of it -> one per core (as before), little of it -> fewer, so the build finishes.
#
# The rules live here, apart from the pipeline, so they can be tested without a device: reading the memory is one function, deciding
# the number is another.
import os


def _mb(name, default):
    """A budget in MB from the environment (a number of MB), or the default when it is unset or not a number"""
    try:
        return int(os.environ.get(name, '') or default)
    except ValueError:
        return default


WORKER_MB = _mb('NX2A_MEM_WORKER_MB', 600)    # MB one translation process needs: its runtime and its batch's work
RESERVE_MB = _mb('NX2A_MEM_RESERVE_MB', 800)  # MB kept free for the app, the porter and the system
FLOOR_MB = _mb('NX2A_MEM_FLOOR_MB', 1024)     # MB below which the translation has no room to run at all
MIN_JOBS = 1        # the fewest processes the stage runs with
FORCED_JOBS = 2    # the low-memory mode's ceiling (--low-mem)


def available_mb(path='/proc/meminfo'):
    """The device's free memory in MB (Linux: /proc/meminfo's MemAvailable; None where there is no /proc: a Mac, a Windows)"""
    try:
        with open(path) as f:
            for ln in f:
                if ln.startswith('MemAvailable:'):
                    return int(ln.split()[1]) / 1024
    except OSError:
        pass
    return None


def jobs(avail_mb, cpus, forced=False, worker_mb=None, reserve_mb=None, floor_mb=None):
    """The translation workers to run: as many as the free memory affords, at most one per core.
    avail_mb None (no /proc: a desktop machine) -> one per core, as before.
    0 when the free memory does not even afford one: the caller stops with a clear error instead of being killed.
    forced: the low-memory mode's ceiling."""
    worker_mb = WORKER_MB if worker_mb is None else worker_mb
    reserve_mb = RESERVE_MB if reserve_mb is None else reserve_mb
    floor_mb = FLOOR_MB if floor_mb is None else floor_mb
    if avail_mb is None:
        n = cpus
    elif avail_mb < floor_mb:
        return 0
    else:
        n = max(MIN_JOBS, int((avail_mb - reserve_mb) // worker_mb))
    n = min(n, cpus)
    return min(n, FORCED_JOBS) if forced else n


def basis(avail_mb, forced):
    """What the number of workers was decided on, for the log: the player reads why the build is slow"""
    if forced: return 'forced low (--low-mem)'
    if avail_mb is None: return 'one per core (the device reports no memory)'
    return 'what the free memory affords'


# The page cache of the big files the port reads is memory the phone does not have: read once and never again, they stay in the cache until the system
# needs the room, and the stage that needs it is the same build (the split's packs, then the translation). Telling the kernel to let them go costs a disk
# read only if something reads them again — which the pipeline calls only when nothing will.
def drop_fd(fd, start=0, length=0):
    """Give back a file's page cache (posix_fadvise DONTNEED; length 0: to the end, and the range is widened to whole pages, which is all the call takes):
    False where the system has no such call (macOS, Windows) or refuses it"""
    adv = getattr(os, 'posix_fadvise', None)
    if adv is None: return False
    if length:   # whole pages: a partial one would be left in place (or refused)
        page = 4096; first = start - start % page
        length = (start + length + page - 1) // page * page - first; start = first
    try: adv(fd, start, length, os.POSIX_FADV_DONTNEED); return True
    except OSError: return False


def drop_cache(*paths, min_mb=64):
    """Give back the page cache of files the port has finished reading (a folder: its files, recursively), skipping files under min_mb: a small file may be read again
    for nothing, a big archive re-read costs the disk. → how many files were advised (0 on a desktop, where nothing is short of memory and the cache is wanted)"""
    if getattr(os, 'posix_fadvise', None) is None: return 0
    floor, n = min_mb << 20, 0
    for root in paths:
        files = [root] if os.path.isfile(root) else (os.path.join(d, f) for d, _, fs in os.walk(root) for f in fs)
        for p in files:
            try:
                if os.path.getsize(p) < floor: continue
                with open(p, 'rb') as f: n += drop_fd(f.fileno())
            except OSError: continue
    return n
