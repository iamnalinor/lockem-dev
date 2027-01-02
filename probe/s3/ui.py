# ui.py <dump.xml> tap <regex> | text | pair : reads a uiautomator dump.
import re, sys
from html import unescape
xml = open(sys.argv[1], encoding='utf8', errors='replace').read()
nodes = [{k: unescape(v) for k, v in re.findall(r'([\w-]+)="([^"]*)"', n)} for n in re.findall(r'<node [^>]*>', xml)]
def centre(n):
    a, b, c, d = map(int, re.findall(r'-?\d+', n['bounds']))
    return f'{(a + c) // 2} {(b + d) // 2}'
if sys.argv[2] == 'text':
    print(' | '.join(n['text'] for n in nodes if n.get('text')))
elif sys.argv[2] == 'check':
    for n in nodes:
        if n.get('checkable') == 'true' and 'CheckBox' in n.get('class', '') and n.get('checked') == 'false': print(centre(n)); break
elif sys.argv[2] == 'tap':
    for n in nodes:
        if re.fullmatch(sys.argv[3], n.get('text', ''), re.I): print(centre(n)); break
elif sys.argv[2] == 'pair':
    t = [n.get('text', '') for n in nodes]
    code = next((x for x in t if re.fullmatch(r'\d{6}', x)), '')
    addr = next((x for x in t if re.fullmatch(r'[\d.]+:\d+', x)), '')
    print(code, addr)
