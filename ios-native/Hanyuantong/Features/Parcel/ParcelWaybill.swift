import Foundation
import CryptoKit
import Combine

struct WaybillRecord: Codable, Identifiable {
    let carrier: String
    let number: String
    var trace: [String] = []
    var trackingState = "待核对"
    var traceAt: Date?
    var code: String?
    var codeAt: Date?
    var station: String?
    var address: String?
    var providerStatus: String?
    var locallyTaken = false
    var id: String { carrier + "/" + number }
    var state: String { locallyTaken ? "本机已取" : (code == nil ? trackingState : "待取件") }
    var updated: Date { max(traceAt ?? .distantPast, codeAt ?? .distantPast) }
}

struct WaybillFailure: LocalizedError {
    let reason: String
    init(_ reason: String) { self.reason = reason }
    var errorDescription: String? { reason }
}

@MainActor final class WaybillAccount: ObservableObject {
    private struct Account: Codable {
        let customer: String
        let key: String
        let secret: String
        let grant: UUID
        var records: [String: WaybillRecord]
    }
    private let filename = "parcel-waybill"
    @Published private(set) var records: [WaybillRecord] = []
    @Published private(set) var configured = false
    @Published private(set) var busy = false
    @Published var notice = ""

    private func read() throws -> Account? { try ProtectedStorage().read(filename, as: Account.self) }
    private func present(_ account: Account?) {
        configured = account != nil
        records = account?.records.values.sorted { $0.updated > $1.updated } ?? []
    }
    func reload() {
        do { present(try read()) }
        catch { present(nil); notice = "本机查询记录读取失败，请重试。" }
    }
    private func save(_ account: Account) throws {
        guard try JSONEncoder().encode(account).count <= 1_000_000 else { throw WaybillFailure("本机查询记录已满。") }
        try ProtectedStorage().write(account, name: filename)
        present(account)
    }
    func configure(customer: String, key: String, secret: String) throws {
        func valid(_ input: String) -> Bool {
            (1...512).contains(input.utf8.count) && input.utf8.allSatisfy { (33...126).contains($0) }
        }
        guard valid(customer), valid(key), secret.isEmpty || valid(secret) else { throw WaybillFailure("请核对 Customer、Key 及可选的取件码 Secret。") }
        let previous = try read()
        let keep = previous?.customer == customer && previous?.key == key
        try save(.init(customer: customer, key: key, secret: secret, grant: UUID(), records: keep ? previous?.records ?? [:] : [:]))
    }
    func clear() throws { try ProtectedStorage().remove(filename); present(nil) }
    func mark(_ id: String, taken: Bool) throws {
        guard var account = try read(), account.records[id] != nil else { throw WaybillFailure("账号或记录已变更。") }
        account.records[id]?.locallyTaken = taken
        try save(account)
    }

    func query(carrier: String, number input: String, phone: String, pickup: Bool) async throws {
        guard !busy else { return }
        let number = input.trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
        guard Self.matches(carrier, "[a-z0-9]{1,50}"), Self.matches(number, "[A-Z0-9][A-Z0-9-]{3,31}"),
              number.contains(where: { $0.isNumber }) else { throw WaybillFailure("请填写完整运单号并选择承运商。") }
        if pickup {
            guard Self.matches(phone, "1[3-9][0-9]{9}") else { throw WaybillFailure("查询取件码需填本人收件手机号。") }
        } else if !phone.isEmpty && !Self.matches(phone, "([0-9]{4}|1[3-9][0-9]{9})") {
            throw WaybillFailure("请核对手机号或后四位。")
        }
        guard let account = try read() else { throw WaybillFailure("请先配置本人的快递100账号。") }
        let id = carrier + "/" + number
        if !pickup, let time = account.records[id]?.traceAt, (0..<1800).contains(Date().timeIntervalSince(time)) {
            throw WaybillFailure("本单半小时内已查询，请查看上次查询记录。")
        }
        let fields: [String: String]
        let url: URL
        if pickup {
            guard !account.secret.isEmpty else { throw WaybillFailure("请先配置已开通取件码服务的 Secret。") }
            let param = try Self.json(["kuaidicom": carrier, "kuaidinum": number, "receiverPhone": phone])
            let time = String(Int64(Date().timeIntervalSince1970 * 1000))
            fields = ["method": "pickupCodeQuery", "key": account.key, "t": time, "param": param,
                      "sign": Self.md5(param + time + account.key + account.secret)]
            url = URL(string: "https://api.kuaidi100.com/pickupCode/query")!
        } else {
            var params = ["com": carrier, "num": number, "show": "0", "order": "desc"]
            if !phone.isEmpty { params["phone"] = phone }
            let param = try Self.json(params)
            fields = ["customer": account.customer, "param": param, "sign": Self.md5(param + account.key + account.customer)]
            url = URL(string: "https://poll.kuaidi100.com/poll/query.do")!
        }
        busy = true
        defer { busy = false }
        let reply = try await ParcelHTTP.send(url, fields, nil)
        guard (200...299).contains(reply.status) else { throw WaybillFailure("快递100返回 HTTP \(reply.status)。") }
        guard var current = try read(), current.grant == account.grant else { throw WaybillFailure("账号已变更，请重新查询。") }
        guard let data = try JSONSerialization.jsonObject(with: reply.data) as? [String: Any] else { throw WaybillFailure("服务商响应格式无效。") }
        var row = current.records[id] ?? .init(carrier: carrier, number: number)
        try Self.apply(data, pickup: pickup, to: &row, now: Date())
        current.records[id] = row
        try save(current)
    }

