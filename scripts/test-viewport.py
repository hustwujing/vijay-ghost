"""Exercise the shared VNC/WebRTC viewport without remote input or desktop capture."""
from pathlib import Path
from playwright.sync_api import sync_playwright

assets = Path(__file__).resolve().parents[1] / 'app/src/main/assets'
with sync_playwright() as pw:
    browser = pw.chromium.launch(channel='chrome')
    for protocol, control in [('vnc', True), ('desktop', True), ('desktop', False)]:
        page = browser.new_page(has_touch=True, viewport={'width':372,'height':798})
        errors = []
        page.on('pageerror',lambda e:errors.append(str(e)))
        css = (assets/'vnc/viewer.css').read_text() if protocol=='vnc' else (assets/'desktop/index.html').read_text().split('<style>')[1].split('</style>')[0]
        page.set_content('<style>'+css+'</style><main></main>')
        page.add_script_tag(path=str(assets/'vnc/controls.js'))
        page.evaluate("""control=>{
            window.sent=[];
            const source=document.createElement('canvas');
            source.width=1920;source.height=1080;
            source.getContext('2d').fillRect(0,0,1920,1080);
            window.c=installDesktopControls({root:document.querySelector('main'),source,control,
              size:()=>[1920,1080],render:(...v)=>window.view=v,enabled:()=>true,send:m=>sent.push(m)});
            c.live();
            window.center=()=>c.restore(['free',6000000,500000,500000,500000,500000,c.mode,10]);
        }""",control)
        client=page.context.new_cdp_session(page)
        def touch(kind,*points):
            client.send('Input.dispatchTouchEvent',dict(type='touch'+kind,
                touchPoints=[dict(id=i+1,x=x,y=y) for i,(x,y) in enumerate(points)]))
        def drag(x,y,dx,dy):
            touch('Start',(x,y))
            touch('Move',(x+dx,y+dy))
            touch('End')
            page.wait_for_timeout(40)
        for width,height in [(372,798),(798,372)]:
            page.set_viewport_size(dict(width=width,height=height))
            page.wait_for_timeout(100)
            page.evaluate("c.setMode('trackpad');center();sent.length=0")
            page.wait_for_timeout(80)
            drag(85,165,55,33)
            state=page.evaluate("c.snapshot()")
            assert state[2]<500000 and state[3]<500000, state
            assert state[4:6]==[500000,500000] and not page.evaluate('sent')
            touch('Start',(80,165),(180,165))
            touch('Move',(55,165),(205,165))
            touch('End')
            assert page.evaluate('c.snapshot()[1]')>6000000
            nav=page.locator('#viewportMap')
            assert nav.is_visible()
            area=nav.bounding_box()
            for fx,fy in [(0,0),(1,0),(1,1),(0,1)]:
                page.touchscreen.tap(area['x']+2+fx*(area['width']-4),area['y']+2+fy*(area['height']-4))
                page.wait_for_timeout(40)
                left,top,scale,_=page.evaluate('view')
                screen=page.locator('main').bounding_box()
                assert abs(left-fx*(screen['width']-1920*scale))<2,(left,screen)
                assert abs(top-fy*(screen['height']-1080*scale))<2,(top,screen)
            page.evaluate("center()")
            box=page.locator('#viewportBox').bounding_box()
            drag(box['x']+box['width']/2,box['y']+box['height']/2,15,9)
            assert page.evaluate('c.snapshot()[2]>500000 && c.snapshot()[3]>500000')
            assert not page.evaluate('sent')
            if control:
                page.evaluate("c.setMode('direct');center()")
                page.wait_for_timeout(100)
                touch('Start',(65,155),(165,155))
                touch('Move',(100,180),(200,180))
                touch('End')
                page.wait_for_timeout(300)
                assert page.evaluate('c.snapshot()[2]<500000 && c.snapshot()[3]<500000')
                assert not page.evaluate('sent')
                touch('Start',(80,160),(180,160))
                touch('Move',(60,160),(200,160))
                touch('End')
                assert page.evaluate('c.snapshot()[1]>6000000')
                assert not page.evaluate('sent')
            page.evaluate("c.setGeometry('fit')")
            assert nav.is_hidden()
        if not control:
            page.evaluate('center()')
            page.wait_for_timeout(3400)
            assert nav.is_hidden()
            drag(85,165,42,20)
            assert nav.is_visible()
            page.evaluate('c.reset()')
            assert nav.is_hidden()
        assert not errors,errors
        page.close()
    browser.close()
    print('Viewport pan, pinch, jump, drag, bounds, idle and input isolation passed')
