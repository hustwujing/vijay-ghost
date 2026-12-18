from pathlib import Path
from playwright.sync_api import sync_playwright

html = (Path(__file__).resolve().parents[1] / "app/src/main/assets/desktop/index.html").read_text()
with sync_playwright() as pw:
    browser = pw.chromium.launch(channel="chrome")
    page = browser.new_page()
    page.set_content(html.split("<script>")[0])
    page.evaluate("""document.body.insertAdjacentHTML('beforeend','<section id="tools"></section>')""")
    page.add_script_tag(content="""
        const pc={},video={},events=[],config={control:true,embedded:true},
            channel={readyState:'open',send:x=>events.push(x)},displayEnabled=()=>true,
            $=q=>document.querySelector(q);
        window.MediaStream=class {constructor([track]){this.kind=track.kind}};
        const player={pause(){},play(){return Promise.resolve()}};
        const create=document.createElement.bind(document);
        document.createElement=t=>t==='audio'?player:create(t);
    """ + html[html.index("const soundPlayer"):html.index("let reported=false")])
    page.evaluate("""() => {
        pc.ontrack({track:{kind:'video'}});
        pc.ontrack({track:{kind:'audio'}});
    }""")
    assert page.evaluate("[video.srcObject.kind,player.srcObject.kind,events.length,player.muted]") == ['video','audio',0,True]
    page.evaluate("soundButton.click()")
    assert page.evaluate("events") == ["audio:1"]
    page.evaluate("stopSound()")
    assert page.evaluate("[events.at(-1),player.muted]") == ["audio:0",True]
    browser.close()
