"""Evaluates the query assistant on question sets and compares runs (spec171 P0).

usage:
  python scripts/qa/eval.py run <out.json> <group id> <token file> <set.json> [<set.json> ...] [--base URL]
  python scripts/qa/eval.py score <out.json>
  python scripts/qa/eval.py compare <before.json> <after.json>

Each question keeps the fields of run_caliber_set.py (id, q, kind, expect, alt) and may add
"cube": the Cube a correct answer reads. Scores per question:
  ok          the answer shows the expected numbers (run_caliber_set.grade)
  cube_ok     a successful query read the expected Cube (null when the question names none)
  refused     data queries the platform turned down (no query receipt came back)
  unverified  numbers in the answer found in no tool result (made up, or computed off the record)
  misread     refusals saying "several rows" (spec178: an empty period must not look like one)
  calls, secs model tool calls and wall time
"compare" exits 1 when accuracy drops or made-up numbers rise, so it can gate a change.
"""
import concurrent.futures as cf
import json
import os
import re
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import run_caliber_set as runner  # noqa: E402

RECEIPT = '[WREN_QUERY_RECEIPT]'
DATA_QUERIES = {'query_cube', 'run_sql'}
DATES = re.compile(r'20\d{2}\s*年|\d{1,2}\s*月\s*\d{1,2}\s*日|\d{4}-\d{2}-\d{2}|\b20\d{4,6}\b')
NUMBER = re.compile(r'(?<![\d.])\d+(?:\.\d+)?')


def arguments(call):
    raw = call.get('input')
    if isinstance(raw, dict):
        return raw
    try:
        return json.loads(raw or '{}')
    except ValueError:
        return {}


def plain(text):
    return (text or '').replace(',', '').replace('，', '')


RESULT_NUMBER = re.compile(r'-?\d+(?:\.\d+)?(?:[eE][+-]?\d+)?')
# A file name such as 12e4567ab is not scientific notation.
SHOWN = re.compile(r'(?<![\d.])(\d+(?:\.(\d+))?)(?:[eE]([+-]?\d{1,2})(?![\dA-Za-z]))?\s*(万|亿|%)?')


GROUPED = re.compile(r'(?<![\d.,])\d{1,3}(?:,\d{3})+(?:\.\d+)?(?![\d])')


def values(text):
    """Every number a tool result holds: JSON values (commas separate them), scientific notation,
    and figures written with thousands separators."""
    text = text or ''
    out = set()
    for m in GROUPED.finditer(text):
        out.add(float(m.group(0).replace(',', '')))
    for m in RESULT_NUMBER.finditer(text):
        try:
            out.add(float(m.group(0)))
        except ValueError:
            pass
    return out


def backed(shown, decimals, unit, seen):
    """Whether a shown figure is some result value at the precision it is shown with: as written
    (a value stored in 万 already), scaled by its unit, or a ratio shown as a percentage."""
    half = 0.5 / 10 ** decimals + 1e-9
    pairs = [(shown, half)]
    if unit in ('万', '亿'):
        scale = 1e4 if unit == '万' else 1e8
        pairs.append((shown * scale, half * scale))
    if unit == '%':
        pairs.append((shown / 100, half / 100))
    return any(abs(abs(v) - c) <= tol for v in seen for c, tol in pairs)


def unverified(r):
    """Figures of four or more digits the answer shows that no tool result holds."""
    seen = set()
    for c in r['calls']:
        seen |= values(c.get('result'))
    asked = plain(r['q'])
    out = []
    for m in SHOWN.finditer(DATES.sub(' ', plain(r['answer']))):
        n, decimals, exp, unit = m.group(1), len(m.group(2) or ''), m.group(3), m.group(4)
        if len(n.replace('.', '')) < 4 or n in asked:
            continue
        shown = float(n) * (10 ** int(exp) if exp else 1)
        if exp:
            decimals = max(0, decimals - int(exp))
        if not backed(shown, decimals, unit, seen):
            out.append(m.group(0).strip())
    return out


