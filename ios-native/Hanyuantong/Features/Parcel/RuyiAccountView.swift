import SwiftUI
import UIKit

struct RuyiSection: View {
    @ObservedObject var account: RuyiParcels
    var body: some View {
        Section("如意邻里") {
            NavigationLink { RuyiAccountView(account: account) } label: {
                Label(account.connected ? "账号和身份码" : "登录如意邻里", systemImage: "barcode")
            }
            if !account.notice.isEmpty { Text(account.notice).font(.footnote).foregroundStyle(.secondary) }
        }.privacySensitive().onAppear { account.reload() }
    }
}
struct RuyiDetail: View {
    @ObservedObject var account: RuyiParcels
    let id: String
    @Environment(\.scenePhase) private var phase
    @State private var enlarge = false
    @State private var message = ""
    @State private var loading = false
    var body: some View {
        List {
            if phase == .active, let item = account.records.first(where: { $0.id == id }) {
                if let code = item.code {
                    HStack {
                        Button(code) { enlarge = true }.font(.largeTitle.bold().monospacedDigit())
                        Spacer()
                        Button("复制") {
                            UIPasteboard.general.setItems([["public.utf8-plain-text": code]], options: [.localOnly: true, .expirationDate: Date().addingTimeInterval(60)])
                            message = "已复制取件码"
                        }
                    }.buttonStyle(.borderless)
                    .sheet(isPresented: $enlarge) {
                        if phase == .active {
                            VStack { Text(code).font(.system(size: 64, weight: .bold, design: .monospaced)).minimumScaleFactor(0.3); Button("关闭") { enlarge = false } }
                                .padding().privacySensitive().presentationDetents([.medium])
                        }
                    }
                }
                LabeledContent("运单号", value: item.number)
                LabeledContent("来源", value: "如意邻里")
                LabeledContent("状态", value: account.taken.contains(id) ? "本机已取" : (item.pending ? "待取件" : "平台已取件"))
                if let name = item.carrier { LabeledContent("承运商", value: name) }
                if let name = item.station { LabeledContent("驿站", value: name) }
                if let address = item.address { LabeledContent("地址", value: address) }
                if let arrival = item.arrival { LabeledContent("入库时间", value: arrival) }
                LabeledContent("上次同步", value: item.observed.formatted())
                if let detail = account.details[id] {
                    if let status = detail.status { LabeledContent("平台状态", value: status) }
                    LabeledContent("详情查询", value: detail.observed.formatted())
                    ForEach(detail.trace.indices, id: \.self) { Text(detail.trace[$0]) }
                }
                Button(loading ? "正在查询…" : "查询如意邻里详情") {
                    guard !loading else { return }; loading = true
                    Task {
                        defer { loading = false }
                        do { try await account.queryDetail(id); message = "详情已更新。" }
                        catch { message = (error as? RuyiParcels.Failure)?.text ?? "详情查询失败，请重试。" }
                    }
                }.disabled(loading)
                Button(account.taken.contains(id) ? "撤销本机已取" : "标记本机已取") {
                    do { try account.mark(id) } catch { message = "修改失败，请重试。" }
                }
                if !message.isEmpty { Text(message).font(.footnote) }
            }
        }.privacySensitive().navigationTitle("包裹详情").onChange(of: phase) { if $0 != .active { enlarge = false } }
    }
}
private struct RuyiAccountView: View {
    @ObservedObject var account: RuyiParcels
    @Environment(\.scenePhase) private var phase
    @AppStorage("parcel.ruyi.list.auto") private var autoSync = false
    @AppStorage("parcel.ruyi.identity.seconds") private var seconds = 0
    @State private var phone = ""
    @State private var answer = ""
    @State private var sms = ""
    @State private var issuedTo = ""
    @State private var ticket = ""
    @State private var picture: UIImage?
    @State private var identity: UIImage?
    @State private var fetched: Date?
    @State private var busy = false
    @State private var visible = false
    @State private var generation = UUID()
    @State private var enlarged = false
    @State private var clearing = false
    @State private var lastSms = Date.distantPast

