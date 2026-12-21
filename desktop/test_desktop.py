"""Local integration smoke test. No recording, phone or input permissions."""
import os
import subprocess
from pathlib import Path
from playwright.sync_api import sync_playwright

worker = ([os.environ["VG_TEST_WORKER"]] if "VG_TEST_WORKER" in os.environ else
          ["uv", "run", "--python", "3.12", "share.py"])

with sync_playwright() as pw:
    browser = pw.chromium.launch(channel="chrome")
    proc = subprocess.Popen(worker + ["--demo", "--local"],
                            cwd=Path(__file__).parent, stdout=subprocess.PIPE, text=True)
    try:
        url = proc.stdout.readline().strip().split()[-1]
        assert url.startswith("http://127.0.0.1:")
        page = browser.new_page(viewport={"width": 390, "height": 844})
        page.on("pageerror", lambda error: print("JS error", error))
        assert page.request.get(url.rsplit("/", 1)[0]).status == 404
        assert page.request.post(url, data='{"type":"stop"}', headers={"Origin":"https://example.org"}).status == 403
        page.goto(url)
        page.wait_for_function("document.querySelector('video').currentTime > 1", timeout=15000)
        page.wait_for_function(r"/\d+×\d+ · [1-9]\d* fps · 往返 \d+ ms/.test(document.querySelector('#stats').textContent)", timeout=5000)
        assert page.locator("#keyboard").is_hidden()
        assert page.request.get(url).status == 404
        print(page.locator("video").evaluate("v=>[v.videoWidth,v.videoHeight,v.getVideoPlaybackQuality().totalVideoFrames]"),page.locator("small").inner_text())
        page.locator("#end").click()
        assert proc.wait(timeout=8) == 0
    finally:
        browser.close()
        if proc.poll() is None:
            proc.terminate()

