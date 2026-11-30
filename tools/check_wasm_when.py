#!/usr/bin/env python3
# tools/check_wasm_when.py [dir]: finds subject-less `when {` blocks whose branch conditions are all
# `X == constant` with more than one X, like `when { g == null -> ...; s == "page" -> ... }`. The
# production Kotlin/Wasm 2.1 build turns such a block into one switch on the first X's hash, which
# traps ("illegal cast", or "dereferencing a null pointer" once optimized) when that X isn't a string.
# The development build and the JVM are fine, so only the web site breaks. Prints each block found;
# exits 1 if there is any. Run on the common code (the default) after changing it.
import re, glob, sys
const = r'(null|true|false|-?\d+[LlfF]?|-?\d+\.\d+[fF]?|\'(?:\\.|[^\'])\'|"(?:\\.|[^"\\$])*")'
found = 0
root = sys.argv[1] if len(sys.argv) > 1 else 'officecanvas/src/commonMain/kotlin'
for p in glob.glob(root + '/**/*.kt', recursive=True):
    src = open(p).read()
    for m in re.finditer(r'when\s*\{', src):
        # take the block by brace matching
        i = m.end(); depth = 1; j = i
        while j < len(src) and depth:
            c = src[j]
            if c == '{': depth += 1
            elif c == '}': depth -= 1
            j += 1
        body = src[i:j-1]
        # top-level branches: split lines at depth 0 containing '->'
        conds = []; d = 0; line = ''
        for ch in body:
            if ch in '{(': d += 1
            if ch in '})': d -= 1
            if ch in '\n;' and d == 0:
                if '->' in line: conds.append(line.split('->')[0].strip())
                line = ''
            else: line += ch if d == 0 or ch in '{(' else ch
        if '->' in line: conds.append(line.split('->')[0].strip())
        conds = [c for c in conds if c != 'else']
        if len(conds) < 2: continue
        subs = []
        ok = True
        for c in conds:
            parts = [x.strip() for x in re.split(r'\|\|', c)]
            for x in parts:
                mm = re.fullmatch(r'(.+?)\s*==\s*' + const, x)
                if not mm or '&&' in mm.group(1) or ' is ' in mm.group(1): ok = False; break
                subs.append(mm.group(1))
            if not ok: break
        if ok and len(set(subs)) > 1:
            found += 1
            print(p.split('kotlin/io/github/baeseungwon1010/officecanvas/')[-1] + ':' + str(src[:m.start()].count('\n') + 1), sorted(set(subs)))
sys.exit(1 if found else 0)
