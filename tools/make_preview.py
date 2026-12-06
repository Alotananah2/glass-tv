"""Builds the browser preview of Glass TV into _site/ (used by GitHub Pages)."""
import os, shutil
A = "app/src/main/assets"
os.makedirs("_site/fonts", exist_ok=True)
for f in os.listdir(f"{A}/fonts"):
    shutil.copy(f"{A}/fonts/{f}", f"_site/fonts/{f}")
s = open(f"{A}/index.html", encoding="utf-8").read()
fit = '''<script>/* browser preview only: shrink the 1920x1080 TV screen to fit this window */
(function(){if(window.Android)return;function fit(){document.documentElement.style.zoom=Math.min(innerWidth/1920,innerHeight/1080)||1}fit();addEventListener("resize",fit)})();</script>
<style>#pvhint{position:fixed;left:50%;bottom:14px;transform:translateX(-50%);z-index:99;font:600 22px system-ui;color:#fff;background:rgba(0,0,0,.45);padding:10px 22px;border-radius:30px;pointer-events:none;opacity:.85;transition:opacity 1s}</style>
</head>'''
s = s.replace("</head>", fit, 1)
s = s.replace("</body>", '<div id="pvhint">Preview · arrows = remote · Enter = OK · Esc = Back · or just tap</div><script>setTimeout(()=>{const h=document.getElementById("pvhint");if(h)h.style.opacity=0},9000)</script>\n</body>', 1)
open("_site/index.html", "w", encoding="utf-8").write(s)
open("_site/.nojekyll", "w").write("")
print("preview built")
