import AppKit

@main struct TestDeviceManager {
    @MainActor static func main() {
        let first = TrustedPhone(fingerprint:Data(repeating:0x12,count:32),control:true)
        let second = TrustedPhone(fingerprint:Data(repeating:0x34,count:32),control:true)
        let now = Date()
        let a = TrustedPhoneRecord(phone:first,firstSeen:now,lastSeen:now)
        let b = TrustedPhoneRecord(phone:second,firstSeen:now,lastSeen:now,remoteCurtain:true)
        let model = DeviceManagerModel()
        model.update(records:[a,b], live:[second.fingerprint], controller:second.fingerprint,
                     history:["12-21 10:10:00  3434-3434 · 控制 · 已结束 · 2 秒","未验证设备"], restriction:nil)
        precondition(model.records.first?.phone == second)
        precondition(model.records.first?.curtainAllowed == true && !b.automatic)
        precondition(model.records.last?.curtainAllowed == false)
        precondition(model.matches("3434").map(\.offset) == [0])
        precondition(model.matches("未验证").map(\.offset) == [1])
        precondition(model.matches("").count == 2)
        model.filter = .ended
        precondition(model.matches("").map(\.offset) == [0])
        model.filter = .incomplete
        precondition(model.matches("").map(\.offset) == [1])
        model.showHistory(for:second)
        precondition(model.page == .history && model.matches(model.query).map(\.offset) == [0])
        precondition(OwnerSegments.isLocal(0))
        precondition(!OwnerSegments.isLocal(nil) && !OwnerSegments.isLocal(99))
        print("Device management selection, status, source and filtering passed")
    }
}
