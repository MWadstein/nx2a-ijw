#!/usr/bin/env python3
"""Build the C# tools for the phone (linux-arm64) and put them in the app's assets.

nx_extract is the C# tool that reads the NCAs and merges the patches, and dmsh_xlate the shader translator
(the games' Maxwell shaders to SPIR-V). The phone's .NET SDK cannot build either: its globalization mode (no ICU
in the rootfs) makes the SDK itself crash, a restore needs the network (the LibHac package, the translator's own
packages), and reading the NuGet settings never ends. So both are built here, for linux-arm64, and shipped in the
APK: the phone only runs them (the .NET runtime, which works with the invariant mode).

    python3 build_nx_extract.py [--out <dir>] [--sdk <dotnet>]

The output is what `dotnet publish -r linux-arm64 --self-contained false` makes: the apphost, the assembly,
LibHac.dll and the runtime config. The phone's porter uses nx_extract as it is (NX2A_NX_EXTRACT) and the
translator as it is (the tool tree's tools/dmsh_xlate, which the porter's shader stage looks for).
"""
import argparse, os, shutil, subprocess, sys
from pathlib import Path

REPO = Path(__file__).resolve().parent.parent.parent
DEFAULT_OUT = Path(__file__).resolve().parent / '.cache' / 'assets' / 'tool' / 'tools' / 'nx_extract'


def configured_sdk():
    """The SDK the player's own settings name: `python -m porter tools --download` puts one in the toolchains folder
    and records it there, so a machine set up that way needs no DOTNET= in front of every build"""
    try:
        sys.path.insert(0, str(REPO))
        from porter.config import load
        return load().get('dotnet', '')
    except Exception:
        return ''


def invariant_runtime(out):
    """The phone has no ICU: .NET 9+ needs the invariant mode declared in the runtime config."""
    import json
    for rc in Path(out).parent.glob('*/' + '*.runtimeconfig.json'):
        d = json.loads(rc.read_text())
        props = d.setdefault('runtimeOptions', {}).setdefault('configProperties', {})
        props['System.Globalization.Invariant'] = True
        rc.write_text(json.dumps(d, indent=2))


def copy_prebuilt(src, out):
    """Reuse linux-arm64 tools from NX2A_CSHARP_PREBUILT when no SDK is installed.

    The cache is outside the assets tree, which build_assets.py clears on every build. An explicit
    environment variable keeps stale tools from being picked up silently when the sources change.
    """
    for name, exe in (('nx_extract', 'nx_extract'), ('dmsh_xlate', 'dmsh_xlate')):
        source = Path(src) / name
        target = Path(out) if name == 'nx_extract' else Path(out).parent / name
        if not (source / exe).is_file():
            return False
        shutil.rmtree(target, ignore_errors=True)
        shutil.copytree(source, target)
        (target / exe).chmod(0o755)
        print(f'>> {name} from {source} (no .NET SDK needed)')
    return True


def apphost(out: Path, name: str, runtime: str) -> Path | None:
    """Find a published apphost by target RID, not the build host OS."""
    primary = out / (f'{name}.exe' if runtime.startswith('win-') else name)
    if primary.exists():
        return primary
    alternate = out / (name if primary.suffix else f'{name}.exe')
    return alternate if alternate.exists() else None


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--out', default=str(DEFAULT_OUT))
    ap.add_argument('--sdk', default=os.environ.get('DOTNET') or configured_sdk() or str(Path.home() / '.dotnet' / 'dotnet'))
    ap.add_argument('--runtime', default='linux-arm64')
    a = ap.parse_args()
    out = Path(a.out)
    dotnet = a.sdk
    if not Path(dotnet).is_file():
        prebuilt = os.environ.get('NX2A_CSHARP_PREBUILT', '')
        if prebuilt and copy_prebuilt(prebuilt, out):
            invariant_runtime(out)
            return 0
        print(f'>> the .NET SDK is missing: {dotnet} (install it with dot.net, or set DOTNET=/path/to/dotnet, or '
              '`python -m porter tools --download` which records it in the player settings; NX2A_CSHARP_PREBUILT=/path/to/tools '
              'reuses tools built elsewhere)')
        return 1
    # nx_extract (the extractor) and the shader translator (dmsh_xlate): the phone runs both, it builds neither
    for name, project in (('nx_extract', REPO / 'nxnative' / 'dm' / 'tools' / 'nx_extract'),
                          ('dmsh_xlate', REPO / 'nxnative' / 'dm' / 'gfx' / 'tools' / 'dmsh_xlate')):
        out = Path(a.out) if name == 'nx_extract' else Path(a.out).parent / name
        print(f'>> {name} for {a.runtime} (the phone ships it)')
        shutil.rmtree(out, ignore_errors=True)
        out.mkdir(parents=True, exist_ok=True)
        r = subprocess.run([dotnet, 'publish', str(project), '-c', 'Release', '-r', a.runtime,
                            '--self-contained', 'false', '-o', str(out), '-v', 'quiet', '-nologo'],
                           capture_output=True, text=True)
        if r.returncode:
            print(r.stdout[-4000:])
            print(r.stderr[-4000:])
            return r.returncode
        for f in sorted(out.iterdir()):
            if f.is_file():
                print(f'   {f.name:40} {f.stat().st_size / 1024:8.0f} KB')
        exe = apphost(out, name, a.runtime)
        if exe is None:
            print(f'>> no executable in {out}')
            return 1
        # the apphost is a Linux program: it has to be executable (the phone cannot exec a 0644 file)
        exe.chmod(0o755)
    invariant_runtime(out)
    # The environment travels in one archive, and a tar carries the permissions with the files: the tools keep
    # the mode they have here (the executable one above).
    return 0


if __name__ == '__main__':
    sys.exit(main())
