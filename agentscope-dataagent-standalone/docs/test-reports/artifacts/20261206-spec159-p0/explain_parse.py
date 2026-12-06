import json, sys
# Walk MySQL EXPLAIN FORMAT=JSON; report physical tables (not derived/materialized aliases).
plan = json.load(open(sys.argv[1], encoding='utf-8'))
out = []
def walk(n, depth=0):
    if isinstance(n, dict):
        if 'table_name' in n and 'access_type' in n:
            derived = 'materialized_from_subquery' in n
            out.append(dict(table=n['table_name'], access=n['access_type'], rows=n.get('rows_examined_per_scan'),
                            key=n.get('key'), possible=n.get('possible_keys'), derived=derived,
                            filtered=n.get('filtered'), cond=(n.get('attached_condition') or '')[:90]))
        for v in n.values(): walk(v, depth+1)
    elif isinstance(n, list):
        for v in n: walk(v, depth+1)
walk(plan)
phys = [t for t in out if not t['derived']]
for t in out: print(('  ' if t['derived'] else '* '), t)
print('query_cost', plan['query_block'].get('cost_info', {}).get('query_cost'))
print('physical scans', len(phys), 'estimated rows sum', sum(int(t['rows'] or 0) for t in phys),
      'full scans', [ (t['table'], t['rows']) for t in phys if t['access'] == 'ALL'])
