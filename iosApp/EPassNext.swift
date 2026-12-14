import EPassShared
import SwiftUI

@main
struct EPassNext: App {
    var body: some Scene {
        WindowGroup { DeviceView() }
    }
}

private extension Color {
    init(argb: Int64) {
        self.init(.sRGB, red: Double((argb >> 16) & 255) / 255,
                  green: Double((argb >> 8) & 255) / 255, blue: Double(argb & 255) / 255)
    }
}

private struct LogoStatus: Decodable {
    let source: String
    let gzip_len: Int
    let capacity: Int
}

private struct IdentityHeader: UIViewControllerRepresentable {
    let dark: Bool
    let status: String

    func makeUIViewController(context: Context) -> UIViewController {
        DesignBridgeKt.deviceIdentityController(dark: dark, status: status)
    }

    func updateUIViewController(_ controller: UIViewController, context: Context) {}
}

private final class LocalSession: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask,
                    willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest,
                    completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }
}

private struct DeviceView: View {
    @Environment(\.colorScheme) private var appearance
    @State private var origin = "http://192.168.4.1"
    @State private var token = ""
    @State private var working = false
    @State private var logo: LogoStatus?
    @State private var issue: String?

    private var colors: NextPalette {
        appearance == .dark ? NextDesign.shared.sableOps : NextDesign.shared.loneTrail
    }

    var body: some View {
        NavigationStack {
            Form {
                let status = working ? "正在连接" : (logo == nil ? "等待连接" : "Wi-Fi 已连接")
                IdentityHeader(dark: appearance == .dark, status: status)
                    .id("\(appearance == .dark)-\(status)")
                    .frame(height: 145)
                    .listRowInsets(EdgeInsets())
                    .listRowBackground(Color(argb: colors.panel))
                Section("Wi-Fi 会话") {
                    TextField("设备地址", text: $origin)
                        .keyboardType(.URL).textInputAutocapitalization(.never).autocorrectionDisabled()
                    SecureField("会话令牌", text: $token)
                        .textInputAutocapitalization(.never).autocorrectionDisabled()
                    Button(working ? "查询中…" : "读取开机 Logo 状态") {
                        Task { await queryLogo() }
                    }
                    .disabled(working || token.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
                .listRowBackground(Color(argb: colors.panel))
                .disabled(working)

                if let logo {
                    Section("开机 Logo") {
                        LabeledContent("来源", value: logo.source == "custom" ? "自定义" : "默认")
                        LabeledContent("已用 / 可用", value: "\(logo.gzip_len) / \(logo.capacity) 字节")
                    }
                    .listRowBackground(Color(argb: colors.panel))
                }
                if let issue {
                    Text(issue).foregroundStyle(Color(argb: colors.danger))
                        .listRowBackground(Color(argb: colors.panel))
                }
            }
            .scrollContentBackground(.hidden)
            .background(Color(argb: colors.page))
            .foregroundStyle(Color(argb: colors.ink))
            .tint(Color(argb: colors.actionInk))
            .navigationTitle("设备")
            .navigationBarTitleDisplayMode(.inline)
        }
        .onChange(of: origin) { _ in logo = nil; issue = nil }
        .onChange(of: token) { _ in logo = nil; issue = nil }
    }

    @MainActor private func queryLogo() async {
        working = true
        logo = nil
        issue = nil
        defer { working = false }
        guard var address = URLComponents(string: origin.trimmingCharacters(in: .whitespacesAndNewlines)),
              ["http", "https"].contains(address.scheme?.lowercased() ?? ""),
              let host = address.host, !host.isEmpty,
              address.user == nil, address.password == nil,
              address.path.isEmpty || address.path == "/",
              address.query == nil, address.fragment == nil else {
            issue = "请输入设备地址，例如 http://192.168.4.1"
            return
        }
        let octets = host.split(separator: ".", omittingEmptySubsequences: false).compactMap { UInt8($0) }
        guard octets.count == 4, octets.map({ String($0) }).joined(separator: ".") == host,
              octets[0] == 10 || (octets[0] == 172 && (16...31).contains(octets[1])) ||
                  (octets[0] == 192 && octets[1] == 168) else {
            issue = "请输入设备在当前局域网中的 IPv4 地址"
            return
        }
        address.path = "/v1/boot-logo"
        guard let url = address.url else { issue = "设备地址无效"; return }
        var request = URLRequest(url: url)
        request.timeoutInterval = 12
        request.setValue("Bearer " + token.trimmingCharacters(in: .whitespacesAndNewlines),
                         forHTTPHeaderField: "Authorization")
        let session = URLSession(configuration: .ephemeral, delegate: LocalSession(), delegateQueue: nil)
        defer { session.finishTasksAndInvalidate() }
        do {
            let (body, response) = try await session.data(for: request)
            guard let status = (response as? HTTPURLResponse)?.statusCode, status == 200 else {
                issue = "设备请求失败，HTTP \((response as? HTTPURLResponse)?.statusCode ?? 0)"
                return
            }
            let record = try JSONDecoder().decode(LogoStatus.self, from: body)
            guard ["custom", "default"].contains(record.source), record.gzip_len >= 0,
                  record.gzip_len <= record.capacity, record.capacity <= 65536 else {
                issue = "设备返回的 Logo 状态无效"
                return
            }
            logo = record
        } catch {
            issue = error.localizedDescription
        }
    }
}
