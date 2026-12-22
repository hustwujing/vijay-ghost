"""Read-only viewport tests using real browser touch dispatch and fake remote input."""
from pathlib import Path
from playwright.sync_api import sync_playwright
assets=Path(__file__).resolve().parents[1]/'app/src/main/assets'
html=(assets/'desktop/index.html').read_text().replace('/*__CONTROLS__*/',(assets/'vnc/controls.js').read_text()).replace('__CONFIG__','{"control":false,"embedded":true}')
with sync_playwright() as pw:
    browser=pw.chromium.launch(channel='chrome')
    page=browser.new_page(viewport=dict(width=372,height=798),has_touch=True)
    errors=[]
    page.on('pageerror',lambda err:errors.append(str(err)))
    page.set_content("""<script>
        window.sent=[]; window.store={};
        window.DesktopPreferences={load:()=>'1,1,62,0,10',save(){},saveMachine(){},
            tray:w=>store[w],saveTray:(w,s)=>store[w]=s};
        window.RTCPeerConnection=class {setRemoteDescription(){return new Promise(()=>{})} async getStats(){return []}};
    </script>"""+html)
    page.evaluate("""()=>{
        video.hidden=false;statusText.hidden=true;
        Object.defineProperties(video,{videoWidth:{value:1920},videoHeight:{value:1080}});
        pc.ondatachannel({channel:{readyState:'open',bufferedAmount:0,send:m=>sent.push(m)}});
        reported=true;paused=false;toolbar.live();clearInterval(timer);
        channel.onmessage({data:'curtain:off:status'});
        window.kinds=()=>sent.filter(x=>x.startsWith('{')).map(x=>JSON.parse(x).kind);
    }""")
    touch=page.context.new_cdp_session(page)
    for w,h in [(372,798),(798,372)]:
        page.set_viewport_size(dict(width=w,height=h))
        page.wait_for_timeout(180)
        for key in ['#keyboard','#controlZone','#trackpad','#barMax']:
            assert page.locator(key).is_hidden(),key
        if not page.locator('#fit').is_visible():
            page.locator('#launcher').click()
        page.locator('#fit').click(timeout=1800)
        assert page.evaluate('desktopControls.geometry')=='original'
        if page.locator('#tools').is_visible():
            page.locator('#launcher').click()
        before=page.evaluate('video.getBoundingClientRect().left')
        page.evaluate('sent.length=0')
        for event,x in [('touchStart',.55),('touchMove',.48),('touchMove',.36),('touchEnd',0)]:
            points=[dict(x=w*x,y=h*.48)] if x else []
            touch.send('Input.dispatchTouchEvent',dict(type=event,touchPoints=points))
        page.wait_for_timeout(180)
        after=page.evaluate('video.getBoundingClientRect().left')
        assert after<before,(w,before,after)
        assert not page.evaluate('kinds()'),page.evaluate('kinds()')
        if not page.locator('#fit').is_visible():
            page.locator('#launcher').click()
        page.locator('#fit').click(timeout=1800)
        assert page.evaluate('desktopControls.geometry')=='fit'
    assert not errors,errors
    browser.close()
