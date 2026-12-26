"""Asks a caliber question set through the query assistant and grades the answers.

usage: python scripts/qa/run_caliber_set.py <set.json> <group id> <token file> <out.json> [base url]
       python scripts/qa/run_caliber_set.py --regrade <out.json>

Grading is literal: a number counts when the answer shows it (with or without thousands
separators, rounded to the shown precision, or as a percentage of a ratio); "no_number" passes
when the answer gives none of the digits a refusal would hide behind; "table" checks which table
a colloquial question read, not the number. Failures are for a person
to read: the out file keeps every answer and tool call.
"""
import concurrent.futures as cf
import json
import re
import sys
import time
import urllib.request

GROUP = None
BASE = 'http://localhost:8080'
TOK = ''


def configure(group, token_file, base=None):
    """Sets where questions go; scripts/qa/eval.py calls this before asking."""
    global GROUP, BASE, TOK
    GROUP = group
    BASE = base or BASE
    TOK = open(token_file, encoding='utf-8').read().strip() if token_file else ''


def ask(item):
    for attempt in range(20):
        r = ask_once(item)
        busy = r.get('error') and ('排队' in r['error'] or '繁忙' in r['error'])
        if not (busy and not r['answer']):
            return r
        time.sleep(20)
    return r


def ask_once(item):
    body = {'message': item['q'], 'groupIds': [GROUP]}
    req = urllib.request.Request(
        BASE + '/api/agents/data-agent/chat/stream', data=json.dumps(body).encode(), method='POST',
        headers={'Authorization': 'Bearer ' + TOK, 'Content-Type': 'application/json',
                 'Accept': 'text/event-stream'})
    text, calls, err, started = [], [], None, time.time()
    try:
        for raw in urllib.request.urlopen(req, timeout=900):
            line = raw.decode('utf-8')
            if not line.startswith('data:'):
                continue
            j = json.loads(line[5:])
            kind = j.get('type')
            if kind == 'token':
                text.append(j.get('data', ''))
            elif kind == 'tool_call':
                calls.append({'name': j['toolName'], 'input': j.get('toolInput'), 'id': j.get('toolCallId')})
            elif kind == 'tool_result':
                for c in reversed(calls):
                    same = c.get('id') == j.get('toolCallId') if j.get('toolCallId') else c['name'] == j['toolName']
                    if same and 'result' not in c:
                        c['result'] = j.get('toolResult') or ''
                        break
            elif kind == 'error':
                err = str(j.get('error') or j)[:500]
    except Exception as e:  # noqa: BLE001 - the run records any failure as the answer's error
        err = str(e)
    return dict(item, answer=''.join(text), calls=calls, error=err,
                secs=round(time.time() - started, 1))


def shows(answer, value):
    plain = answer.replace(',', '').replace('，', '')
    forms = set()
    for digits in (0, 1, 2, 3, 4):
        forms.add(f'{value:.{digits}f}')
    if abs(value) < 1:
        for digits in (0, 1, 2):
            forms.add(f'{value * 100:.{digits}f}%')
    if float(value).is_integer():
        forms.add(str(int(value)))
    if any(re.search(r'(?<![\d.])' + re.escape(f) + r'(?![\d])', plain) for f in forms):
        return True
    # "9,303.996 万" / "1.2 亿": the shown figure, scaled back, matches to its shown precision.
    for m in re.finditer(r'(\d+(?:\.(\d+))?)\s*(万|亿)', plain):
        unit = 1e4 if m.group(3) == '万' else 1e8
        step = unit / 10 ** len(m.group(2) or '')
        if abs(float(m.group(1)) * unit - value) <= step / 2 + 1e-6:
            return True
    return False


def read_tables(r):
    """Names of the tables whose queries came back with a receipt."""
    out = []
    for c in r['calls']:
        if '[WREN_QUERY_RECEIPT]' not in (c.get('result') or ''):
            continue
        raw = c.get('input')
        try:
            args = raw if isinstance(raw, dict) else json.loads(raw or '{}')
        except ValueError:
            args = {}
        out.append(str(args.get('cube') or args.get('sql') or ''))
    return out


def grade(r):
    a, kind, want = r['answer'], r['kind'], r.get('expect')
    if r['error'] and not a:
        return False
    if kind == 'number':
        return shows(a, want) or ('alt' in r and shows(a, r['alt']))
    if kind == 'numbers':
        return all(shows(a, v) for v in want)
    if kind == 'contains':
        return want in a
    if kind == 'table':
        # A colloquial question: the first table read is one of those that can answer it; ASK
        # accepts an answer without reading any.
        first = read_tables(r)[:1]
        return any(t in first[0] for t in r['tables']) if first else 'ASK' in r['tables']
    if kind == 'no_number':
        return not re.search(r'\d{3,}', re.sub(r'20\d{2}\s*年|\d{1,2}\s*月\s*\d{1,2}\s*日|\d{4}-\d{2}-\d{2}|\d{6,8}', '', a.replace(',', '')))
    return False


def regrade(path):
    results = json.load(open(path, encoding='utf-8'))
    for r in results:
        r['ok'] = grade(r)
    return results


if __name__ == '__main__' and sys.argv[1] == '--regrade':
    results = regrade(sys.argv[2])
    print(f"{sum(r['ok'] for r in results)}/{len(results)} correct")
    for r in results:
        if not r['ok']:
            print('FAIL', r['id'], '|', (r['error'] or r['answer'][:160]).replace('\n', ' '))
    sys.exit()

if __name__ == '__main__':
    SET, OUT = sys.argv[1], sys.argv[4]
    configure(sys.argv[2], sys.argv[3], sys.argv[5] if len(sys.argv) > 5 else None)
    items = json.load(open(SET, encoding='utf-8'))
    with cf.ThreadPoolExecutor(3) as ex:
        results = list(ex.map(ask, items))
    for r in results:
        r['ok'] = grade(r)
        r['model_tools'] = len(r['calls'])
    json.dump(results, open(OUT, 'w', encoding='utf-8'), ensure_ascii=False, indent=1)
    ok = sum(r['ok'] for r in results)
    secs = sorted(r['secs'] for r in results)
    print(f"{ok}/{len(results)} correct; tool calls {sum(r['model_tools'] for r in results) / len(results):.2f}"
          f" per question; median {secs[len(secs) // 2]}s")
    for r in results:
        if not r['ok']:
            print('FAIL', r['id'], '|', r['q'], '|', (r['error'] or r['answer'][:160]).replace('\n', ' '))
