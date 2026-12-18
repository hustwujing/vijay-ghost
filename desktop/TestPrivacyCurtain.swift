import Foundation

@main struct TestPrivacyCurtain {
    static func main() {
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
            precondition(state.authorize(token, approved: true) && state.paused)
            precondition(state.show(token, excluded: true) && state.visible && !state.paused)
            state.check(valid: true)
            precondition(state.visible)
            if manual { state.end() } else { state.check(valid: false) }
            precondition(!state.active && !state.show(token, excluded: true))
        }
        print("Privacy curtain lifecycle passed")
    }
}
