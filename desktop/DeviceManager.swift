import AppKit
import SwiftUI

@MainActor final class DeviceManagerModel: ObservableObject {
    enum Page: Int { case phones, history }
    enum Filter: String, CaseIterable { case all = "全部", ended = "已结束", incomplete = "未连通" }
    @Published var page = Page.phones
    @Published var query = ""
    @Published var filter = Filter.all
    @Published var feedback = ""
    @Published private(set) var records: [TrustedPhoneRecord] = []
    @Published private(set) var live = Set<Data>()
    @Published private(set) var controller: Data?
    @Published private(set) var history = [String]()
    @Published private(set) var restriction: String?

    var configure: ((TrustedPhoneRecord, Bool, Bool, Bool) -> Void)?
    var revoke: ((TrustedPhone) -> Void)?
    var disconnect: ((TrustedPhone) -> Void)?
    var delete: ((Int, String) -> Void)?
    var clear: (() -> Void)?
    var close: (() -> Void)?

    func showHistory(for phone: TrustedPhone) {
        query = phone.code
        filter = .all
        feedback = ""
        page = .history
    }

    func update(records: [TrustedPhoneRecord], live: Set<Data>, controller: Data?,
                history: [String], restriction: String?) {
        let ordered = records.sorted { a, b in
            let rank: (Data) -> Int = { $0 == controller ? 0 : live.contains($0) ? 1 : 2 }
            let left = rank(a.phone.fingerprint), right = rank(b.phone.fingerprint)
            return left == right ? a.lastSeen > b.lastSeen : left < right
        }
        if self.records != ordered { self.records = ordered }
        if self.live != live { self.live = live }
        if self.controller != controller { self.controller = controller }
        if self.history != history { self.history = history }
        if self.restriction != restriction { self.restriction = restriction }
    }

    func matches(_ search: String) -> [(offset: Int, element: String)] {
        let key = search.trimmingCharacters(in: .whitespacesAndNewlines)
        return history.enumerated().filter { _, line in
            let ended = line.contains(" · 已结束 · ")
            return (filter == .all || (filter == .ended) == ended)
                && (key.isEmpty || line.localizedCaseInsensitiveContains(key))
        }
    }
}

// Capture the source when the control receives mouseDown. A menu action's
// NSApp.currentEvent can already have changed by the time it is delivered.
@MainActor final class OwnerSegments: NSSegmentedControl {
    var requested: ((Bool, Bool) -> Void)?
    var saved = false
    private var local = false
    static func isLocal(_ pid: Int64?) -> Bool { pid == 0 }

    override func mouseDown(with event: NSEvent) {
        local = Self.isLocal(event.cgEvent?.getIntegerValueField(.eventSourceUnixProcessID))
        defer { local = false }
        super.mouseDown(with: event)
    }

    @objc func choose() {
        let enable = selectedSegment == 1
        selectedSegment = saved ? 1 : 0
        if enable != saved { requested?(enable,local) }
    }
}

private struct PermissionChoice: NSViewRepresentable {
    let title: String
    let enabled: Bool
    let locked: Bool
    let change: (Bool, Bool) -> Void

    func makeNSView(context: Context) -> OwnerSegments {
        let control = OwnerSegments(labels: ["关闭", "打开"], trackingMode: .selectOne,
                                    target: nil, action: #selector(OwnerSegments.choose))
        control.target = control
        control.segmentStyle = .rounded
        control.setWidth(60, forSegment: 0)
        control.setWidth(60, forSegment: 1)
        return control
    }

    func updateNSView(_ view: OwnerSegments, context: Context) {
        view.saved = enabled
        view.selectedSegment = enabled ? 1 : 0
        view.requested = change
        view.isEnabled = !locked
        view.setAccessibilityLabel(title)
    }
}

struct DeviceManagerView: View {
    @ObservedObject var model: DeviceManagerModel

    var body: some View {
        VStack(spacing: 14) {
            Picker("管理", selection: $model.page) {
                Text("已信任手机  \(model.records.count)").tag(DeviceManagerModel.Page.phones)
                Text("连接记录  \(model.history.count)").tag(DeviceManagerModel.Page.history)
            }.labelsHidden().pickerStyle(.segmented).frame(width: 324)
            if model.page == .phones { phones } else { history }
            Divider()
            HStack {
                Text(model.feedback).foregroundStyle(.secondary).lineLimit(2)
                Spacer()
                Button("完成") { model.close?() }.keyboardShortcut(.cancelAction)
            }
        }
        .onChange(of: model.page) { _ in model.feedback = "" }
        .padding(20)
        .frame(minWidth: 620, idealWidth: 680, minHeight: 440, idealHeight: 540)
    }