    var body: some View {
        Form {
            if phase == .active {
                if account.connected {
                    if let identity {
                        Button { enlarged = true } label: {
                            Image(uiImage: identity).interpolation(.none).resizable().scaledToFit().accessibilityLabel("本人身份码，点按放大")
                        }
                        if let fetched { Text("获取于 " + fetched.formatted() + " · 平台未提供截止时间").font(.caption) }
                    }
                    Button("刷新本人身份码") { Task { await barcode() } }
                    Picker("身份码自动刷新", selection: $seconds) {
                        Text("关闭").tag(0); Text("每60秒").tag(60); Text("每180秒").tag(180)
                    }
                    Button("同步本人驿站及柜机包裹") {
                        Task { await perform("列表") { account.notice = try await account.refresh() } }
                    }
                    Toggle("本页每5分钟同步包裹", isOn: $autoSync)
                    Button("退出并清除如意邻里数据", role: .destructive) { clearing = true }
                } else {
                    Section {
                        TextField("本人手机号", text: $phone).keyboardType(.phonePad).textContentType(.telephoneNumber)
                        Button(picture == nil ? "获取图形验证码" : "更换图形验证码") {
                            Task { await perform("图形码") {
                                let (next, bitmap) = try await account.challenge()
                                ticket = next; picture = bitmap; answer = ""; issuedTo = ""
                            } }
                        }
                        if let picture {
                            Image(uiImage: picture).resizable().scaledToFit().frame(maxHeight: 65).accessibilityLabel("图形验证码")
                            TextField("图中字符", text: $answer).textInputAutocapitalization(.never).autocorrectionDisabled()
                            Button("发送短信验证码") {
                                let number = phone
                                Task { await perform("短信") {
                                    guard Date().timeIntervalSince(lastSms) >= 60 else { throw RuyiParcels.Failure("请稍后再发送。") }
                                    try await account.send(phone: number, ticket: ticket, answer: answer)
                                    issuedTo = number; lastSms = Date(); account.notice = "平台已确认短信请求。"
                                } }
                            }
                        }
                        if !issuedTo.isEmpty && phone == issuedTo {
                            SecureField("短信验证码", text: $sms).keyboardType(.numberPad).textContentType(.oneTimeCode)
                            Button("登录并查询本人包裹") {
                                Task { await perform("登录") {
                                    try await account.login(phone: issuedTo, sms: sms)
                                    wipe()
                                    account.notice = try await account.refresh()
                                } }
                            }
                        }
                    } footer: { Text("本人手机号通过如意邻里验证。身份码来自圆通账号服务，包裹由如意邻里驿站服务查询。验证码仅用于本次登录。") }
                }
            }
            if busy { ProgressView("正在请求…") }
            if !account.notice.isEmpty { Text(account.notice).font(.footnote) }
            if !account.events.isEmpty {
                ShareLink(item: account.events.joined(separator: "\n")) { Label("导出脱敏诊断", systemImage: "square.and.arrow.up") }
            }
        }.disabled(busy).privacySensitive().navigationTitle("如意邻里")
        .onAppear { visible = true }
        .onDisappear { visible = false; hide() }
        .onChange(of: phase) { if $0 != .active { hide() } }
        .task(id: "\(seconds)-\(phase == .active)-\(account.connected)") {
            guard [60,180].contains(seconds), phase == .active, account.connected else { return }
            while !Task.isCancelled {
                do { try await Task.sleep(nanoseconds: UInt64(seconds) * 1_000_000_000) } catch { return }
                if visible && !busy { await barcode() }
            }
        }
        .task(id: "\(autoSync)-\(phase == .active)-\(account.connected)") {
            guard autoSync, phase == .active, account.connected else { return }
            while !Task.isCancelled {
                do { try await Task.sleep(nanoseconds: 300_000_000_000) } catch { return }
                if visible && !busy { await perform("列表") { account.notice = try await account.refresh() } }
            }
        }
        .sheet(isPresented: $enlarged) {
            if phase == .active, let identity {
                VStack(spacing: 28) {
                    Text("如意邻里身份码").font(.headline)
                    Image(uiImage: identity).interpolation(.none).resizable().scaledToFit()
                    Button("关闭") { enlarged = false }
                }.padding().privacySensitive().presentationDetents([.medium])
            }
        }
        .confirmationDialog("清除此账号和包裹缓存？", isPresented: $clearing) {
            Button("清除", role: .destructive) {
                do { try account.logout(); wipe(); hide(); account.notice = "已清除本机账号。" }
                catch { account.notice = "清除失败，请重试。" }
            }
        }
    }
    private func wipe() { ticket = ""; phone = ""; answer = ""; sms = ""; issuedTo = ""; picture = nil }
    private func hide() { generation = UUID(); identity = nil; enlarged = false }
    @MainActor private func barcode() async {
        guard !busy else { return }
        let started = generation
        identity = nil
        await perform("身份码") {
            let image = try await account.identity()
            if phase == .active && visible && generation == started { identity = image; fetched = Date() }
        }
    }
    @MainActor private func perform(_ label: String, _ block: () async throws -> Void) async {
        guard !busy else { return }
        busy = true; account.notice = ""
        defer { busy = false }
        do { try await block(); account.log(label, success: !account.notice.contains("：")) }
        catch {
            account.notice = (error as? RuyiParcels.Failure)?.text ?? "网络、响应或本机存储异常，请重试。"
            account.log(label, success: false)
        }
    }
}
