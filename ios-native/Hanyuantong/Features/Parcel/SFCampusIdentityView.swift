import SwiftUI
import SafariServices

/// Safari handles the carrier's login, challenge and issuance on its original HTTPS page.
struct SFCampusIdentityView: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> SFSafariViewController {
        let url = URL(string: "https://mcs-mimp-web.sf-express.com/origin/a/mimp-member-right/campusZoneId")!
        let controller = SFSafariViewController(url: url)
        controller.dismissButtonStyle = .close
        return controller
    }
    func updateUIViewController(_ controller: SFSafariViewController, context: Context) {}
}
