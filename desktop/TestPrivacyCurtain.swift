import AppKit

@main struct TestPrivacyCurtain {
    @MainActor static func main() throws {
        var exitGuard = CurtainExit()
        precondition(exitGuard.release() && !exitGuard.requestLock())
        exitGuard.covered()
        precondition(!exitGuard.release() && exitGuard.requestLock())
        precondition(!exitGuard.requestLock() && exitGuard.protecting)
        precondition(!exitGuard.release(locked:false) && !exitGuard.release(locked:nil))
        precondition(!exitGuard.release(phone:true))
        exitGuard.timeout()
        precondition(exitGuard.protecting && !exitGuard.release())
        precondition(exitGuard.requestLock() && exitGuard.release(locked:true))
        exitGuard.covered()
        precondition(exitGuard.requestLock() && exitGuard.release(owner:true))
        exitGuard.covered()
        precondition(exitGuard.release(phone:true))
        print("Curtain lock confirmation, timeout, retry and owner recovery passed")
        var state = CurtainState()
        precondition(!state.active && !state.paused && !state.visible)
        precondition(state.begin(eligible: false) == nil)
        let denied = state.begin(eligible: true)!
        precondition(state.paused && !state.visible)
        precondition(!state.authorize(denied, approved: false) && !state.active)
        let old = state.begin(eligible: true)!
        state.check(valid: false)
        let current = state.begin(eligible: true)!
        precondition(!state.authorize(old, approved: true))
        precondition(!state.show(current, excluded: true))
        precondition(state.authorize(current, approved: true))
        precondition(!state.show(current, excluded: false) && !state.active)
        for manual in [true, false] {
            let token = state.begin(eligible: true)!
            precondition(state.begin(eligible: true) == nil)
            precondition(state.authorize(token, approved: true) && !state.paused)
            precondition(state.show(token, excluded: true) && state.visible && !state.paused)
            precondition(state.beginReveal() == token && state.paused)
            precondition(!state.finishReveal(token, approved: false) && !state.paused)
            state.check(valid: true)
            precondition(state.visible)
            if manual { precondition(state.beginReveal() == token && state.finishReveal(token, approved: true)) } else { state.check(valid: false) }
            precondition(!state.active && !state.show(token, excluded: true))
        }
        for missingShade in [true, false] {
            let token = state.begin(eligible: true)!
            precondition(state.authorize(token, approved: true))
            precondition(state.show(token, excluded: true))
            state.checkSpace(shadeVisible: true, controlsVisible: true)
            precondition(state.visible && state.token == token)
            let start = ContinuousClock.now
            state.checkSpace(shadeVisible: !missingShade, controlsVisible: missingShade, now: start)
            precondition(state.active && state.checkingCoverage && state.status == "pending")
            state.checkSpace(shadeVisible: true, controlsVisible: true, now: start + .milliseconds(450))
            precondition(state.token == token && state.status == "on")
            state.checkSpace(shadeVisible: false, controlsVisible: false, now: start + .seconds(1))
            state.checkSpace(shadeVisible: false, controlsVisible: false, now: start + .seconds(2))
            precondition(state.active && state.status == "pending")
            state.checkSpace(shadeVisible: false, controlsVisible: false, now: start + .seconds(3))
            precondition(!state.active && state.status == "off")
            let next = state.begin(eligible: true)!
            precondition(state.authorize(next, approved: true) && state.show(next, excluded: true))
            state.checkSpace(shadeVisible: false, controlsVisible: true)
            state.check(valid: false)
            precondition(!state.active && !state.checkingCoverage)
        }
        print("Privacy curtain lifecycle passed")
        _ = NSApplication.shared
        let secondary = NSRect(x:-1920,y:48,width:1920,height:1032)
        let bar = CurtainControls.placement(in:secondary)
        precondition(secondary.contains(bar) && bar.midX == secondary.midX)
        let panel = PrivacyCurtain.panel()
        precondition(panel.level.rawValue > NSWindow.Level.mainMenu.rawValue)
        precondition(panel.level.rawValue > Int(CGWindowLevelForKey(.dockWindow)))
        precondition(panel.collectionBehavior.contains([.canJoinAllSpaces,.fullScreenAuxiliary]))
        for display in NSScreen.screens {
            panel.setFrame(display.frame,display:false)
            precondition(panel.frame == display.frame)
            let extended = PrivacyCurtain.shadeFrame(display.frame, screenCount:1)
            panel.setFrame(extended,display:false)
            precondition(panel.frame == extended && extended.midX == display.frame.midX)
            for offset in [-display.frame.width-100, -20, 0, 20, display.frame.width+100] {
                precondition(extended.offsetBy(dx:offset,dy:0).contains(display.frame))
            }
            precondition(PrivacyCurtain.shadeFrame(display.frame,screenCount:2) == display.frame)
        }
        let area = CGRect(x:0,y:0,width:1920,height:1080)
        // Dock position only affects the available space for actions.
        // All four edges remain protected in every layout.
        let layouts = [
            CGRect(x:53,y:0,width:1867,height:1055),
            CGRect(x:0,y:0,width:1867,height:1055),
            CGRect(x:0,y:77,width:1920,height:978),
            CGRect(x:0,y:0,width:1920,height:1055),
            area
        ]
        for workArea in layouts {
            let buttons = CurtainControls.placement(in:workArea)
            precondition(workArea.contains(buttons))
            let guardArea = CurtainPointerArea(display:area,controls:buttons,screen:area)
            for edge in [CGPoint(x:1,y:540),CGPoint(x:1919,y:540),CGPoint(x:960,y:1),CGPoint(x:960,y:1079)] {
                precondition(guardArea.blocks(edge,remote:false))
                precondition(!guardArea.blocks(edge,remote:true))
            }
            precondition(!guardArea.blocks(CGPoint(x:buttons.midX,y:area.maxY-buttons.midY),remote:false))
        }
        let strip = CGRect(x:728,y:90,width:464,height:72)
        let guardArea = CurtainPointerArea(display:area,controls:strip,screen:area)
        precondition(guardArea.controls.minY == 918)
        let scaled = CurtainPointerArea(display:CGRect(x:-960,y:-120,width:960,height:516),
                                        controls:bar,screen:secondary)
        precondition(scaled.controls.midX == -480 && scaled.controls.maxY == 388)
        precondition(!scaled.blocks(CGPoint(x:-480,y:370),remote:false))
        precondition(guardArea.blocks(CGPoint(x:720,y:1076), remote:false))
        precondition(guardArea.blocks(CGPoint(x:112,y:8), remote:false))
        precondition(!guardArea.blocks(CGPoint(x:112,y:8), remote:true))
        precondition(!guardArea.blocks(CGPoint(x:980,y:950), remote:false))
        precondition(!guardArea.blocks(CGPoint(x:-50,y:120), remote:false))
        let content = CurtainControls(frame:.zero)
        panel.contentView = content
        panel.setFrame(bar,display:false)
        content.layoutSubtreeIfNeeded()
        precondition(content.bounds.size == bar.size)
        for button in [content.reveal,content.stop] {
            let pt = NSPoint(x:button.frame.midX,y:button.frame.midY)
            precondition(content.hitTest(pt) === button)
        }
        for (width,height) in [(1440,900),(1024,620),(400,480),(320,240)] {
            let frame = NSRect(x:0,y:0,width:width,height:height)
            let rect = CurtainControls.placement(in:frame)
            precondition(frame.contains(rect))
            let controls = CurtainControls(frame:NSRect(origin:.zero,size:rect.size))
            controls.layoutSubtreeIfNeeded()
            precondition(controls.bounds.contains(controls.reveal.frame))
            precondition(controls.bounds.contains(controls.stop.frame))
            precondition(!controls.reveal.frame.intersects(controls.stop.frame))
            precondition(controls.stop.frame.height >= 40 && controls.reveal.frame.height >= 40)
            precondition(controls.reveal.title == "本机显示桌面" && controls.stop.title == "停止共享")
            guard let dir = ProcessInfo.processInfo.environment["VG_CURTAIN_PREVIEW"] else { continue }
            let canvas = CurtainBackdrop(frame:frame)
            controls.frame = rect
            canvas.addSubview(controls)
            let bitmap = canvas.bitmapImageRepForCachingDisplay(in:frame)!
            canvas.cacheDisplay(in:frame,to:bitmap)
            let path = URL(fileURLWithPath:dir).appendingPathComponent("curtain-\(width).png")
            try bitmap.representation(using:.png,properties:[:])!.write(to:path)
        }
        print("Curtain layout and click targets passed")
    }
}
