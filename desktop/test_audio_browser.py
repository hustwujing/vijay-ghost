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
    page.evaluate("player.onplaying?.()")
    waiting = "等待 Mac 授权 · 取消"
    assert page.evaluate("soundButton.dataset.value") == waiting
    def sample(request, packets):
        page.evaluate("""([id,n])=>sampleSound(id,{id:'sound',type:'inbound-rtp',
            kind:'audio',packetsReceived:n})""", [request, packets])
        return page.evaluate("soundButton.dataset.value")
    assert sample(1, 50) == waiting
    assert sample(1, 50) == waiting
    assert sample(1, 55) == "已开启"
    page.evaluate("stopSound()")
    assert sample(1, 60) == "已关闭"
    page.evaluate("soundButton.click()")
    assert sample(1, 80) == waiting
    assert sample(2, 80) == waiting
    assert sample(2, 90) == "已开启"
    page.evaluate("stopSound()")
    assert page.evaluate("[events.at(-1),player.muted]") == ["audio:0",True]
    browser.close()