# Exercise the app's SSH stdio protocol and capture control events without injecting OS input.
import json
with sync_playwright() as pw:
    browser = pw.chromium.launch(channel="chrome")
    root = Path(__file__).resolve().parent
    proc = subprocess.Popen(worker + ["--stdio","--demo"],
                            cwd=root, stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True)
    try:
        offer = proc.stdout.readline()
        assert offer.startswith("VG1 ")
        config = dict(json.loads(offer[4:]), embedded=True, control=True)
        html = (root.parent / "app/src/main/assets/desktop/index.html").read_text()
        controls = (root.parent / "app/src/main/assets/vnc/controls.js").read_text()
        html = html.replace("/*__CONTROLS__*/", controls)
        page = browser.new_page(viewport={"width": 390, "height": 844})
        signals = []
        counts = []
        def signal(dialog):
            assert dialog.message == "vghost-signal"
            signals.append(json.loads(dialog.default_value)["type"])
            if signals[-1] == "input-counts":
                counts.append(json.loads(dialog.default_value))
            if signals[-1] == "answer":
                proc.stdin.write(dialog.default_value + "\n")
                proc.stdin.flush()
            dialog.accept("ok")
        page.on("dialog",signal)
        page.route("https://desktop.invalid/",lambda route:route.fulfill(content_type="text/html; charset=utf-8",
            body=html.replace("__CONFIG__",json.dumps(config))))
        page.add_init_script("""{
          window.DesktopPreferences={load:()=>'',save:v=>window.saved=v};
          const frame=HTMLVideoElement.prototype.requestVideoFrameCallback;
          HTMLVideoElement.prototype.requestVideoFrameCallback=function(cb){
            return frame.call(this,(...args)=>window.releaseFrame=()=>cb(...args))
          }
        }""")
        page.goto("https://desktop.invalid/")
        page.wait_for_function("!!window.releaseFrame")
        assert "playing" not in signals
        assert not page.evaluate("desktopInput('resume-input',false)")
        page.evaluate("releaseFrame()")
        page.wait_for_function(r"/\d+×\d+ · [1-9]\d* fps · 往返 \d+ ms/.test(document.querySelector('#stats').textContent)",timeout=10000)
        page.evaluate("""() => {
          window.messages=[];
          const send = RTCDataChannel.prototype.send;
          RTCDataChannel.prototype.send=function(data){
            if(data.startsWith('{'))messages.push(JSON.parse(data));else send.call(this,data)
          }
        }""")
        assert signals.count("playing") == 1
        assert page.evaluate("desktopInput('resume-input',false)")
        assert page.evaluate("video.clientWidth===video.videoWidth && video.clientHeight===video.videoHeight")
        assert page.locator('#guide').is_visible()
        if os.environ.get('VG_TOOLBAR_SCREENSHOTS'):
            page.screenshot(path=root/'.build/guide.png')
        page.locator('#dismiss').click()
        assert page.evaluate("saved")=="1,1,62,0,10"
        assert page.evaluate("!!document.querySelector('#magnify')")
        page.evaluate("window.initialView=desktopControls.snapshot(); document.querySelector('#magnify').click()")
        for width,height,touch_mode in [(390,844,'direct'),(844,390,'trackpad')]:
            page.set_viewport_size(dict(width=width,height=height))
            page.evaluate("mode=>desktopControls.restore(['free',2000000,750000,250000,990000,10000,mode,10])",touch_mode)
            page.wait_for_function("""() => {
              const lens=document.querySelector('#lens'), box=lens.getBoundingClientRect();
              return box.width>0 && box.left>=0 && box.right<=innerWidth && box.top>=0 &&
                box.bottom<=innerHeight && lens.getContext('2d').getImageData(
                  lens.width/2,lens.height/2,1,1).data[3]===255;
            }""",timeout=3000)
        page.set_viewport_size(dict(width=390,height=844))
        page.evaluate("desktopInput('pause-input')")
        assert page.evaluate("document.querySelector('#lens').width===0 && !messages.length")
        page.evaluate("desktopInput('resume-input')")
        page.evaluate("document.querySelector('#magnify').click();desktopControls.restore(initialView)")
        page.wait_for_function("document.getElementById('launcher').getBoundingClientRect().right <= innerWidth")
        button=page.locator('#launcher').bounding_box()
        assert button['width']==button['height']==48
        page.mouse.move(button['x']+24,button['y']+24)
        page.mouse.down()
        screen=page.locator('main').bounding_box()
        page.mouse.move(50,24+(screen['height']-48)*.25,steps=4)
        page.mouse.up()
        assert page.evaluate("saved")=="1,0,25,0,10"
        assert page.locator('#tools').is_hidden()
        original = page.locator("video").bounding_box()
        page.mouse.click(75, 84)
        events = page.evaluate("messages.splice(0)")
        events=[m for m in events if m["kind"]!="move"]
        assert len(events)==1 and events[0]["kind"]=="click"
        assert abs(events[0]["x"]-(75-original["x"])/original["width"]) < .005
        assert abs(events[0]["y"]-(84-original["y"])/original["height"]) < .005
        page.locator("#launcher").click()
        page.locator("#fit").click()
        assert page.evaluate("fit")
        assert page.locator("#tools").is_visible()
        page.locator("#launcher").click()
        box = page.locator("video").bounding_box()
        x,y = box['x']+box['width']/2,box['y']+box['height']/2
        assert page.evaluate("desktopInput('resume-input')") is True
        page.mouse.move(x,y)
        assert page.evaluate("messages.splice(0).at(-1)?.kind==='move'")
        page.mouse.down()
        page.evaluate("desktopInput('pause-input')")
        page.evaluate("desktopInput('clear-input')")
        page.locator('[data-key="Enter"]').evaluate('b=>b.click()')
        assert page.evaluate("desktopInput('resume-input')") is True
        page.mouse.up()
        assert not page.evaluate("window.messages")
        page.mouse.click(x,box['y']+5)
        page.mouse.click(x,y)
        page.mouse.click(x,y,button='right')
        page.mouse.move(x,y)
        page.mouse.down()
        page.mouse.move(x,y-30)
        page.mouse.up()
        page.mouse.wheel(12,48)
        page.wait_for_function("messages.some(m=>m.kind==='scroll')")
        page.locator("#launcher").click()
        if os.environ.get('VG_TOOLBAR_SCREENSHOTS'):
            page.screenshot(path=root/'.build/toolbar.png')
        page.locator("#keyboard").click()
        if os.environ.get('VG_TOOLBAR_SCREENSHOTS'):
            page.screenshot(path=root/'.build/keys.png')
        page.locator("form input").fill("你好 Mac")
        page.locator('[data-key="Enter"]').click()
        messages = page.evaluate("messages.filter(m=>m.kind!=='move')")
        assert [m["kind"] for m in messages] == ["click","right","down","drag","up","scroll","text","key"], messages
        assert messages[5]==dict(kind="scroll",x=-12,y=-48)
        assert abs(messages[0]['x']-.5)<.01 and abs(messages[0]['y']-.5)<.01
        assert messages[-2]["value"]=="你好 Mac" and messages[-1]["value"]=="Enter"
        page.wait_for_timeout(6300)
        assert counts and all(set(c) == {"type","taps","keys","scrolls"} for c in counts), counts
        assert [sum(c[k] for c in counts) for k in ("taps","keys","scrolls")] == [3,2,1], counts
        page.evaluate('messages.length=0')
        page.mouse.move(x,y)
        page.mouse.down()
        page.mouse.move(x+40,y)
        page.evaluate("desktopInput('pause-input');desktopInput('resume-input')")
        page.mouse.up()
        assert page.evaluate("messages.splice(0).map(m=>m.kind)")==['move','down','drag','up']
        page.locator('#launcher').click()
        page.locator('#keyboard').click()
        page.set_viewport_size(dict(width=320,height=568))
        assert page.evaluate('''document.documentElement.scrollWidth===320 &&
          [...document.querySelectorAll('#keyDock button')].every(b=>b.offsetWidth>=48&&b.offsetHeight>=48)''')
        page.set_viewport_size(dict(width=844,height=180))
        page.wait_for_function("document.querySelector('#launcher').getBoundingClientRect().bottom<=document.querySelector('#keyDock').offsetTop")
        assert page.locator('#keyDock').bounding_box()['height']<120
        page.set_viewport_size(dict(width=390,height=844))
        page.locator('[data-mod="Cmd"]').dblclick()
        page.keyboard.press('Shift+z')
        page.keyboard.press('c')
        assert page.evaluate("messages.splice(0)")==[dict(kind="shortcut",value="Cmd+Shift+Z"),
            dict(kind="shortcut",value="Cmd+C",editID=1)]
        page.evaluate("desktopInput('pause-input');desktopInput('resume-input')")
        assert page.locator('form input').is_hidden()
        page.keyboard.press('Control+c')
        assert page.evaluate("messages.splice(0)")==[dict(kind="shortcut",value="Ctrl+C")]
        page.evaluate("new Promise(resolve=>requestAnimationFrame(()=>requestAnimationFrame(resolve)))")
        print("Embedded video, coordinate mapping, right click, scroll, Chinese text and Enter passed")
        page.evaluate("""() => {
            messages.length=0;
            const pad=document.querySelector('#trackpad');
            window.touch=(type,...points)=>pad.dispatchEvent(new TouchEvent('touch'+type,{
                bubbles:true,cancelable:true,changedTouches:points.map(([identifier,clientX,clientY])=>
                    new Touch({identifier,target:pad,clientX,clientY:pad.getBoundingClientRect().top+clientY-260}))
            }));
            window.a=[1,110,320]; window.b=[2,210,320];
            touch('start',a); touch('move',[1,140,320]); touch('end',a);
            for(let i=0;i<2;i++){touch('start',a);touch('end',a)}
            touch('start',a,b);touch('end',a,b);
            touch('start',a,b);touch('end',a,b);
            touch('start',a);touch('start',b);
            touch('move',[1,134,340]);touch('move',[2,234,340]);
            touch('end',a);touch('move',[2,260,380]);touch('end',b);
            touch('start',a);
        }""")
        page.wait_for_timeout(550)
        page.evaluate("""touch('move',[1,130,330]);touch('cancel',a)""")
        events=page.evaluate("messages.splice(0)")
        assert [e['kind'] for e in events]==['move','double','right','right','scroll','down','drag','up'],events
        assert events[0]['x']>.5 and events[4]==dict(kind='scroll',x=48,y=40)
        page.evaluate("""touch('start',a);touch('start',b);
            touch('move',[1,50,320],[2,270,320]);touch('end',a,b);
            touch('start',a);desktopInput('pause-input');desktopInput('resume-input');touch('end',a)""")
        page.wait_for_timeout(550)
        assert page.evaluate("desktopControls.geometry==='free' && messages.length===0")
        page.evaluate("desktopInput('pause-input')")
        snapshot=['free',3000000,400000,500000,350000,420000,'direct',17]
        assert not page.evaluate("desktopInput('resume-input',['fit'])")
        assert page.evaluate("s=>desktopInput('resume-input',s)",snapshot)
        assert page.evaluate("desktopControls.snapshot()")==snapshot
        assert page.evaluate("document.querySelector('input[type=range]').value")=='17'
        assert page.evaluate("messages.length===0")
        print("Relative pointer, double tap, right click, scroll, drag cancellation, zoom and pause passed")
        page.locator("#launcher").click()
        page.locator("#details").click()
        assert signals[-1] == "details"
        page.evaluate("""() => {
            window.ice = value => {
                Object.defineProperty(pc,'iceConnectionState',{value,configurable:true});
                pc.dispatchEvent(new Event('iceconnectionstatechange'));
            };
            ice('disconnected');
            ice('closed');
        }""")
        assert "ice-failed" not in signals
        page.evaluate("""() => {
            video.requestVideoFrameCallback=cb=>window.recoveryFrame=cb;
            for(const value of ['disconnected','connected']){
                Object.defineProperty(pc,'connectionState',{value,configurable:true});
                pc.onconnectionstatechange();
            }
            delete pc.connectionState;
        }""")
        assert signals[-2:] == ["disconnected", "connected"]
        page.evaluate("recoveryFrame()")
        assert signals[-1] == "recovered-frame"
        assert page.evaluate("paused")
        page.evaluate("ice('failed'); ice('failed')")
        assert signals.count("ice-failed") == 1
        assert page.evaluate("paused")
        assert page.evaluate("desktopInput('freeze-frame')") is True
        assert page.evaluate("pc.connectionState==='closed' && video.srcObject===null && paused")
        assert page.locator("#frozen").is_visible()
        assert page.evaluate("document.querySelector('#frozen').width > 0")
        page.evaluate("stop('late disconnect')")
        assert page.locator("#frozen").is_visible()
        page.evaluate("ice('failed')")
        assert signals.count("ice-failed") == 1
        assert proc.wait(timeout=8)==0
        # Generic peer errors (including DTLS) do not identify an ICE failure.
        for state in ("disconnected", "failed", "closed"):
            peer = browser.new_page()
            peer.add_init_script("""window.received=[];
                window.prompt=(_,v)=>{received.push(JSON.parse(v).type);return 'ok'};
                window.RTCPeerConnection=class extends EventTarget {
                  constructor(){super();this.iceGatheringState='complete';this.iceConnectionState='connected'}
                  setRemoteDescription(){}
                  createAnswer(){return {type:'answer',sdp:'demo'}}
                  setLocalDescription(answer){this.localDescription=answer}
                  close(){}
                };""")
            peer.route("https://desktop.invalid/",lambda route:route.fulfill(content_type="text/html; charset=utf-8",
                body=html.replace("__CONFIG__",json.dumps(config))))
            peer.goto("https://desktop.invalid/")
            peer.wait_for_function("received.includes('answer')")
            peer.evaluate("""() => {
                video.requestVideoFrameCallback=cb=>window.lateFrame=cb;
                video.onplaying();
                channel={readyState:'open',send(){}};
            }""")
            peer.evaluate("state=>{pc.connectionState=state;pc.onconnectionstatechange()}", state)
            peer.evaluate("lateFrame()")
            assert not peer.evaluate("desktopInput('resume-input',true)")
            assert peer.evaluate("received") == ["answer", "stop"]
            peer.close()
        print("ICE failure signaled once, stale and generic peer failures excluded, retained frame verified")
        standalone = browser.new_page()
        standalone.add_init_script("""window.RTCPeerConnection=class {
          setRemoteDescription(){return new Promise(()=>{})}
          close(){}
        }""")
        standalone.route("https://desktop.invalid/",lambda route:route.fulfill(content_type="text/html",
            body=(root.parent / "app/src/main/assets/desktop/index.html").read_text().replace(
                "__CONFIG__",json.dumps(dict(config,embedded=False)))))
        standalone.goto("https://desktop.invalid/")
        standalone_events=standalone.evaluate("""()=>{
          const sent=[];
          channel={readyState:'open',send:v=>sent.push(JSON.parse(v).kind)};
          Object.defineProperties(video,{videoWidth:{value:800},videoHeight:{value:600}});
          function finger(type,y=360){
            video.dispatchEvent(new PointerEvent('pointer'+type,{pointerType:'touch',
              clientX:640,clientY:y,isPrimary:true,button:0,pointerId:1}));
          }
          finger('down');finger('up');
          finger('down');finger('move',400);finger('up',400);
          channel=null;
          return sent;
        }""")
        assert standalone_events==['click','scroll'],standalone_events
        standalone.close()
    finally:
        browser.close()
        if proc.poll() is None:
            proc.terminate()
