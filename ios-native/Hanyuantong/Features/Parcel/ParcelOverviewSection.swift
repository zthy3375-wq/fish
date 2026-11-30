import SwiftUI

/// An in-memory projection of current grants. A logout removes that source immediately.
struct ParcelOverviewSection: View {
    @ObservedObject var ruyi: RuyiParcels
    @ObservedObject var lookup: WaybillAccount
    @Environment(\.scenePhase) private var phase
    @State private var category = "待取件"
    @State private var provider = ""
    @State private var station = ""
    private struct Entry: Identifiable {
        var ruyi: RuyiParcel?
        var tracking: WaybillRecord?
        let id: String
        var number: String { ruyi?.number ?? tracking?.number ?? "" }
        var place: String { ruyi?.station ?? tracking?.station ?? "" }
        var sources: [String] { [ruyi == nil ? nil : "如意邻里", tracking == nil ? nil : "快递100"].compactMap { $0 } }
        var codes: Set<String> { Set([ruyi?.code, tracking?.code].compactMap { $0 }) }
        var updated: Date { max(ruyi?.observed ?? .distantPast, tracking?.updated ?? .distantPast) }
        func state(_ taken: Set<String>) -> String {
            if taken.contains(number) || tracking?.locallyTaken == true { return "已签收 / 已取" }
            if let ruyi { return ruyi.pending ? "待取件" : "已签收 / 已取" }
            if tracking?.state == "已签收" { return "已签收 / 已取" }
            return tracking?.state ?? "待核对"
        }
    }
    private var items: [Entry] {
        let groups = Dictionary(grouping: lookup.records, by: \.number)
        var joined: Set<String> = []
        var rows: [Entry] = []
        for item in ruyi.records {
            let possible = groups[item.number] ?? []
            let complete = item.number.range(of: #"^[A-Z0-9][A-Z0-9-]{7,31}$"#, options: .regularExpression) != nil && item.number.contains(where: { $0.isNumber })
            let matches = possible.filter { bill in
                guard let carrier = item.carrier, !carrier.isEmpty else { return true }
                let name = WaybillQueryForm.name(for: bill.carrier)
                return carrier == bill.carrier || carrier == name || (name.count >= 2 && carrier.hasPrefix(name))
            }
            let bill = complete && possible.count == 1 && matches.count == 1 ? matches[0] : nil
            if let bill { joined.insert(bill.id) }
            rows.append(.init(ruyi: item, tracking: bill, id: "ruyi/" + item.id))
        }
        rows += lookup.records.filter { !joined.contains($0.id) }.map { Entry(ruyi: nil, tracking: $0, id: "kd100/" + $0.id) }
        return rows.sorted { $0.updated == $1.updated ? $0.id < $1.id : $0.updated > $1.updated }
    }

    var body: some View {
        let all = items
        let stations = Array(Set(all.map(\.place).filter { !$0.isEmpty })).sorted()
        let providers = Array(Set(all.flatMap(\.sources))).sorted()
        if phase == .active && !all.isEmpty {
            Section("我的包裹") {
                Picker("状态", selection: $category) {
                    ForEach(["待取件","运输中","已签收 / 已取","待核对","全部"], id: \.self) { Text($0) }
                }
                if !providers.isEmpty {
                    Picker("来源", selection: $provider) {
                        Text("全部来源").tag(""); ForEach(providers, id: \.self) { Text($0) }
                    }
                }
                if !stations.isEmpty {
                    Picker("驿站", selection: $station) {
                        Text("全部驿站").tag(""); ForEach(stations, id: \.self) { Text($0) }
                    }
                }
                let filtered = all.filter {
                    (category == "全部" || category == $0.state(ruyi.taken)) &&
                    (station.isEmpty || !stations.contains(station) || $0.place == station) &&
                    (provider.isEmpty || !providers.contains(provider) || $0.sources.contains(provider))
                }
                ForEach(filtered) { entry in
                    NavigationLink {
                        if let r = entry.ruyi, let bill = entry.tracking {
                            List {
                                NavigationLink("如意邻里 · 驿站记录") { RuyiDetail(account: ruyi, id: r.id) }
                                NavigationLink("快递100 · 单票记录") { WaybillDetail(account: lookup, id: bill.id) }
                            }.navigationTitle("包裹来源")
                        } else if let r = entry.ruyi { RuyiDetail(account: ruyi, id: r.id) }
                        else if let bill = entry.tracking { WaybillDetail(account: lookup, id: bill.id) }
                    } label: {
                      VStack(alignment: .leading, spacing: 6) {
                        if entry.codes.count > 1 { Text("来源取件码不一致，请核对").foregroundStyle(.secondary) }
                        else if let code = entry.codes.first { Text(code).font(.title2.bold().monospacedDigit()) }
                        Text(entry.number).font(.body.monospacedDigit())
                        Text([entry.place, entry.state(ruyi.taken)].filter { !$0.isEmpty }.joined(separator: " · ")).font(.caption)
                        Text(entry.sources.joined(separator: " · ")).font(.caption2).foregroundStyle(.secondary)
                      }
                    }
                }
                if filtered.isEmpty { Text("当前筛选下暂无包裹").foregroundStyle(.secondary) }
            }.privacySensitive()
            .onChange(of: stations) { if !$0.contains(station) { station = "" } }
            .onChange(of: providers) { if !$0.contains(provider) { provider = "" } }
        }
    }
}
