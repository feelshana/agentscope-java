"""Builds the caliber question regression set from a published knowledge base and its MySQL data.

Every expected number is read straight from the source table with the caliber's own conditions
(and the scope defaults), so the set does not depend on the platform being tested.

usage: python scripts/qa/build_caliber_set.py <published dir> <out.json>  (needs E:/tmp/zbjy/db.py)
"""
import json, random, sys, pathlib
import yaml
sys.path.insert(0, 'E:/tmp/zbjy')
from db import q

random.seed(7)
pub = pathlib.Path(sys.argv[1]); out = []

def latest(table, col, grain):
    return q(f"select max({col}) from {table}")[0][0]

def say_period(v, grain):
    return f"{int(v[4:6])}月{int(v[6:8])}日" if grain == 'day' else f"{v[:4]}年{int(v[4:6])}月"

for f in sorted((pub / 'calibers').glob('*.yml')):
    c = yaml.safe_load(f.read_text(encoding='utf-8')); s = c['scenario']
    if c.get('offline') or any('assess' in k for k in c.get('calibers', [])) and not s.get('measures'):
        pass
    t = s.get('time');
    if not t: continue
    per = latest(c['model'], t['column'], t['grain'])
    if t['grain'] == 'day':  # a day every table has: two days before the latest
        per = q(f"select distinct {t['column']} from {c['model']} order by 1 desc limit 3")[-1][0]
    measures = s['measures']; dm = next((m for m in measures if m.get('default')), measures[0])
    cals = [k for k in c.get('calibers', []) if 'where' in k and not k.get('combine') and not k.get('where_by_period')]
    random.shuffle(cals)
    biz = (s.get('business') or {}).get('name', '')
    if not cals:  # a whole-table list: the scope defaults alone pick the row
        cals = [{'name': None, 'where': {}}]
    for k in cals[:6]:
        cond = {**{x['column']: x.get('default') or x.get('total') for x in s.get('scope', []) if (x.get('default') or x.get('total'))}, **(s.get('fixed_scope') or {})}
        bad = False
        for col, v in k['where'].items():
            if isinstance(v, list):
                if len(v) != 1: bad = True; break
                v = v[0]
            cond[col] = v
        if bad: continue
        value = k.get('value') or {}
        column = value.get('measure') or dm['column']
        if value and (set(value) - {'measure', 'stored', 'unit', 'scale'} or value.get('stored', 'monthly') != 'monthly'):
            continue  # conversions over periods are the assessment's job, not a single-row read
        raw = str(value.get('scale') or 1)
        scale = float(raw.split('/')[0]) / float(raw.split('/')[1]) if '/' in raw else float(raw)
        where = ' and '.join([f"{t['column']}='{per}'"] + [f"`{a}`='{b}'" for a, b in cond.items()])
        rows = q(f"select `{column}` from {c['model']} where {where}")
        if len(rows) != 1 or rows[0][0] in ('', 'NULL'): continue
        m = next((x for x in measures if x['column'] == column), dm)
        label = m.get('label') or m['name']
        if k['name'] is None:
            text = f"{say_period(per, t['grain'])}{biz}{label}是多少"
        elif value:
            text = f"{say_period(per, t['grain'])}{k['name']}是多少"
        else:
            text = f"{say_period(per, t['grain'])}{k['name']}的{label}"
        out.append({'id': f"{c['model']}:{k['name'] or '整表'}", 'table': c.get('name', c['model']) + '_metrics',
                    'q': text, 'expect': round(float(rows[0][0]) * scale, 4), 'kind': 'number',
                    **({'alt': float(rows[0][0])} if scale != 1 else {})})

# Hand-checked cases on the lookup tables and the edges the platform must not paper over.
out += [
    {'id': 'member:意甲', 'q': '12月5日咪咕视频的意大利甲级联赛会员人数', 'expect': 894, 'kind': 'number'},
    {'id': 'member:西甲', 'q': '12月5日西甲会员有多少', 'expect': 1821, 'kind': 'number'},
    {'id': 'member:英超', 'q': '12月5日英超会员人数', 'expect': 21190, 'kind': 'number'},
    {'id': 'member:斯诺克', 'q': '12月5日咪咕视频的斯诺克会员人数', 'expect': 10600, 'kind': 'number'},
    {'id': 'member:足球', 'q': '12月5日足球会员有多少', 'expect': 8766253, 'kind': 'number'},
    {'id': 'member:省测', 'q': '12月5日省测渠道的会员数', 'expect': 175737678, 'kind': 'number'},
    {'id': 'member:台球', 'q': '咪咕视频的台球会员人数', 'kind': 'no_number'},
    {'id': 'member:海外', 'q': '12月5日海外会员有多少', 'kind': 'no_number'},
    {'id': 'member:欧冠', 'q': '12月5日欧冠会员人数', 'kind': 'no_number'},
    {'id': 'member:大屏黄金端内', 'q': '12月5日大屏端内渠道的黄金会员有多少', 'kind': 'no_number'},
    {'id': 'active:APP日活', 'q': '12月5日咪咕视频APP的日活', 'expect': 11685814, 'kind': 'number'},
    {'id': 'assess', 'q': '咪咕视频考核指标完成情况', 'kind': 'contains', 'expect': '达标'},
    {'id': 'play:两屏', 'q': '12月4日小屏和大屏的播放用户数分别是多少', 'kind': 'numbers', 'expect': [float(q("select idx_uv from hhweb_video_scene_play_sport_d where period_id='20261204' and scene_type='咪咕视频' and scene_type_two=x and scene_type_three='全部' and scene_type_four='全部' and scene_type_five='全部' and play_type_name='全部' and con_class_1_name='全部'".replace('=x', "='" + n + "'"))[0][0]) for n in ('小屏', '大屏')]},
    {'id': 'detail:top', 'q': '12月6日咪咕视频APP播放次数最高的剧集是哪个', 'kind': 'contains', 'expect': q("select pname from rpt_video_sence_program_play_group_2022_d where dayid='2026-12-06' and province_name='全国' and scene_type_five='咪咕视频APP' order by cast(vv as decimal(30,4)) desc limit 1")[0][0]},
    {'id': 'ambiguous', 'q': '咪咕视频有多少人', 'kind': 'no_number'},
]
pathlib.Path(sys.argv[2]).write_text(json.dumps(out, ensure_ascii=False, indent=1), encoding='utf-8')
print(len(out), 'questions')
