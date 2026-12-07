import XCTest
@testable import TetherCore

final class CallGuardTests: XCTestCase {
    func testNewCallAfterAnEndedOneIsNeverBlocked() {
        var g = HangUpGuard()
        g.hungUp("aaaa1111", at: Date())
        XCTAssertEqual(g.check(cid: "bbbb2222", ended: false), .pass)     // the next call rings / dials normally
        XCTAssertEqual(g.check(cid: "bbbb2222", ended: true), .pass)
    }

    func testLateStatesForAHungUpCallAreDropped() {
        var g = HangUpGuard()
        let t = Date()
        g.hungUp("c1", at: t)
        XCTAssertEqual(g.check(cid: "c1", ended: false, now: t.addingTimeInterval(0.5)), .drop)
        XCTAssertEqual(g.check(cid: "c1", ended: false, now: t.addingTimeInterval(2.5)), .dropAndResend)
        XCTAssertEqual(g.check(cid: "c1", ended: false, now: t.addingTimeInterval(3)), .drop)   // re-armed
        XCTAssertEqual(g.check(cid: "c1", ended: true, now: t.addingTimeInterval(4)), .pass)
        XCTAssertEqual(g.check(cid: "c1", ended: false, now: t.addingTimeInterval(4.5)), .drop, "a late state after the end")
        XCTAssertEqual(g.check(cid: "c1", ended: false, now: t.addingTimeInterval(33)), .drop)
        XCTAssertFalse(g.contains("c1"), "forgotten after 30 s")
    }

    /// 2026-12-06: the network took 5.2 s to confirm a hang-up; Android reverted the call to active after its 5 s wait,
    /// after the iPhone had already shown it ended, and the revert showed the call again as "active elsewhere".
    func testARevertedHangUpAfterTheEndIsNotShownAgain() {
        var g = HangUpGuard()
        let t = Date()
        g.hungUp("c1", at: t)
        XCTAssertEqual(g.check(cid: "c1", ended: true, now: t.addingTimeInterval(0.1)), .pass)
        XCTAssertEqual(g.check(cid: "c1", ended: false, now: t.addingTimeInterval(5.2)), .dropAndResend, "hang up again")
        XCTAssertEqual(g.check(cid: "c1", ended: true, now: t.addingTimeInterval(5.4)), .pass)
    }

    func testLinkDropResetsEverything() {
        var g = HangUpGuard()
        g.hungUp("c1"); g.reset()
        XCTAssertEqual(g.check(cid: "c1", ended: false), .pass)
    }
}
