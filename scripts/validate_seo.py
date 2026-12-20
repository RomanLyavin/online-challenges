# -*- coding: utf-8 -*-
import json
import re
import xml.etree.ElementTree as ET
from pathlib import Path

root = Path(__file__).resolve().parent.parent
html = (root / "web" / "index.html").read_text(encoding="utf-8")
title_match = re.search(r"<title>(.*?)</title>", html, re.S)
assert title_match, "title not found"
assert len(title_match.group(1)) <= 70, ("title too long", len(title_match.group(1)))
for page_name in [
    "online-challenges.html",
    "privacy-policy.html",
    "privacy-notice.html",
    "user-agreement.html",
    "data-rights.html",
]:
    page_html = (root / "web" / "public" / page_name).read_text(encoding="utf-8")
    assert 'name="description"' in page_html, ("description missing", page_name)
    page_title = re.search(r"<title>(.*?)</title>", page_html, re.S)
    assert page_title, ("title missing", page_name)
    assert len(page_title.group(1)) <= 70, ("title too long", page_name, len(page_title.group(1)))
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
