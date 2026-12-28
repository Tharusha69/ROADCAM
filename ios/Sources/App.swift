import UIKit
import WebKit
import Photos

@main
class AppDelegate: UIResponder, UIApplicationDelegate {
    var window: UIWindow?
    func application(_ a: UIApplication, didFinishLaunchingWithOptions o: [UIApplication.LaunchOptionsKey: Any]?) -> Bool {
        window = UIWindow(frame: UIScreen.main.bounds)
        window?.rootViewController = WebController()
        window?.makeKeyAndVisible()
        return true
    }
}

let fm = FileManager.default
let docs = fm.urls(for: .documentDirectory, in: .userDomainMask)[0]
let support = fm.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
let uploads = support.appendingPathComponent("uploads")
let temp = fm.temporaryDirectory

/// Serves roadcam://app/... from the bundled public folder and stored photos
class LocalFiles: NSObject, WKURLSchemeHandler {
    func webView(_ w: WKWebView, start task: WKURLSchemeTask) {
        let url = task.request.url!
        let path = url.path.isEmpty || url.path == "/" ? "/index.html" : url.path
        let file = path.hasPrefix("/uploads/")
            ? uploads.appendingPathComponent(url.lastPathComponent)
            : Bundle.main.bundleURL.appendingPathComponent("public" + path)
        let types = ["html": "text/html", "js": "application/javascript", "css": "text/css", "svg": "image/svg+xml",
                     "json": "application/json", "jpg": "image/jpeg", "jpeg": "image/jpeg", "png": "image/png",
                     "webmanifest": "application/manifest+json"]
        let data = path.contains("..") ? nil : try? Data(contentsOf: file)
        let res = HTTPURLResponse(url: url, statusCode: data == nil ? 404 : 200, httpVersion: "HTTP/1.1",
            headerFields: ["Content-Type": types[file.pathExtension.lowercased()] ?? "application/octet-stream",
                           "Content-Length": String(data?.count ?? 0), "Cache-Control": "no-cache"])!
        task.didReceive(res)
        task.didReceive(data ?? Data())
        task.didFinish()
    }
    func webView(_ w: WKWebView, stop task: WKURLSchemeTask) {}
}

/// window.AndroidApp for iOS, so the existing web code works unchanged
let shim = """
(function(){
  function send(m){ return window.webkit.messageHandlers.rc.postMessage(m); }
  window.AndroidApp = {
    info: function(){ return JSON.stringify({versionName:'1.0', versionCode:1, standalone:true}); },
    standalone: function(){ return true; },
    systemIsDark: function(){ return matchMedia('(prefers-color-scheme: dark)').matches; },
    setTheme: function(m){ send({a:'theme', mode:m}); },
    toast: function(){}, clearCache: function(){ send({a:'cache'}); },
    fileBegin: function(n, mime){ var t = Date.now() + '-' + Math.random().toString(36).slice(2); send({a:'begin', t:t, name:n, mime:mime}); return t; },
    fileChunk: function(t, d){ send({a:'chunk', t:t, data:d}); },
    fileEnd: function(t, mode){ return send({a:'end', t:t, mode:mode}); },
    deleteStored: function(n){ send({a:'delete', name:n}); },
    clearQueue: function(){ send({a:'clear'}); },
    shareQueued: function(){ send({a:'share'}); },
    checkUpdate: function(){}, installUpdate: function(){}
  };
  document.addEventListener('DOMContentLoaded', function(){
    var s = document.createElement('style');
    s.textContent = 'input[type=date],input[type=time]{-webkit-appearance:none!important;appearance:none!important;box-sizing:border-box!important;min-width:0!important;max-width:100%!important;min-height:44px}input[type=date]::-webkit-date-and-time-value{margin:0;min-height:1.4em}#btnCheckUpd,#btnInstallUpd,[onclick="RCNative.install(true)"]{display:none!important}';
    document.head.appendChild(s);
  });
})();
"""

class WebController: UIViewController, WKScriptMessageHandlerWithReply, WKUIDelegate {
    var web: WKWebView!
    var incoming: [String: (name: String, mime: String, data: Data)] = [:]
    var queue: [URL] = []
    var darkBars = true
    override var preferredStatusBarStyle: UIStatusBarStyle { darkBars ? .lightContent : .darkContent }

    override func viewDidLoad() {
        super.viewDidLoad()
        try? fm.createDirectory(at: uploads, withIntermediateDirectories: true)
        let c = WKWebViewConfiguration()
        c.setURLSchemeHandler(LocalFiles(), forURLScheme: "roadcam")
        c.allowsInlineMediaPlayback = true
        c.mediaTypesRequiringUserActionForPlayback = []
        c.userContentController.addScriptMessageHandler(self, contentWorld: .page, name: "rc")
        c.userContentController.addUserScript(WKUserScript(source: shim, injectionTime: .atDocumentStart, forMainFrameOnly: true))
        web = WKWebView(frame: .zero, configuration: c)
        web.uiDelegate = self
        web.isOpaque = false
        web.backgroundColor = .clear
        web.translatesAutoresizingMaskIntoConstraints = false
        view.backgroundColor = .systemBackground
        view.addSubview(web)
        let g = view.safeAreaLayoutGuide
        NSLayoutConstraint.activate([
            web.topAnchor.constraint(equalTo: g.topAnchor), web.bottomAnchor.constraint(equalTo: g.bottomAnchor),
            web.leadingAnchor.constraint(equalTo: g.leadingAnchor), web.trailingAnchor.constraint(equalTo: g.trailingAnchor)])
        web.load(URLRequest(url: URL(string: "roadcam://app/index.html")!))
    }

