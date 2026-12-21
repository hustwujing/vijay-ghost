"""Exercise the embedded WebRTC page with a synthetic data channel and RTP counters."""
from pathlib import Path
from playwright.sync_api import sync_playwright

assets = Path(__file__).resolve().parents[1] / 'app/src/main/assets'
html = (assets / 'desktop/index.html').read_text().replace(
    '/*__CONTROLS__*/', (assets / 'vnc/controls.js').read_text()
).replace('__CONFIG__', '{"control":true,"embedded":true}')

with sync_playwright() as browser_api:
    browser = browser_api.chromium.launch(channel="chrome")
    page = browser.new_page()
    errors = []
    page.on("pageerror", lambda e: errors.append(str(e)))
    page.set_content("""<script>
        window.events=[];window.conserve=true;
        window.DesktopPreferences={quality:()=> 'network',metered:()=>window.conserve,
            load:()=> '1,1,62,0,10',save(){},saveQuality:m=>events.push('saved:'+m)};
        window.RTCPeerConnection=class {
            setRemoteDescription(){return new Promise(()=>{})}
            async getStats(){
                const n=window.samples=(window.samples||0)+1;
                return [{id:'v',type:'inbound-rtp',kind:'video',timestamp:n*1000,
                    framesReceived:n*15,bytesReceived:n*1048576,packetsLost:window.missing?undefined:n*5,packetsReceived:n*95}];
            }
        };
    </script>""" + html)
    page.evaluate("""() => {
        pc.ondatachannel({channel:{readyState:'open',bufferedAmount:0,send:m=>events.push(m)}});
        paused=false;
    }""")
    page.wait_for_function("events.includes('quality:save') && window.samples>=2", timeout=5000)
    page.evaluate("window.conserve=false")
    page.wait_for_function("events.includes('quality:auto')", timeout=7500)
    assert page.evaluate("events.filter(m=>m.startsWith('quality:'))")==['quality:save','quality:auto']
    page.evaluate("""()=>{
        Object.defineProperties(video,{videoWidth:{value:1920},videoHeight:{value:1080}});
        desktopControls.layout();
        desktopControls.restore(['free',3000000,500000,500000,500000,500000,'trackpad',10]);
    }""")
    page.wait_for_function("events.includes('quality:text')",timeout=2500)
    assert not page.evaluate("events.includes('saved:text')")
    page.evaluate("desktopControls.setGeometry('fit')")
    page.wait_for_function("events.filter(e=>e.startsWith('quality:')).at(-1)==='quality:auto'",timeout=2500)
    page.evaluate("desktopControls.toggleLens()")
    page.wait_for_function("events.filter(e=>e.startsWith('quality:')).at(-1)==='quality:text'",timeout=2000)
    page.evaluate("desktopControls.toggleLens()")
    page.wait_for_function("events.filter(e=>e.startsWith('quality:')).at(-1)==='quality:auto'",timeout=2000)
    page.evaluate("""() => {
        for(const b of document.querySelectorAll('#tools button')){
            if(b.textContent==='画质'){ b.click();b.click(); }
        }
    }""")
    assert page.evaluate("events.includes('saved:text') && events.includes('quality:text')")
    assert "低延迟" in page.locator("#linkMeter").inner_text()
    page.locator("#linkMeter").click()
    # Closing the menu reparents the launcher behind the statistics panel in DOM order.
    assert page.evaluate("""()=>{
        const ball=document.querySelector('#launcher'), panel=document.querySelector('#linkPanel');
        document.body.append(ball);ball.hidden=false;
        const box=panel.getBoundingClientRect();
        ball.style.left=(box.right-46)+'px';ball.style.top=(box.top+30)+'px';
        return panel.contains(document.elementFromPoint(box.right-24,box.top+54));
    }"""), 'launcher covered statistics'
    assert page.locator("#value-rate").inner_text()=="8389 kbps"
    assert page.locator("#value-loss").inner_text()=="5.0%"
    assert page.locator("#value-fps").inner_text()=="15 fps"
    assert "丢包" in page.locator("#linkHint").inner_text()
    page.wait_for_function("document.querySelector('#value-quality').textContent==='文字优先'")
    page.evaluate("window.missing=true")
    page.wait_for_function("document.querySelector('#value-loss').textContent==='暂无有效采样'")
    page.evaluate("""()=>{
        document.querySelector('[data-icon=quality]').click();desktopControls.toggleLens();
        desktopControls.restore(['free',3000000,500000,500000,500000,500000,'trackpad',10]);
    }""")
    page.wait_for_timeout(1100)
    assert page.evaluate("events.filter(e=>e.startsWith('quality:')).at(-1)==='quality:save'")
    assert not errors, errors
    browser.close()
