"""Optional local Chromium reference for the same bytes under HTML vs XHTML.
This is not a native Android/WebView or physical-device test.
Set NOTES_QA_CHROMIUM to an installed Chromium executable.
"""
import json
import os
from pathlib import Path
import re
from playwright.sync_api import sync_playwright

PRODUCTION = (Path(__file__).resolve().parents[1]/"src/pro/veor/notes/SpaceHtmlViewer.java").read_text()
POLICY = "".join(json.loads(token) for token in re.findall(r'"(?:[^"\\]|\\.)*"',PRODUCTION.split("String POLICY=",1)[1].split(";\n",1)[0]))
BODY = b"""<?xml version="1.0" encoding="UTF-8"?>
<html xmlns="http://www.w3.org/1999/xhtml">
  <head><title>Offline rendering proof</title><script type="text/javascript" /></head>
  <body><main id="authored"><h1>Page content</h1></main></body>
</html>"""

def main():
    assert 'mediaType=xhtml?"application/xhtml+xml":"text/html";' in PRODUCTION
    assert 'new WebResourceResponse(mediaType,null,200,"OK",headers,' in PRODUCTION
    assert "default-src 'none'" in POLICY and "connect-src 'none'" in POLICY
    with sync_playwright() as session:
        browser=session.chromium.launch(executable_path=os.environ["NOTES_QA_CHROMIUM"],headless=True,
            args=["--disable-gpu","--disable-dev-shm-usage","--disable-background-networking","--disable-component-update"])
        try:
            context=browser.new_context()
            for media, expected in (("text/html",False),("application/xhtml+xml",True)):
                page=context.new_page()
                url="https://notes-preview.invalid/fixture/index.xhtml"
                page.route("**/*",lambda request: request.fulfill(body=BODY,status=200,
                    headers={"Content-Type":media,"Content-Security-Policy":POLICY,"Cache-Control":"no-store"})
                    if request.request.url==url else request.abort())
                page.goto(url,wait_until="domcontentloaded",timeout=10000)
                result=page.evaluate("({type:document.contentType,shown:document.getElementById('authored')?.textContent.trim() || null})")
                assert result=={"type":media,"shown":"Page content" if expected else None},result
                print("Chromium",media,"authored content visible in DOM:",expected,flush=True)
                page.close()
        finally:
            browser.close()
    print("PASS exact source bytes: XML output preserved, prior HTML parser loses authored content; production offline CSP unchanged.")

if __name__=="__main__":
    main()