def score(r):
    r['ok'] = runner.grade(r)
    queries = [c for c in r['calls'] if c['name'] in DATA_QUERIES]
    r['refused'] = sum(1 for c in queries if RECEIPT not in (c.get('result') or ''))
    r['misread'] = sum('对应了多行' in (c.get('result') or '') for c in queries)
    want = r.get('cube')
    r['cube_ok'] = None if not want else any(
        c['name'] == 'query_cube' and arguments(c).get('cube') == want and RECEIPT in (c.get('result') or '')
        for c in queries)
    r['unverified'] = unverified(r)
    r['calls_n'] = len(r['calls'])
    return r


def summary(results):
    n = len(results)
    cubes = [r for r in results if r['cube_ok'] is not None]
    secs = sorted(r['secs'] for r in results)
    return {
        'questions': n,
        'correct': sum(r['ok'] for r in results),
        'cube_correct': f"{sum(r['cube_ok'] for r in cubes)}/{len(cubes)}",
        'refused_queries': sum(r['refused'] for r in results),
        'questions_refused': sum(1 for r in results if r['refused']),
        'unverified_numbers': sum(len(r['unverified']) for r in results),
        'misread_empty': sum(r['misread'] for r in results),
        'calls_per_question': round(sum(r['calls_n'] for r in results) / n, 2) if n else 0,
        'median_secs': secs[n // 2] if n else 0,
    }


def report(results):
    s = summary(results)
    print(json.dumps(s, ensure_ascii=False))
    for r in results:
        flags = []
        if not r['ok']:
            flags.append('WRONG')
        if r['cube_ok'] is False:
            flags.append('CUBE')
        if r['refused']:
            flags.append(f"REFUSED×{r['refused']}")
        if r['unverified']:
            flags.append('UNVERIFIED ' + ','.join(r['unverified'][:5]))
        if flags:
            print(' '.join(flags), '|', r['id'], '|', (r['error'] or r['answer'][:120]).replace('\n', ' '))
    return s


def run(argv):
    base = None
    if '--base' in argv:
        i = argv.index('--base')
        base = argv[i + 1]
        argv = argv[:i] + argv[i + 2:]
    out, group, token, sets = argv[0], argv[1], argv[2], argv[3:]
    runner.configure(group, token, base)
    items = [item for path in sets for item in json.load(open(path, encoding='utf-8'))]
    with cf.ThreadPoolExecutor(3) as ex:
        results = list(ex.map(runner.ask, items))
    # Kept before scoring: a scoring error must not lose the answers.
    json.dump(results, open(out, 'w', encoding='utf-8'), ensure_ascii=False, indent=1)
    results = [score(r) for r in results]
    json.dump(results, open(out, 'w', encoding='utf-8'), ensure_ascii=False, indent=1)
    report(results)


def compare(before_path, after_path):
    before = {r['id']: score(r) for r in json.load(open(before_path, encoding='utf-8'))}
    after = [score(r) for r in json.load(open(after_path, encoding='utf-8'))]
    a, b = summary(after), summary(list(before.values()))
    for key in a:
        if a[key] != b[key]:
            print(f'{key}: {b[key]} -> {a[key]}')
    for r in after:
        old = before.get(r['id'])
        if old and old['ok'] != r['ok']:
            print('FIXED' if r['ok'] else 'BROKE', '|', r['id'])
    worse = a['correct'] < b['correct'] or a['unverified_numbers'] > b['unverified_numbers']
    sys.exit(1 if worse else 0)


if __name__ == '__main__':
    command, rest = sys.argv[1], sys.argv[2:]
    if command == 'run':
        run(rest)
    elif command == 'score':
        results = [score(r) for r in json.load(open(rest[0], encoding='utf-8'))]
        json.dump(results, open(rest[0], 'w', encoding='utf-8'), ensure_ascii=False, indent=1)
        report(results)
    elif command == 'compare':
        compare(rest[0], rest[1])
    else:
        sys.exit(__doc__)
