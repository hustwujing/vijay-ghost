"""Offline VNC UI integration test. Only synthetic frames and a fixed test secret."""
import base64
import struct
import time
from pathlib import Path
from playwright.sync_api import sync_playwright
from Crypto.Cipher import DES

ASSETS = Path(__file__).resolve().parents[1] / "app/src/main/assets/vnc"
CHALLENGE = bytes(range(16))
SECRET = 'test1234'
INIT = (struct.pack(">HHBBBBHHHBBBxxxI", 96, 60, 32, 24, 0, 1, 255,255,255,16,8,0,4)+b'Test')
FRAME = struct.pack(">BBHHHHHi",0,0,1,0,0,96,60,0)+bytes([180,80,20,0])*96*60


def wait(page, condition):
    deadline=time.monotonic()+10
    while not page.evaluate(condition):
        if time.monotonic()>deadline:
            raise AssertionError((condition,page.locator('body').inner_text()))
        time.sleep(.04)


def viewer(browser, mode):
    page=browser.new_page(viewport={"width":390,"height":844})
    page.set_default_timeout(25000)
    page.on("pageerror",lambda e: print("Script error",e))
    page.on("console",lambda m: print("Error",m.text) if m.type=="error" else None)
    def intercept(route):
        path=route.request.url.partition('https://vnc.invalid/')[2] or "index.html"
        file=ASSETS/path
        if file.is_file() and ASSETS in file.resolve().parents:
            route.fulfill(path=file)
        else:
            route.abort()
    page.route("**/*",intercept)
    page.goto("https://vnc.invalid/")
    page.evaluate("""mode=>{
        const pair = new MessageChannel();
        window.pipe=pair.port1; window.rx=[];
        pipe.onmessage=({data})=>rx.push(data);
        window.postMessage(mode,location.origin,[pair.port2]);
    }""",mode)
    wait(page,"rx.includes('start')")
    return page


def send(page,data):
    page.evaluate("s=>pipe.postMessage(s)",'b:'+base64.b64encode(data).decode() if isinstance(data,bytes) else data)


def read(page):
    wait(page,"rx.some(x=>x.startsWith('b:'))")
    message=page.evaluate("rx.splice(rx.findIndex(x=>x.startsWith('b:')),1)[0]")
    return base64.b64decode(message[2:])


def handshake(page):
    send(page,'relay')
    send(page,'server')
    send(page,b'RFB 003.')
    send(page,b'889\n')
    assert read(page)==b'RFB 003.008\n'


def challenge(page, secret=SECRET):
    handshake(page)
    send(page,bytes([2,1,2]))
    assert read(page)==bytes([2])
    send(page,CHALLENGE)
    assert page.locator("#username").is_hidden()
    page.locator('#secret').fill(secret)
    page.locator('#login button').click()
    answer=read(page)
    expected=DES.new(bytes(int(f'{b:08b}'[::-1],2) for b in SECRET.encode()),DES.MODE_ECB).encrypt(CHALLENGE)
    assert (answer==expected)==(secret==SECRET)


def apple_challenge(page):
    handshake(page)
    send(page,'user:office')
    # Password-only VNC is offered first. ARD should still be preferred.
    send(page,bytes([3,2]))
    send(page,bytes([1,30]))
    assert read(page)==bytes([30])
    # Synthetic server parameters. No connection to a real Mac or credentials.
    from Crypto.Util.number import getPrime
    prime=getPrime(512)
    send(page,struct.pack(">HH",2,64)+prime.to_bytes(64,'big')+pow(2,1234567,prime).to_bytes(64,'big'))
    page.locator('#username').wait_for(state='visible')
    assert page.locator('#username').input_value()=='office'
    page.locator('#username').fill('test-user')
    page.locator('#secret').fill('example-only-测试')
    page.locator('#login button').click()
    response=read(page)
    assert len(response)==192 and b'test-user' not in response and b'example-only' not in response
    assert page.locator('#secret').input_value()==''


def connected(browser,mode,apple=False):
    page=viewer(browser,mode)
    if apple: apple_challenge(page)
    else: challenge(page)
    send(page,bytes(4))
    assert read(page)==b'\x01'
    send(page,INIT)
    wait(page,"rx.filter(x=>x.startsWith('b:')).length>0")
    page.evaluate("rx.length=0")
    for i in range(0,len(FRAME),5000): send(page,FRAME[i:i+5000])
    wait(page,"rx.includes('live')")
    page.locator('#tools').wait_for(state="visible")
    assert page.locator('canvas').first.evaluate("e=>Array.from(e.getContext('2d').getImageData(10,10,1,1).data)")[:3]==[180,80,20]
    page.evaluate("rx.length=0")
    page.mouse.click(195,394)
    if mode=='control':
        page.locator('#keyboard').click()
        field=page.locator('#input')
        field.press_sequentially('abc')
        assert field.input_value()=='abc' and field.get_attribute('type')=='password'
        page.locator('#reveal').click()
        assert field.input_value()=='abc' and field.get_attribute('type')=='text'
        field.press('Backspace')
        assert field.input_value()=='ab'
        page.locator('button[data-key="0xff08"]').click()
        assert field.input_value()=='a'
        # A committed IME value may be reported by both compositionend and input.
        field.evaluate('''el=>{
          el.dispatchEvent(new CompositionEvent('compositionstart'));
          el.value='aeb';el.dispatchEvent(new InputEvent('input',{isComposing:true}));
          el.value='a中';el.dispatchEvent(new CompositionEvent('compositionend'));
          el.dispatchEvent(new InputEvent('input'));
        }''')
        assert field.input_value()=='a中'
        page.locator('button[data-key="0xff0d"]').click()
        assert field.input_value()=='' and field.get_attribute('type')=='password'
        wait(page,"rx.some(x=>x.startsWith('b:') && atob(x.slice(2)).charCodeAt(0)==4 && atob(x.slice(2)).charCodeAt(7)==13)")
        packets=[base64.b64decode(s[2:]) for s in page.evaluate("rx") if s.startswith('b:')]
        down=[int.from_bytes(s[4:8],'big') for s in packets if s[:2]==bytes([4,1])]
        assert down==[97,98,99,0xff08,0xff08,0x1004e2d,0xff0d],down
        field.fill('xyz')
        page.locator('#keyboard').click()
        assert field.input_value()==''
    else:
        assert not page.locator('#keyboard').is_visible()
    events=[base64.b64decode(s[2:])[0] for s in page.evaluate("rx") if s.startswith('b:')]
    assert (5 in events)==(mode=='control'),events
    assert (4 in events)==(mode=='control'),events
    page.locator('#exit').click()
    wait(page,"rx.includes('exit')")
    page.close()


if __name__=='__main__':
    with sync_playwright() as pw:
        browser=pw.chromium.launch(channel="chrome")
        connected(browser,'control',apple=True)
        print("ARD preference, username, encrypted response and first frame passed")
        for mode in ('view','control'):
            connected(browser,mode)
            print("Frame, input and disconnect passed:",mode)
        page=viewer(browser,'view')
        handshake(page)
        send(page,b'\x01\x01')
        wait(page,"document.querySelector('#code').textContent.endsWith('SCHEME')")
        page.close()
        page=viewer(browser,'view')
        challenge(page,'incorrect'[:8])
        send(page,struct.pack(">II",1,4)+b'Nope')
        wait(page,"document.querySelector('#code').textContent.endsWith('AUTH')")
        page.locator('#retry').click()
        wait(page,"rx.includes('retry')")
        page.close()
        print("Password failure, no unauthenticated access, retry passed")
        browser.close()
