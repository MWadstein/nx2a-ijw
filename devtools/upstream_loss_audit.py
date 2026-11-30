#!/usr/bin/env python3
"""What a merge dropped from our line, read before the merge is committed.

A sync merges the upstream whole and puts ours back on the paths of its own worlds
(`devtools/upstream_conflict_surface.py`), but a file both sides changed is resolved by
hand, and a feature of ours can disappear there without anyone noticing: the 2026-11-29
sweep took upstream's shader progress lines out of `shader_vk.py` and `porter/pipeline.py`
and dropped ours from the same files, and nothing said so.

This script reads the merge the other way round: the lines our line added since the merge
base, and whether the merge result still has them.

    python3 devtools/upstream_loss_audit.py                          # HEAD is a merge commit
    python3 devtools/upstream_loss_audit.py --result 6b5236129        # that merge
    python3 devtools/upstream_loss_audit.py --base 7cd66c368 --ours 6b5236129^1 --result 6b5236129
    python3 devtools/upstream_loss_audit.py --named body.txt          # the removals the merge names
    python3 devtools/upstream_loss_audit.py --out lost.txt            # every dropped line

    --base, --ours, --result  the three commits; without them, derived from --result
                              (default HEAD) when it is a merge: ours is its first parent,
                              base is the merge base of its two parents
    --named <file>            the removals the merge intends, one `<path>[: <reason>]` per
                              line (blank lines and # comments ignored; a copied markdown
                              bullet or a `backticked` path is read as well)
    --out <file>              every dropped line, as `<path>: <line>`

A line counts as ours when it is at least 12 characters long (whitespace collapsed) and the
merge base does not have it. A line counts as dropped when the result no longer has it in
the same file. The exit status is 1 while a file with dropped lines is not named: a merge
that drops our work has to say so, in its body and in docs/UPSTREAM_SYNC.md.

The 2026-11-29 sweep, as a worked example: 62,841 dropped lines in 23 files, 62,614 of them
`nxnative/dm/games/0100D5B026844000/shader_map.tsv` (the Silver Pines version switch).
"""
import argparse
import re
import subprocess
import sys
from pathlib import Path

REPO = Path(__file__).resolve().parent.parent

# A shorter line is a brace, a label, a one-word row: not worth a decision.
MIN_CHARS = 12

# The files a merge is expected to rewrite wholesale, listed apart so a real loss is not
# buried among them. They still need a name: a profile that switched version is a decision.
GROUPS = (
    ('profile tables', re.compile(r'^nxnative/dm/games/[^/]+/shader_[^/]+\.tsv$')),
    ('generated docs', re.compile(r'^(docs/PORT_CHECKLIST\.md|README\.md|README\.zh\.md)$')),
)


def group(path: str) -> str:
    for name, pattern in GROUPS:
        if pattern.match(path):
            return f'  [{name}]'
    return ''


def git(repo: Path, *args: str) -> str:
    r = subprocess.run(['git', '-C', str(repo), *args], capture_output=True, text=True,
                       encoding='utf-8', errors='replace')
    if r.returncode != 0:
        raise SystemExit(f'error: git {" ".join(args)} failed:\n{r.stderr.strip()}')
    return r.stdout


def git_ok(repo: Path, *args: str) -> bool:
    return subprocess.run(['git', '-C', str(repo), *args], capture_output=True).returncode == 0


def norm(line: str) -> str:
    return ' '.join(line.split())


def added_lines(repo: Path, base: str, ours: str) -> dict:
    """{path: [line, ...]}: the lines our line added since the base, normalized and deduped."""
    out, cur = {}, None
    for line in git(repo, 'diff', '--no-renames', '--no-color', '--no-ext-diff', '-U0', base, ours).splitlines():
        if line.startswith('+++ '):
            name = line[4:].strip()
            cur = name[2:] if name.startswith('b/') else None   # /dev/null: a deleted file
            continue
        if cur is None or not line.startswith('+') or line.startswith('+++') or line.startswith('@@'):
            continue
        text = norm(line[1:])
        if len(text) >= MIN_CHARS:
            out.setdefault(cur, []).append(text)
    return {path: list(dict.fromkeys(lines)) for path, lines in out.items()}


