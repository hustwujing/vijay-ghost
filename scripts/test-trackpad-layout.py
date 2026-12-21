"""Finger input stays inside the dedicated pad. No Mac session is used."""
from pathlib import Path
from playwright.sync_api import sync_playwright

assets = Path(__file__).resolve().parents[1]/'app/src/main/assets'
with sync_playwright() as pw:
    browser = pw.chromium.launch(channel='chrome')
    for protocol in ['vnc','desktop']:
        page = browser.new_page(has_touch=True)
        css = (assets/'vnc/viewer.css').read_text() if protocol=='vnc' else (assets/'desktop/index.html').read_text().split('<style>')[1].split('</style>')[0]
        page.set_content('<style>'+css+'</style><main><canvas></canvas></main>')
        page.add_script_tag(path=str(assets/'vnc/controls.js'))
        page.evaluate("""()=>{
            window.events=[];
            const root=document.querySelector('main');
            window.c=installDesktopControls({root,control:true,enabled:()=>true,send:event=>events.push(event),
                size:()=>[1920,1080],render:()=>{}});
            c.live();
        }""")
        for w,h in [(280,520),(320,568),(372,798),(430,932),(568,320),(798,372),(844,180),(768,1024),(1100,780)]:
            page.set_viewport_size(dict(width=w,height=h))
            page.wait_for_timeout(60)
            screen=page.locator('main').bounding_box()
            pad=page.locator('#trackpad').bounding_box()
            assert screen['width']>0 and screen['height']>0 and pad['width']>100 and pad['height']>80
            if w>h:
                assert screen['x']+screen['width']<=pad['x']
            else:
                assert screen['y']+screen['height']<=pad['y']
            assert pad['x']+pad['width']<=w+1 and pad['y']+pad['height']<=h+1
        for w,h in [(372,798),(798,372)]:
            page.set_viewport_size(dict(width=w,height=h))
            page.wait_for_timeout(80)
            page.evaluate('events.length=0')
            page.locator('main').tap()
            page.wait_for_timeout(300)
            assert page.evaluate('events.length')==0
            assert page.locator('#trackpadHint').inner_text()=='请使用触摸板'
            assert page.locator('#trackpadHint').is_visible()
            page.locator('#trackpad').tap()
            page.wait_for_function("events.length===1")
            assert page.evaluate('events[0].kind')=='click'
            page.evaluate("c.setMode('direct');events.length=0")
            assert page.locator('#trackpad').is_hidden()
            page.wait_for_timeout(100)
            page.locator('main').tap()
            page.wait_for_function("events.some(e=>e.kind==='click')")
            page.evaluate("c.setMode('trackpad')")
        page.close()
    browser.close()
    print('Dedicated touchpad isolation, direct mode and 18 viewport checks passed')
