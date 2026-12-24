import SwiftUI
import WebKit
import Observation

@MainActor @Observable final class YouTubePlayback: NSObject, WKScriptMessageHandler {
    var position = 0.0
    var isPlaying = false
    var hasReceivedPosition = false
    var autoplayBlocked = false
    var error: String?
    /// A part of the player did not load, so there is nobody to report an error or to play.
    private(set) var isUnreachable = false
    /// The frame with the video got its document, whatever the page's own question about its address ends with.
    private var frameOpened = false
    var webView: WKWebView?
    var loadPlayer: ((_ start: Double) -> Void)?

    init(initialPosition: Double = 0) {
        position = initialPosition.isFinite ? max(0, initialPosition) : 0
        super.init()
    }

    func pause() { webView?.evaluateJavaScript("player?.pauseVideo()", completionHandler: nil) }

    func retry() {
        isUnreachable = false
        frameOpened = false
        loadPlayer?(position)
    }

    func userContentController(_ userContentController: WKUserContentController, didReceive message: WKScriptMessage) {
        guard let value = message.body as? [String: Any] else { return }
        switch value["part"] as? String {
        case "scriptFailed": isUnreachable = true
        case "frameFailed": if !frameOpened { isUnreachable = true }
        case "frameOpened": frameOpened = true; isUnreachable = false
        default: break
        }
        guard message.frameInfo.isMainFrame else { return }
        if let code = value["error"] as? Int {
            error = AppLanguage.format("YouTube cannot play this video here (%d). It may be unavailable or embedding may be disabled.", code)
        }
        if let blocked = value["autoplayBlocked"] as? Bool { autoplayBlocked = blocked }
        if let time = value["time"] as? Double, time.isFinite, time >= 0 {
            position = time
            hasReceivedPosition = true
        }
        if let playing = value["playing"] as? Bool {
            isPlaying = playing
            if playing { autoplayBlocked = false; isUnreachable = false }
        }
    }
}

struct YouTubePlayerView: UIViewRepresentable {
    let videoID: String
    let start: Double
    let playback: YouTubePlayback

    /// The player picks AV1, VP9 and Opus streams wherever WebKit's media source claims to decode them,
    /// and on the Simulator that claim is false: the stream ends with an error and the spinner never stops
    /// (IOS2-05). Refusing those codecs makes YouTube serve H.264 with AAC, which every supported device
    /// and the Simulator decode. Runs in every frame, because the player lives in an embedded one.
    static let codecPreferenceScript = """
    (function () {
      var blocked = /av01|vp09|vp8|vp9|opus/i;
      ['MediaSource', 'ManagedMediaSource'].forEach(function (name) {
        var source = window[name];
        if (!source || typeof source.isTypeSupported !== 'function') return;
        var original = source.isTypeSupported.bind(source);
        source.isTypeSupported = function (type) { return !blocked.test(String(type)) && original(type); };
      });
      if (window.HTMLMediaElement && HTMLMediaElement.prototype.canPlayType) {
        var canPlayType = HTMLMediaElement.prototype.canPlayType;
        HTMLMediaElement.prototype.canPlayType = function (type) {
          return blocked.test(String(type)) ? '' : canPlayType.call(this, type);
        };
      }
    })();
    """

    /// Watches the parts of the player that load one after another: the first script, which can come from the cache, the
    /// second one, the frame with the video and the player's code in it. Runs in every frame. A script that fails says so.
    /// WebKit tells neither the page nor the app about a frame that fails, so the page asks for the frame's address itself;
    /// a document that opens in the frame settles it.
    static let loadingWatchScript = """
    (function () {
      var post = function (message) { webkit.messageHandlers.youtube.postMessage(message); };
      var top = window === window.top;
      if (!top) {
        if (location.href === 'about:blank') return;
        post({part: 'frameOpened'});
      }
      window.addEventListener('error', function (event) {
        var part = event.target;
        if (part instanceof HTMLScriptElement && (top || part.src.indexOf('/s/player/') >= 0)) post({part: 'scriptFailed'});
      }, true);
      if (!top) return;
      var asked = '';
      new MutationObserver(function () {
        var frame = document.querySelector('iframe[src]');
        if (!frame || frame.src === asked) return;
        asked = frame.src;
        fetch(asked, {method: 'HEAD', mode: 'no-cors', credentials: 'omit'}).catch(function () { post({part: 'frameFailed'}); });
      }).observe(document, {childList: true, subtree: true, attributes: true, attributeFilter: ['src']});
    })();
    """

