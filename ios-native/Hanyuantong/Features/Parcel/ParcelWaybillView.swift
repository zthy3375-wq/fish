import SwiftUI
import UIKit

struct ParcelWaybillSection: View {
    @ObservedObject var account: WaybillAccount
    @Environment(\.scenePhase) private var phase
    @State private var query = false
    @State private var settings = false
    @State private var category = "待取件"
    @State private var station = ""
    private var stations: [String] { Array(Set(account.records.compactMap(\.station))).sorted() }
    private var visible: [WaybillRecord] {
        account.records.filter { record in
            (category == "全部" || record.state == category || category == "已签收" && record.locallyTaken) &&
                (station.isEmpty || record.station == station)
        }
    }

    var body: some View {
        Section {
            Button { if account.configured { query = true } else { settings = true } } label: {
                Label("按运单号查询", systemImage: "magnifyingglass")
            }
            if !account.records.isEmpty && phase == .active {
                Picker("包裹状态", selection: $category) {
                    ForEach(["待取件", "运输中", "已签收", "待核对", "全部"], id: \.self) { Text($0) }
                }
                if !stations.isEmpty {
                    Picker("驿站", selection: $station) {
                        Text("全部驿站").tag("")
                        ForEach(stations, id: \.self) { Text($0) }
                    }
                }
                ForEach(visible) { record in
                    NavigationLink {
                        WaybillDetail(account: account, id: record.id)
                    } label: {
                        VStack(alignment: .leading, spacing: 5) {
                            if let code = record.code {
                                Text(code).font(.title2.bold().monospacedDigit())
                            }
                            Text(record.number).font(.body.monospacedDigit())
                            Text([record.station, record.state, "快递100"].compactMap { $0 }.joined(separator: " · "))
                                .font(.caption).foregroundStyle(.secondary)
                        }.privacySensitive()
                    }
                }
                if visible.isEmpty { Text("当前筛选下暂无包裹").foregroundStyle(.secondary) }
            }
            if !account.notice.isEmpty { Text(account.notice).font(.footnote).foregroundStyle(.secondary) }
        } header: { Text("单票查询") }
        Section {
            Button("快递100查询账号") { settings = true }
        }
        .sheet(isPresented: $settings) { WaybillSettings(account: account) }
        .sheet(isPresented: $query) {
            WaybillQueryForm(account: account) {
                station = ""
                category = "全部"
            }
        }
        .onAppear { account.reload() }
        .onChange(of: stations) { values in if !values.contains(station) { station = "" } }
    }
}

private struct WaybillDetail: View {
    @ObservedObject var account: WaybillAccount
    let id: String
    @Environment(\.scenePhase) private var phase
    @State private var enlarged = false
    @State private var notice = ""
    private var item: WaybillRecord? { account.records.first { $0.id == id } }
    var body: some View {
        List {
            if phase == .active, let item {
                Section {
                    if let code = item.code {
                        HStack {
                            Button(code) { enlarged = true }.font(.title.bold().monospacedDigit()).accessibilityHint("放大取件码")
                            Spacer()
                            Button("复制") {
                                UIPasteboard.general.setItems([["public.utf8-plain-text": code]], options:
                                    [.localOnly: true, .expirationDate: Date().addingTimeInterval(60)])
                                notice = "已复制取件码"
                            }
                        }.buttonStyle(.borderless)
                    }
                    LabeledContent("状态", value: item.state)
                    LabeledContent("来源", value: "快递100")
                    LabeledContent("承运商", value: WaybillQueryForm.name(for: item.carrier))
                    LabeledContent("运单号", value: item.number)
                    if let station = item.station { LabeledContent("驿站", value: station) }
                    if let address = item.address { LabeledContent("地址", value: address) }
                    if let status = item.providerStatus { LabeledContent("驿站状态", value: status) }
                    if let time = item.codeAt { LabeledContent("取件码查询", value: time.formatted()) }
                    if let time = item.traceAt { LabeledContent("轨迹查询", value: time.formatted()) }
                    Button(item.locallyTaken ? "撤销本机已取" : "标记本机已取") {
                        do { try account.mark(id, taken: !item.locallyTaken) }
                        catch { notice = "修改失败，请重试。" }
                    }
                    if !notice.isEmpty { Text(notice).font(.footnote) }
                }
                Section("物流轨迹") {
                    if item.trace.isEmpty { Text("尚未取得轨迹").foregroundStyle(.secondary) }
                    ForEach(item.trace.indices, id: \.self) { Text(item.trace[$0]) }
                }
            }
        }.privacySensitive().navigationTitle("包裹详情")
        .onChange(of: phase) { if $0 != .active { enlarged = false } }
        .sheet(isPresented: $enlarged) {
            if phase == .active {
                VStack(spacing: 24) {
                    Text("取件码").font(.headline)
                    Text(item?.code ?? "").font(.system(size: 64, weight: .bold, design: .monospaced))
                        .minimumScaleFactor(0.3).multilineTextAlignment(.center)
                    Button("关闭") { enlarged = false }
                }.padding().privacySensitive().presentationDetents([.medium])
            }
        }
    }
}

