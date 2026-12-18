import AppKit

@main struct SetupTest {
    @MainActor static func main() {
        _ = NSApplication.shared
        let panel = RemoteSetupWindow()
        var calls = [ReadinessAction]()
        panel.route = { calls.append($0) }
        panel.recheck = { calls.append(.none) }
        let actions: [ReadinessAction] = [.screen,.accessibility,.password,.trust,.login,.battery,.energy,.sharing,.restart]
        let rows = ReadinessItem.allCases.enumerated().map { index, item in
            ReadinessResult(item:item, severity:.required, state:.unavailable, detail:item.rawValue,
                            action:index < actions.count ? actions[index] : .none)
        }
        panel.update(rows)
        precondition(!panel.done.isEnabled && panel.labels.count == rows.count)
        for button in panel.buttons { button.performClick(nil) }
        panel.retry.performClick(nil)
        precondition(calls == actions + [.none])
        for appearance in [NSAppearance.Name.aqua,.darkAqua] {
            panel.appearance = NSAppearance(named:appearance)
            let pass = rows.map { ReadinessResult(item:$0.item, severity:.required, state:.pass, detail:"通过", action:.none) }
            panel.update(pass)
            precondition(panel.done.isEnabled && SetupSummary(pass).title == "远程连接已就绪")
            panel.checking()
            precondition(!panel.done.isEnabled && !panel.retry.isEnabled)
            for item in ReadinessItem.allCases {
                let mixed = pass.map { $0.item == item ? ReadinessResult(item:item, severity:.required, state:.action, detail:"待设置", action:.none) : $0 }
                panel.update(mixed)
                precondition(!panel.done.isEnabled)
            }
            panel.update(pass.filter { $0.item != .networkWake && $0.item != .fileVault } + [
                ReadinessResult(item:.fileVault, severity:.limit, state:.unavailable, detail:"启用", action:.none),
                ReadinessResult(item:.networkWake, severity:.limit, state:.unavailable, detail:"未知", action:.battery)])
            precondition(panel.done.isEnabled && panel.labels.last!.textColor != .systemGreen)
            let text = panel.labels.map(\.stringValue).joined()
            precondition(text.contains("MacBook") && text.contains("解锁") && !text.contains("关闭 FileVault"))
            for label in panel.labels { precondition(label.frame.maxX <= label.superview!.bounds.width) }
        }
        panel.update([])
        precondition(!panel.done.isEnabled)
        print("Setup window tests passed")
    }
}