    private static var playerAPI: String { offlinePlayerAPI ?? "https://www.youtube.com/iframe_api" }

    /// What a phone without a network sees: an address nobody answers at in place of one part of the player, and before it
    /// stand-ins for the parts the phone still has in its cache.
    private static var offlinePlayerAPI: String? {
        let nobody = "https://127.0.0.1:2" // The connection is refused. WebKit does not even try the better known port 9.
        func cached(_ script: String) -> String { "data:text/javascript;base64,\(Data(script.utf8).base64EncodedString())" }
        func cachedPlayer(_ frame: String) -> String {
            cached("window.YT={Player:function(id){const f=document.createElement('iframe');\(frame);"
                + "document.getElementById(id).replaceWith(f);}};onYouTubeIframeAPIReady();")
        }
        if LaunchArguments.contains("--youtube-offline-fixture") { return "\(nobody)/iframe_api" }
        if LaunchArguments.contains("--youtube-offline-script-fixture") {
            return cached("const s=document.createElement('script');s.src='\(nobody)/s/player/www-widgetapi.js';document.head.append(s);")
        }
        if LaunchArguments.contains("--youtube-offline-frame-fixture") { return cachedPlayer("f.src='\(nobody)/embed/'") }
        if LaunchArguments.contains("--youtube-offline-code-fixture") {
            return cachedPlayer("f.srcdoc='<script src=\"\(nobody)/s/player/base.js\"></'+'script>'")
        }
        return nil
    }

    func makeUIView(context: Context) -> WKWebView {
        let config = WKWebViewConfiguration()
        config.allowsInlineMediaPlayback = true
        config.mediaTypesRequiringUserActionForPlayback = []
        config.userContentController.add(playback, name: "youtube")
        for script in [Self.codecPreferenceScript, Self.loadingWatchScript] {
            config.userContentController.addUserScript(WKUserScript(source: script, injectionTime: .atDocumentStart, forMainFrameOnly: false))
        }
        let view = WKWebView(frame: .zero, configuration: config)
        #if DEBUG
        view.isInspectable = true
        #endif
        view.scrollView.isScrollEnabled = false
        playback.webView = view
        // Only validated IDs and numeric positions are interpolated into the player document.
        guard YouTubeLink.videoID(from: "https://www.youtube.com/watch?v=\(videoID)") == videoID else { return view }
        playback.loadPlayer = { [weak view] start in if let view { load(into: view, start: start) } }
        load(into: view, start: start)
        return view
    }

    private func load(into view: WKWebView, start: Double) {
        let initial = start.isFinite ? min(86_400, max(0, start)) : 0
        view.loadHTMLString("""
        <!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
        <style>html,body,#player{margin:0;width:100%;height:100%;background:black}</style></head>
        <body><div id="player"></div><script>
        var player;
        function onYouTubeIframeAPIReady(){player=new YT.Player('player',{
          videoId:'\(videoID)',playerVars:{playsinline:1,autoplay:1,start:\(Int(initial)),origin:'https://com.rubleuskia.foreignlanguagelearner'},
          events:{
            onReady:e=>{e.target.seekTo(\(initial),true);e.target.playVideo();},
            onAutoplayBlocked:()=>webkit.messageHandlers.youtube.postMessage({autoplayBlocked:true}),
            onError:e=>webkit.messageHandlers.youtube.postMessage({error:e.data})
          }
        });}
        setInterval(()=>{
          if(!player||!player.getCurrentTime||!player.getPlayerState)return;
          const state=player.getPlayerState();
          const sample={playing:state===1};
          if(player.getDuration()>0&&[0,1,2].includes(state))sample.time=player.getCurrentTime();
          webkit.messageHandlers.youtube.postMessage(sample);
        },200);
        </script><script src="\(Self.playerAPI)"></script></body></html>
        """, baseURL: URL(string: "https://com.rubleuskia.foreignlanguagelearner"))
    }

    func updateUIView(_ view: WKWebView, context: Context) {}
    static func dismantleUIView(_ view: WKWebView, coordinator: ()) {
        view.evaluateJavaScript("player?.pauseVideo()", completionHandler: nil)
        view.configuration.userContentController.removeScriptMessageHandler(forName: "youtube")
        view.stopLoading()
    }
}