def texts(repo: Path, specs: list) -> dict:
    """{spec: text or None}, every blob in one git call (a merge walks a thousand files)."""
    if not specs:
        return {}
    r = subprocess.run(['git', '-C', str(repo), 'cat-file', '--batch'],
                       input=('\n'.join(specs) + '\n').encode('utf-8'), capture_output=True)
    data, out, i = r.stdout, {}, 0
    for spec in specs:
        nl = data.find(b'\n', i)
        if nl < 0:
            out[spec] = None
            continue
        head = data[i:nl].split()
        i = nl + 1
        if len(head) == 3 and head[2].isdigit():   # <oid> <type> <size>, then the bytes
            size = int(head[2])
            out[spec] = data[i:i + size].decode('utf-8', 'replace')
            i += size + 1
        else:                                      # "<spec> missing": ours has it, the result not
            out[spec] = None
    return out


def named_paths(path: Path) -> dict:
    """{path: reason} from a merge body's removals, or a plain list of paths."""
    if not path.exists():
        raise SystemExit(f'error: no such file: {path}')
    out = {}
    for line in path.read_text(encoding='utf-8').splitlines():
        line = line.replace('`', '').strip()
        if not line or line.startswith('#'):
            continue
        line = re.sub(r'^[-*>]\s+', '', line)
        path_part, _, reason = line.partition(': ')
        out[path_part.strip()] = reason.strip()
    return out


def audit(repo: Path, base: str, ours: str, result: str) -> dict:
    added = added_lines(repo, base, ours)
    specs = [f'{result}:{path}' for path in sorted(added)]
    blobs = texts(repo, specs)
    dropped, binary = {}, []
    for path, lines in added.items():
        text = blobs.get(f'{result}:{path}')
        if text is None:
            dropped[path] = lines
            continue
        if '\0' in text:
            binary.append(path)
            continue
        have = {norm(line) for line in text.splitlines()}
        lost = [line for line in lines if line not in have]
        if lost:
            dropped[path] = lost
    return {
        'base': base, 'ours': ours, 'result': result,
        'files': len(added), 'lines': sum(len(v) for v in added.values()),
        'dropped': dropped, 'binary': binary,
    }


def derive(repo: Path, result: str):
    """(base, ours) of a merge commit: its first parent, and the two parents' merge base."""
    parents = git(repo, 'rev-list', '--parents', '-n1', result).split()
    if len(parents) < 3:
        raise SystemExit(f'error: {result} is not a merge commit: give --base and --ours')
    ours = parents[1]
    return git(repo, 'merge-base', parents[1], parents[2]).strip(), ours


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('--repo', default=str(REPO), help='the checkout to look at')
    ap.add_argument('--result', default='HEAD', help='the merge (default: HEAD)')
    ap.add_argument('--base', help='the merge base (default: derived from the merge)')
    ap.add_argument('--ours', help='our side, the merge\'s first parent (default: derived)')
    ap.add_argument('--named', type=Path, help='the removals the merge names')
    ap.add_argument('--out', type=Path, help='write every dropped line here')
    args = ap.parse_args()

    repo = Path(args.repo)
    result = git(repo, 'rev-parse', args.result).strip()
    base, ours = args.base, args.ours
    if not base or not ours:
        base, ours = derive(repo, result)
    base, ours = git(repo, 'rev-parse', base).strip(), git(repo, 'rev-parse', ours).strip()

    found = audit(repo, base, ours, result)
    named = named_paths(args.named) if args.named else {}
    dropped = found['dropped']
    unnamed = {path: lines for path, lines in dropped.items() if path not in named}

    if args.out:
        with args.out.open('w', encoding='utf-8') as f:
            for path in sorted(dropped):
                for line in dropped[path]:
                    f.write(f'{path}: {line}\n')

    print(f'the merge result against our line: base {base[:9]}, ours {ours[:9]}, result {result[:9]}')
    print(f'  our line added {found["lines"]:,} line(s) in {found["files"]:,} file(s); '
          f'the result dropped {sum(len(v) for v in dropped.values()):,} of them in {len(dropped)} file(s)')
    if found['binary']:
        print(f'  ({len(found["binary"])} binary file(s) not read)')
    if not dropped:
        print('  nothing dropped')
        return 0
    print(f'  named in the merge body: {len(dropped) - len(unnamed)} of {len(dropped)}')
    for path in sorted(dropped):
        reason = named.get(path, '')
        mark = 'named  ' if reason else '[RED]  '
        print(f'    {mark}{path}  {len(dropped[path]):,} line(s){group(path)}'
              + (f'  ({reason})' if reason else ''))
    if unnamed:
        print()
        print('  name each removal in the merge body as `<path>: <reason>`, and pass the same')
        print('  list here with --named; a sync that drops our work has to say so.')
        return 1
    return 0


if __name__ == '__main__':
    sys.exit(main())