    func safe(_ n: String) -> String {
        let s = (n as NSString).lastPathComponent.replacingOccurrences(of: "[^A-Za-z0-9._-]", with: "_", options: .regularExpression)
        return s.isEmpty || s.hasPrefix(".") ? "RoadCam_\(Int(Date().timeIntervalSince1970)).jpg" : s
    }

    func userContentController(_ u: WKUserContentController, didReceive msg: WKScriptMessage,
                               replyHandler reply: @escaping (Any?, String?) -> Void) {
        guard let m = msg.body as? [String: Any], let a = m["a"] as? String else { return reply(nil, "bad message") }
        let t = m["t"] as? String ?? ""
        switch a {
        case "begin":
            incoming[t] = (safe(m["name"] as? String ?? ""), m["mime"] as? String ?? "", Data())
        case "chunk":
            if let d = Data(base64Encoded: m["data"] as? String ?? "") { incoming[t]?.data.append(d) }
        case "end":
            guard let f = incoming.removeValue(forKey: t) else { return reply("ERR unknown token", nil) }
            finish(f, mode: m["mode"] as? String ?? "", reply: reply)
            return
        case "delete":
            try? fm.removeItem(at: uploads.appendingPathComponent(safe(m["name"] as? String ?? "")))
        case "clear":
            queue.forEach { try? fm.removeItem(at: $0) }
            queue = []
        case "share":
            if !queue.isEmpty {
                let s = UIActivityViewController(activityItems: queue, applicationActivities: nil)
                s.popoverPresentationController?.sourceView = view
                s.popoverPresentationController?.sourceRect = CGRect(x: view.bounds.midX, y: view.bounds.midY, width: 1, height: 1)
                present(s, animated: true)
            }
        case "theme":
            darkBars = (m["mode"] as? String) == "dark"
            view.backgroundColor = darkBars ? UIColor(white: 0.043, alpha: 1) : UIColor(white: 0.955, alpha: 1)
            setNeedsStatusBarAppearanceUpdate()
        case "cache":
            WKWebsiteDataStore.default().removeData(ofTypes: [WKWebsiteDataTypeMemoryCache, WKWebsiteDataTypeDiskCache],
                                                    modifiedSince: .distantPast) {}
        default: break
        }
        reply("OK", nil)
    }

    func finish(_ f: (name: String, mime: String, data: Data), mode: String, reply: @escaping (Any?, String?) -> Void) {
        do {
            if mode == "store" { try f.data.write(to: uploads.appendingPathComponent(f.name)) }
            else if mode == "queue" {
                let url = temp.appendingPathComponent(f.name)
                try f.data.write(to: url)
                queue.append(url)
            } else if f.mime.hasPrefix("image/") {
                PHPhotoLibrary.requestAuthorization(for: .addOnly) { _ in
                    PHPhotoLibrary.shared().performChanges({
                        PHAssetCreationRequest.forAsset().addResource(with: .photo, data: f.data, options: nil)
                    }) { ok, e in
                        DispatchQueue.main.async { reply(ok ? "OK" : "ERR \(e?.localizedDescription ?? "Photos permission")", nil) }
                    }
                }
                return
            } else { try f.data.write(to: docs.appendingPathComponent(f.name)) }
            reply("OK", nil)
        } catch { reply("ERR \(error.localizedDescription)", nil) }
    }

    // camera, alert, confirm
    func webView(_ w: WKWebView, requestMediaCapturePermissionFor origin: WKSecurityOrigin, initiatedByFrame frame: WKFrameInfo,
                 type: WKMediaCaptureType, decisionHandler: @escaping (WKPermissionDecision) -> Void) {
        decisionHandler(.grant)
    }
    func webView(_ w: WKWebView, runJavaScriptAlertPanelWithMessage msg: String, initiatedByFrame f: WKFrameInfo,
                 completionHandler done: @escaping () -> Void) {
        let a = UIAlertController(title: nil, message: msg, preferredStyle: .alert)
        a.addAction(UIAlertAction(title: "OK", style: .default) { _ in done() })
        present(a, animated: true)
    }
    func webView(_ w: WKWebView, runJavaScriptConfirmPanelWithMessage msg: String, initiatedByFrame f: WKFrameInfo,
                 completionHandler done: @escaping (Bool) -> Void) {
        let a = UIAlertController(title: nil, message: msg, preferredStyle: .alert)
        a.addAction(UIAlertAction(title: "Cancel", style: .cancel) { _ in done(false) })
        a.addAction(UIAlertAction(title: "OK", style: .default) { _ in done(true) })
        present(a, animated: true)
    }
}
