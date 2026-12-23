import AppKit

private enum CurtainPalette {
    static let mint = NSColor(srgbRed:0.40, green:1, blue:0.86, alpha:1)
    static let ice = NSColor(srgbRed:0.91, green:0.97, blue:1, alpha:1)
    static let coral = NSColor(srgbRed:1, green:0.60, blue:0.62, alpha:1)
    static let slate = NSColor(srgbRed:0.62, green:0.72, blue:0.81, alpha:1)
    static let night = NSColor(srgbRed:0.018, green:0.035, blue:0.069, alpha:1)

    static func text(_ value:String, at center:NSPoint, font:NSFont, color:NSColor, tracking:CGFloat = 0) {
        let attributes: [NSAttributedString.Key:Any] = [.font:font, .foregroundColor:color, .kern:tracking]
        let size = value.size(withAttributes:attributes)
        value.draw(at:NSPoint(x:round(center.x - size.width/2), y:round(center.y - size.height/2)),
                   withAttributes:attributes)
    }
}

// This opaque surface is excluded from capture. It has no timers or desktop imagery.
final class CurtainBackdrop: NSView {
    override var isOpaque: Bool { true }
    override func draw(_ dirtyRect:NSRect) {
        let w = bounds.width, h = bounds.height
        let controls = CurtainControls.placement(in:bounds)
        let free = h - controls.maxY
        let scale = min(1.35, min(w / 408, free / 508))
        let center = NSPoint(x:bounds.midX, y:controls.maxY + free * 0.57)
        CurtainPalette.night.setFill()
        bounds.fill()
        guard scale > 0 else { return }
        let teal = NSColor(srgbRed:0.028,green:0.17,blue:0.215,alpha:1)
        NSGradient(starting:teal,ending:CurtainPalette.night)?.draw(
            fromCenter:center,radius:0,toCenter:center,radius:max(300,min(w,h)*0.72),options:[])
        if free < 255 {
            CurtainPalette.text("隐私遮罩已开启",at:center,font:.systemFont(ofSize:19,weight:.semibold),color:CurtainPalette.ice)
            return
        }
        let mint = CurtainPalette.mint
        let step = round(26 * scale)
        for x in stride(from:round(center.x.truncatingRemainder(dividingBy:step)),to:w,by:step) {
            for y in stride(from:round(center.y.truncatingRemainder(dividingBy:step)),to:h,by:step) {
                let distance = hypot(x-center.x, y-center.y)
                let opacity = min(1, max(0, (distance/scale - 152)/160))
                mint.withAlphaComponent(0.11 * opacity).setFill()
                NSRect(x:x,y:y,width:1,height:1).fill()
            }
        }

        NSGraphicsContext.saveGraphicsState()
        defer { NSGraphicsContext.restoreGraphicsState() }
        let transform = NSAffineTransform()
        transform.translateX(by:center.x,yBy:center.y)
        transform.scale(by:scale)
        transform.concat()
        let context = NSGraphicsContext.current!.cgContext
        func point(_ radius:CGFloat,_ angle:CGFloat) -> NSPoint {
            let r = angle * .pi/180
            return NSPoint(x:radius*cos(r),y:radius*sin(r))
        }
        func arc(_ radius:CGFloat,_ start:CGFloat,_ end:CGFloat,_ alpha:CGFloat,_ width:CGFloat = 1) {
            let path = NSBezierPath()
            path.appendArc(withCenter:.zero,radius:radius,startAngle:start,endAngle:end)
            path.lineCapStyle = .round
            path.lineWidth = width
            mint.withAlphaComponent(alpha).setStroke()
            path.stroke()
        }
        arc(115,0,360,0.12)
        arc(93,0,360,0.24)
        arc(79,0,360,0.13)
        for i in 0..<96 {
            let angle = CGFloat(i)*3.75
            let tick = NSBezierPath()
            tick.move(to:point(104,angle))
            tick.line(to:point(i%8 == 0 ? 111 : 106,angle))
            mint.withAlphaComponent(i%8 == 0 ? 0.55 : 0.22).setStroke()
            tick.stroke()
        }
        context.saveGState()
        context.setShadow(offset:.zero,blur:9,color:mint.cgColor)
        for base: CGFloat in [0,180] {
            arc(93,base+22,base+69,0.95,2)
            arc(115,base+125,base+151,0.6)
            let node = point(93,base+22)
            mint.setFill()
            NSBezierPath(ovalIn:NSRect(x:node.x-3,y:node.y-3,width:6,height:6)).fill()
        }
        context.restoreGState()

        // A translucent shield over a solid background, with an illuminated rim.
        let shield = NSBezierPath()
        shield.move(to:NSPoint(x:0,y:55))
        shield.curve(to:NSPoint(x:44,y:36),controlPoint1:NSPoint(x:16,y:44),controlPoint2:NSPoint(x:29,y:39))
        shield.curve(to:NSPoint(x:0,y:-54),controlPoint1:NSPoint(x:45,y:-7),controlPoint2:NSPoint(x:39,y:-31))
        shield.curve(to:NSPoint(x:-44,y:36),controlPoint1:NSPoint(x:-39,y:-31),controlPoint2:NSPoint(x:-45,y:-7))
        shield.curve(to:NSPoint(x:0,y:55),controlPoint1:NSPoint(x:-29,y:39),controlPoint2:NSPoint(x:-16,y:44))
        shield.close()
        NSGradient(starting:mint.withAlphaComponent(0.32),ending:mint.withAlphaComponent(0.035))?
            .draw(in:shield,angle:-65)
        context.saveGState()
        context.setShadow(offset:.zero,blur:12,color:mint.cgColor)
        shield.lineWidth = 2
        mint.setStroke()
        shield.stroke()
        context.restoreGState()
        let shackle = NSBezierPath()
        shackle.appendArc(withCenter:NSPoint(x:0,y:13),radius:11,startAngle:0,endAngle:180)
        shackle.line(to:NSPoint(x:-11,y:4))
        shackle.move(to:NSPoint(x:11,y:13))
        shackle.line(to:NSPoint(x:11,y:4))
        shackle.lineWidth = 4
        CurtainPalette.ice.setStroke()
        shackle.stroke()
        mint.setFill()
        NSBezierPath(roundedRect:NSRect(x:-18,y:-19,width:36,height:26),xRadius:6,yRadius:6).fill()
        teal.setFill()
        NSBezierPath(roundedRect:NSRect(x:-2,y:-11,width:4,height:10),xRadius:2,yRadius:2).fill()

        CurtainPalette.text("VIJAY GHOST",at:NSPoint(x:0,y:153),
            font:.monospacedSystemFont(ofSize:11,weight:.medium),color:mint,tracking:3.5)
        CurtainPalette.text("隐私遮罩已开启",at:NSPoint(x:0,y:-160),
            font:.systemFont(ofSize:30,weight:.semibold),color:CurtainPalette.ice,tracking:1.2)
        CurtainPalette.text("手机仍可查看和控制桌面",at:NSPoint(x:0,y:-201),
            font:.systemFont(ofSize:max(16,13/scale)),color:CurtainPalette.slate)
        CurtainPalette.text("本机键盘仍可操作 · 遮罩不等于锁屏",at:NSPoint(x:0,y:min(-228,-201-18/scale)),
            font:.systemFont(ofSize:max(13,12/scale)),color:CurtainPalette.slate)
    }
}