    private static func json(_ params: [String: String]) throws -> String {
        String(decoding: try JSONSerialization.data(withJSONObject: params, options: [.sortedKeys]), as: UTF8.self)
    }
    private static func md5(_ text: String) -> String {
        Insecure.MD5.hash(data: Data(text.utf8)).map { String(format: "%02X", $0) }.joined()
    }
    private static func matches(_ text: String, _ pattern: String) -> Bool {
        !text.isEmpty && text.range(of: pattern, options: [.regularExpression, .anchored]) == text.startIndex..<text.endIndex
    }
    private static func clean(_ value: Any?, _ limit: Int) -> String? {
        guard let raw = value as? String else { return nil }
        let text = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        return !text.isEmpty && text.count <= limit && text.rangeOfCharacter(from: .controlCharacters) == nil ? text : nil
    }
    static func apply(_ data: [String: Any], pickup: Bool, to row: inout WaybillRecord, now: Date) throws {
        func value(_ name: String) -> String { data[name] as? String ?? (data[name] as? NSNumber)?.stringValue ?? "" }
        func rejection(_ code: String) -> WaybillFailure {
            WaybillFailure(matches(code, "[0-9]{1,6}") ? "服务商拒绝查询（\(code)）。" : "服务商未确认查询成功。")
        }
        if pickup {
            guard value("code") == "200", (data["success"] as? Bool) == true else {
                switch value("code") {
                case "10002": throw WaybillFailure("收件信息与服务商记录不匹配。")
                case "10005": throw WaybillFailure("此单未提前订阅取件码服务。")
                case "30002", "30003": throw WaybillFailure("服务商拒绝签名或凭据，请核对设置。")
                default: throw rejection(value("code"))
                }
            }
            guard let item = data["data"] as? [String: Any], item["kuaidinum"] as? String == row.number,
                  item["kuaidicom"] as? String == row.carrier else { throw WaybillFailure("服务商返回的运单不匹配。") }
            guard let code = clean(item["pickUpCode"], 64) else { throw WaybillFailure("服务商本次未返回取件码。") }
            row.code = code
            row.station = clean(item["pickUpStation"], 280)
            row.address = clean(item["pickUpAddress"], 280)
            row.providerStatus = clean(item["statusDesc"], 280)
            row.codeAt = now
        } else {
            guard value("status") == "200", (data["result"] as? Bool) != false,
                  data["returnCode"] == nil || value("returnCode") == "200" else {
                throw rejection(data["returnCode"] == nil ? value("status") : value("returnCode"))
            }
            guard (data["nu"] as? String)?.uppercased() == row.number, data["com"] as? String == row.carrier else {
                throw WaybillFailure("服务商返回的运单不匹配。")
            }
            let nodes = (data["data"] as? [[String: Any]] ?? []).prefix(100).compactMap { event -> String? in
                guard let description = clean(event["context"], 1024) else { return nil }
                return [clean(event["ftime"], 40) ?? clean(event["time"], 40), description].compactMap { $0 }.joined(separator: "  ")
            }
            guard !nodes.isEmpty else { throw WaybillFailure("本次未返回可显示的物流轨迹。") }
            switch value("state") {
            case "3": row.trackingState = "已签收"
            case "0", "1", "5": row.trackingState = "运输中"
            default: row.trackingState = "待核对"
            }
            row.trace = nodes
            row.traceAt = now
        }
    }
}
