import json, os, re, sys
here = os.path.dirname(os.path.abspath(__file__)); codes = ['es', 'hi', 'si', 'ar']; out = {c: {} for c in codes}
for n, line in enumerate(open(os.path.join(here, 'languages.tsv'), encoding='utf-8'), 1):
    cells = line.rstrip('\n').split('\t')
    if len(cells) != 5 or not all(cells): sys.exit('line %d: expected 5 filled columns: %r' % (n, cells[0]))
    holes = cells[0].count('{}')
    for code, text in zip(codes, cells[1:]):
        if len(re.findall(r'\{\d?\}', text)) != holes: sys.exit('line %d (%s): placeholders differ' % (n, code))
        if cells[0] in out[code]: sys.exit('line %d: duplicate %r' % (n, cells[0]))
        out[code][cells[0]] = text
folder = os.path.join(here, '..', 'app', 'src', 'main', 'assets', 'languages'); os.makedirs(folder, exist_ok=True)
for code, texts in out.items():
    ordered = dict(sorted(texts.items(), key=lambda t: -len(t[0])))
    json.dump(ordered, open(os.path.join(folder, code + '.json'), 'w', encoding='utf-8', newline='\n'), ensure_ascii=False, indent=0)
print(len(out['es']), 'texts')