private final class CurtainButton: NSButton {
    private let danger: Bool
    private var hovered = false
    private var tracking: NSTrackingArea?
    init(_ title:String, danger:Bool) {
        self.danger = danger
        super.init(frame:.zero)
        self.title = title
        isBordered = false
        setButtonType(.momentaryChange)
        setAccessibilityLabel(title)
        toolTip = danger ? "立即停止共享，确认 Mac 锁屏后移除遮罩" : "验证本机身份后显示桌面，手机保持连接"
    }
    required init?(coder:NSCoder) { fatalError() }
    override func updateTrackingAreas() {
        super.updateTrackingAreas()
        if let tracking { removeTrackingArea(tracking) }
        let area = NSTrackingArea(rect:.zero, options:[.activeAlways,.mouseEnteredAndExited,.inVisibleRect],
                                  owner:self,userInfo:nil)
        addTrackingArea(area)
        tracking = area
    }
    override func mouseEntered(with event:NSEvent) { hovered = true; needsDisplay = true }
    override func mouseExited(with event:NSEvent) { hovered = false; needsDisplay = true }

    override func draw(_ dirtyRect:NSRect) {
        let color = danger ? CurtainPalette.coral : CurtainPalette.mint
        let box = NSBezierPath(roundedRect:bounds.insetBy(dx:0.5,dy:0.5),xRadius:11,yRadius:11)
        color.withAlphaComponent(isHighlighted ? 0.31 : hovered ? 0.21 : 0.11).setFill()
        box.fill()
        color.withAlphaComponent(hovered ? 0.8 : 0.36).setStroke()
        box.stroke()
        let font = NSFont.systemFont(ofSize:14,weight:.medium)
        let labelWidth = title.size(withAttributes:[.font:font]).width
        let icon = NSImage(systemSymbolName:danger ? "stop.fill" : "lock.open",accessibilityDescription:nil)?
            .withSymbolConfiguration(.init(paletteColors:[color]))
        if let icon, bounds.width > labelWidth + 31 {
            let origin = bounds.midX - (labelWidth+24)/2
            let height = danger ? CGFloat(12) : min(17,17*icon.size.height/icon.size.width)
            let width = height*icon.size.width/icon.size.height
            icon.draw(in:NSRect(x:origin,y:bounds.midY-height/2,width:width,height:height),
                      from:.zero,operation:.sourceOver,fraction:1,respectFlipped:true,hints:nil)
            CurtainPalette.text(title,at:NSPoint(x:bounds.midX+12,y:bounds.midY),font:font,color:color)
        } else {
            CurtainPalette.text(title,at:NSPoint(x:bounds.midX,y:bounds.midY),font:font,color:color)
        }
    }
}

