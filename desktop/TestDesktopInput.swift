import AppKit

@main struct TestDesktopInput {
    @MainActor static func main() {
        var events = [CGEvent]()
        let device = DesktopInput { events.append($0) }
        let bounds = CGRect(x:-100,y:20,width:101,height:51)
        func send(_ kind:String, _ x:Double = 1, _ y:Double = 0, value:String? = nil) {
            device.send(Input(kind:kind,x:x,y:y,value:value), to:bounds)
        }
        send("drag")
        send("down", .nan)
        send("shortcut", value:"Cmd+Cmd+Z")
        send("shortcut", value:"Cmd+Unknown")
        precondition(events.isEmpty)
        send("move")
        send("down")
        send("drag",0,1)
        device.release()
        send("up")
        precondition(events.map(\.type) == [.mouseMoved,.leftMouseDown,.leftMouseDragged,.leftMouseUp])
        precondition(events.last?.location == CGPoint(x:-100,y:70))
        send("double")
        precondition(events.suffix(4).map { $0.getIntegerValueField(.mouseEventClickState) } == [1,1,2,2])
        send("scroll", -12, 24)
        precondition(events.last?.getIntegerValueField(.scrollWheelEventPointDeltaAxis2) == -12)
        send("shortcut", value:"Cmd+Shift+Z")
        precondition(events.last?.flags.contains([.maskCommand,.maskShift]) == true)
        precondition(events.last?.getIntegerValueField(.keyboardEventKeycode) == 6)
        print("Desktop input tests passed")
    }
}
