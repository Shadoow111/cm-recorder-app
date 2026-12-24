"""Affiche le centre du premier élément à l'écran dont le texte, la description ou l'identifiant correspond."""
import re, sys
for n in re.findall(r"<node [^>]*>", open(sys.argv[1], encoding="utf-8").read()):
    if any(re.search(sys.argv[2], v) for v in re.findall(r' (?:text|content-desc|resource-id)="([^"]*)"', n)):
        a, b, c, d = map(int, re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]', n).groups())
        if c > a and d > b: print((a + c) // 2, (b + d) // 2); break