private struct WaybillSettings: View {
    @ObservedObject var account: WaybillAccount
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var phase
    @State private var customer = ""
    @State private var key = ""
    @State private var secret = ""
    @State private var notice = ""
    @State private var clear = false
    var body: some View {
        NavigationStack {
            Form {
                if phase == .active {
                    Section {
                        SecureField("Customer", text: $customer)
                        SecureField("Key", text: $key)
                        SecureField("取件码 Secret（可选）", text: $secret)
                    } footer: { Text("使用本人持有的快递100凭据。更换账号会清除上一个账号的查询记录。") }
                    .textInputAutocapitalization(.never).autocorrectionDisabled()
                    Button("保存到本机") {
                        do { try account.configure(customer: customer, key: key, secret: secret); dismiss() }
                        catch { notice = (error as? WaybillFailure)?.reason ?? "无法保存本机凭据。" }
                    }
                    if account.configured { Button("清除账号及查询记录", role: .destructive) { clear = true } }
                    if !notice.isEmpty { Text(notice).foregroundStyle(.secondary) }
                }
            }.privacySensitive().navigationTitle("快递100查询账号").navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("关闭") { dismiss() } } }
            .confirmationDialog("清除本机快递100账号和查询记录？", isPresented: $clear) {
                Button("清除", role: .destructive) {
                    do { try account.clear(); dismiss() } catch { notice = "清除失败，请重试。" }
                }
            }
        }
    }
}

private struct WaybillQueryForm: View {
    @ObservedObject var account: WaybillAccount
    let completed: () -> Void
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var phase
    @State private var carrier = "zhongtong"
    @State private var custom = ""
    @State private var number = ""
    @State private var phone = ""
    @State private var pickup = false
    @State private var notice = ""
    static let carriers = [("zhongtong","中通"),("yuantong","圆通"),("yunda","韵达"),("shentong","申通"),
                           ("shunfeng","顺丰"),("jd","京东物流"),("jtexpress","极兔"),("ems","邮政 EMS"),("","其他")]
    static func name(for code: String) -> String { carriers.first { $0.0 == code }?.1 ?? code }
    var body: some View {
        NavigationStack {
            Form {
                if phase == .active {
                    Section {
                        TextField("完整运单号", text: $number).textInputAutocapitalization(.characters)
                        Picker("承运商", selection: $carrier) {
                            ForEach(Self.carriers.map { $0.0 }, id: \.self) { Text(Self.name(for: $0)).tag($0) }
                        }
                        if carrier.isEmpty { TextField("快递100承运商编码", text: $custom).textInputAutocapitalization(.never) }
                        Toggle("查询已订阅运单的取件码", isOn: $pickup)
                        TextField(pickup ? "本人收件手机号" : "手机号或后四位（按需填写）", text: $phone).keyboardType(.numberPad)
                    } footer: { Text("仅查询本人包裹。单号和所填手机号将直发快递100，服务商可能扣除账号额度。") }
                    Button(account.busy ? "正在查询…" : "查询本人运单") {
                        Task {
                            do {
                                try await account.query(carrier: carrier.isEmpty ? custom : carrier, number: number, phone: phone, pickup: pickup)
                                completed()
                                dismiss()
                            } catch { notice = (error as? WaybillFailure)?.reason ?? "网络、响应或本机存储异常，请重试。" }
                        }
                    }.disabled(account.busy)
                    if !notice.isEmpty { Text(notice).font(.footnote).foregroundStyle(.secondary) }
                }
            }.privacySensitive().autocorrectionDisabled().navigationTitle("按运单号查询").navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("关闭") { dismiss() } } }
        }
    }
}
