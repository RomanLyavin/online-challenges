# -*- coding: utf-8 -*-
import json
import re
import xml.etree.ElementTree as ET
from pathlib import Path

root = Path(__file__).resolve().parent.parent
html = (root / "web" / "index.html").read_text(encoding="utf-8")
match = re.search(r'<script type="application/ld\+json">(.*?)</script>', html, re.S)
assert match, "JSON-LD not found"
data = json.loads(match.group(1))
assert "@graph" in data
ET.fromstring((root / "web" / "public" / "sitemap.xml").read_text(encoding="utf-8"))
json.loads((root / "web" / "public" / "manifest.webmanifest").read_text(encoding="utf-8"))
for required in [
    "https://romanlyavin.github.io/online-challenges/",
    "og-image.png",
    "robots.txt",
    "sitemap.xml",
    "SoftwareApplication",
    "FAQPage",
    "mc.yandex.ru/metrika/tag.js?id=115215771",
    "ym(115215771,",
]:
    assert required in html or (root / "web" / "public" / required).exists(), required
print("SEO validation OK")
