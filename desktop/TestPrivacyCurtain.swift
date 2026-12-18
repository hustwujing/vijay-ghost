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
            state.checkSpace(shadeVisible: !missingShade, controlsVisible: missingShade)
            precondition(!state.active)
        }
        print("Privacy curtain lifecycle passed")
    }
}
