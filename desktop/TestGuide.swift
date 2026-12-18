import AppKit
@main struct Check {
    @MainActor static func main() throws {
        let app = NSApplication.shared
        app.setActivationPolicy(.accessory)
        let panel = PermissionGuide()
        let view = panel.contentView!
        var screen = 0, input = 0
        panel.screenAction = {screen += 1}
        panel.inputAction = {input += 1}
        let buttons = view.subviews.compactMap { $0 as? NSButton }.filter { $0.title == "打开设置" }
        precondition(buttons.count == 2)
        buttons[0].performClick(nil)
        precondition(screen == 1 && input == 0)
        buttons[1].performClick(nil)
        precondition(screen == 1 && input == 1)
        for ready in [true,false] {
            panel.appearance = NSAppearance(named:ready ? .aqua : .darkAqua)
            panel.update(Permissions(screen:ready,accessibility:false),fresh:nil,active:false)
            view.layoutSubtreeIfNeeded()
            let labels = view.subviews.compactMap { $0 as? NSTextField }.map { $0.stringValue }
            if !ready { precondition(labels.contains { $0.contains("远程连接设置") }) }
            precondition(labels.contains("已授权") == ready)
            precondition(labels.filter { $0 == "未授权" }.count == (ready ? 1 : 2))
            precondition(view.subviews.compactMap { $0 as? NSButton }.contains { $0.title == (ready ? "完成" : "稍后设置") })
        }
        print("Guide action tests passed")
    }
}