final class CurtainControls: NSView {
    private var status = "远程共享中"
    func setStopped(waiting:Bool) {
        status = waiting ? "正在锁屏" : "请手动锁屏"
        setAccessibilityLabel("共享已停止，" + status)
        reveal.toolTip = "共享已停止，验证本机身份后显示桌面"
        stop.title = waiting ? "锁屏中" : "重试锁屏"
        stop.toolTip = "如未锁屏，请按 Control + Command + Q，或验证本机身份后显示桌面"
        stop.isEnabled = !waiting
        needsDisplay = true
    }
    func setSharing() {
        status = "远程共享中"
        setAccessibilityLabel(status)
        reveal.toolTip = "验证本机身份后显示桌面，手机保持连接"
        stop.title = "停止共享"
        stop.toolTip = "立即停止共享，确认 Mac 锁屏后移除遮罩"
        stop.isEnabled = true
        needsDisplay = true
    }
    let reveal: NSButton = CurtainButton("本机显示桌面",danger:false)
    let stop: NSButton = CurtainButton("停止共享",danger:true)

    static func placement(in screen:NSRect) -> NSRect {
        let width = max(0,min(466,screen.width-24))
        return NSRect(x:floor(screen.midX-width/2),y:screen.minY+16,
                      width:width,height:width<430 ? 108 : 72)
    }

    override init(frame:NSRect) {
        super.init(frame:frame)
        addSubview(reveal)
        addSubview(stop)
        setAccessibilityLabel("远程共享中")
    }
    required init?(coder:NSCoder) { fatalError() }

    override func layout() {
        super.layout()
        guard bounds.width >= 236 else { return }
        let narrow = bounds.width < 430
        let left:CGFloat = narrow ? 12 : 156
        let primary = floor((bounds.width-left-22)*0.556)
        let y:CGFloat = narrow ? 12 : 14
        reveal.frame = NSRect(x:left,y:y,width:primary,height:44)
        stop.frame = NSRect(x:reveal.frame.maxX+10,y:y,width:bounds.width-reveal.frame.maxX-22,height:44)
    }

    override func draw(_ dirtyRect:NSRect) {
        let box = NSBezierPath(roundedRect:bounds.insetBy(dx:0.5,dy:0.5),xRadius:19,yRadius:19)
        NSColor(srgbRed:0.055,green:0.098,blue:0.157,alpha:1).setFill()
        box.fill()
        CurtainPalette.slate.withAlphaComponent(0.33).setStroke()
        box.stroke()
        let narrow = bounds.width < 430
        let x = narrow ? bounds.midX-54 : 22
        let y = narrow ? bounds.maxY-27 : bounds.midY
        CurtainPalette.mint.withAlphaComponent(0.16).setFill()
        NSBezierPath(ovalIn:NSRect(x:x-9,y:y-9,width:18,height:18)).fill()
        CurtainPalette.mint.setFill()
        NSBezierPath(ovalIn:NSRect(x:x-4,y:y-4,width:8,height:8)).fill()
        CurtainPalette.text(status,at:NSPoint(x:x+60,y:y),
                            font:.systemFont(ofSize:16,weight:.semibold),color:CurtainPalette.ice)
        if !narrow {
            CurtainPalette.slate.withAlphaComponent(0.26).setFill()
            NSRect(x:137,y:22,width:1,height:28).fill()
        }
    }
}
