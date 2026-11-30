import XCTest
@testable import Hanyuantong

final class ParcelProviderTests: XCTestCase {
    @MainActor func testExplicitEmptyAndUnrecognizedRuyiListAreDifferent() throws {
        let date = Date(timeIntervalSince1970: 1)
        XCTAssertThrowsError(try RuyiParcels.normalize([:], cabinet: false, now: date))
        XCTAssertTrue(try RuyiParcels.normalize(["waitTakeOrderResponseList": []], cabinet: false, now: date).isEmpty)
    }
    @MainActor func testRefusedLookupKeepsOriginalRecord() {
        var row = WaybillRecord(carrier: "carrier", number: "UNIT00001")
        row.trace = ["unit"]
        XCTAssertThrowsError(try WaybillAccount.apply(["code":"10005","success":false], pickup: true, to: &row, now: Date()))
        XCTAssertEqual(row.trace, ["unit"])
        XCTAssertNil(row.code)
    }
}