    private var phones: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text(model.restriction ?? "请核对手机配对码。打开遮罩授权须在 Mac 本机验证身份。")
                .foregroundStyle(.secondary)
            if model.records.isEmpty {
                empty("iphone", "暂无已信任手机")
            } else {
                ScrollView {
                    VStack(spacing: 12) {
                        ForEach(model.records, id: \.phone.fingerprint) { record in
                            device(record)
                        }
                    }.padding(.trailing, 4)
                }
            }
        }
    }

    private func device(_ record: TrustedPhoneRecord) -> some View {
        let phone = record.phone
        let online = model.live.contains(phone.fingerprint)
        let active = model.controller == phone.fingerprint
        return VStack(alignment: .leading, spacing: 10) {
            HStack {
                Image(systemName: "iphone").font(.title2).foregroundStyle(Color.accentColor)
                Text(phone.code).font(.system(.headline, design: .monospaced))
                Text(active ? "正在控制" : online ? "在线" : "离线")
                    .font(.caption.bold()).foregroundStyle(online ? Color.green : Color.secondary)
                    .padding(.horizontal, 8).padding(.vertical, 3)
                    .background((online ? Color.green : Color.secondary).opacity(0.12), in: Capsule())
                Text(phone.control ? "查看和控制" : "仅查看").foregroundStyle(.secondary)
                Spacer()
                Button("记录") { model.showHistory(for:phone) }
                if online { Button("断开") { model.disconnect?(phone) } }
                Button("撤销信任", role: .destructive) { model.revoke?(phone) }

            }
            Text("首次信任 \(record.firstSeen.formatted())    最近连接 \(record.lastSeen.formatted())")
                .font(.caption).foregroundStyle(.secondary)
            if phone.control {
                Divider()
                permission(record, auto: false, title: "允许手机开关", hint: "在手机上手动开启或解除隐私遮罩")
                permission(record, auto: true, title: "连接时自动开启", hint: "下次以控制模式连接时自动尝试遮挡")
            }
        }
        .padding(16)
        .background(Color(nsColor: .controlBackgroundColor), in: RoundedRectangle(cornerRadius: 12))
        .overlay(RoundedRectangle(cornerRadius: 12).stroke(active ? Color.accentColor.opacity(0.55) : Color.secondary.opacity(0.2)))
        .padding(1)
    }

    private func permission(_ record: TrustedPhoneRecord, auto: Bool, title: String, hint: String) -> some View {
        HStack {
            VStack(alignment: .leading, spacing: 2) {
                Text(title)
                Text(hint).font(.caption).foregroundStyle(.secondary)
            }
            Spacer()
            PermissionChoice(title: title, enabled: auto ? record.automatic : record.curtainAllowed,
                             locked: model.restriction != nil) { enable, local in
                model.configure?(record,auto,enable,local)
            }.frame(width: 128, height: 28)
        }
    }

    private var history: some View {
        let entries = model.matches(model.query)
        return VStack(alignment: .leading, spacing: 12) {
            HStack {
                TextField("搜索配对码、时间或结果", text: $model.query)
                    .textFieldStyle(.roundedBorder)
                Picker("结果", selection: $model.filter) {
                    ForEach(DeviceManagerModel.Filter.allCases,id:\.self) { Text($0.rawValue).tag($0) }
                }.labelsHidden().pickerStyle(.segmented).frame(width: 212)
            }
            HStack {
                Text("共 \(entries.count) 条匹配 · 本机保留最近 50 条").foregroundStyle(.secondary)
                Spacer()
                Button("清空全部记录…",role:.destructive) { model.clear?() }.disabled(model.history.isEmpty)
            }
            if entries.isEmpty {
                empty("clock", model.history.isEmpty ? "暂无连接记录" : "没有匹配的记录")
            } else {
                List(entries, id:\.offset) { index,line in
                    let parts = line.components(separatedBy:"  ")
                    let ended = line.contains(" · 已结束 · ")
                    HStack(spacing: 12) {
                        Image(systemName: ended ? "clock" : "exclamationmark.circle")
                            .foregroundStyle(ended ? Color.secondary : Color.orange)
                        VStack(alignment:.leading,spacing:3) {
                            Text(parts.count > 1 ? parts.dropFirst().joined(separator:"  ") : line)
                            if parts.count > 1 { Text(parts[0]).font(.caption).foregroundStyle(.secondary) }
                        }
                        Spacer()
                        Button { model.delete?(index,line) } label: { Image(systemName:"trash") }
                            .buttonStyle(.borderless).help("删除这条记录").accessibilityLabel("删除这条记录")
                    }.padding(.vertical,5)
                }.listStyle(.inset)
            }
        }
    }

    private func empty(_ icon: String, _ label: String) -> some View {
        VStack(spacing: 12) {
            Image(systemName:icon).font(.largeTitle)
            Text(label)
        }.foregroundStyle(.secondary).frame(maxWidth:.infinity,maxHeight:.infinity)
    }
}
