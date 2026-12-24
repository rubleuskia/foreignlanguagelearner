import SwiftUI
import WebKit
import Observation

@MainActor @Observable final class YouTubePlayback: NSObject, WKScriptMessageHandler {
    var position = 0.0
    var isPlaying = false
    var hasReceivedPosition = false
    var autoplayBlocked = false
    var error: String?
    /// The player's own script did not load, so there is nobody to report an error or to play.
    private(set) var isUnreachable = false
    var webView: WKWebView?
    var loadPlayer: ((_ start: Double) -> Void)?

    init(initialPosition: Double = 0) {
        position = initialPosition.isFinite ? max(0, initialPosition) : 0
        super.init()
    }

    func pause() { webView?.evaluateJavaScript("player?.pauseVideo()", completionHandler: nil) }

    func retry() {
        isUnreachable = false
        loadPlayer?(position)
    }

    func userContentController(_ userContentController: WKUserContentController, didReceive message: WKScriptMessage) {
        guard message.frameInfo.isMainFrame, let value = message.body as? [String: Any] else { return }
        if let code = value["error"] as? Int {
            error = AppLanguage.format("YouTube cannot play this video here (%d). It may be unavailable or embedding may be disabled.", code)
        }
        if value["unreachable"] as? Bool == true { isUnreachable = true }
        if let blocked = value["autoplayBlocked"] as? Bool { autoplayBlocked = blocked }
        if let time = value["time"] as? Double, time.isFinite, time >= 0 {
            position = time
            hasReceivedPosition = true
        }
        if let playing = value["playing"] as? Bool {
            isPlaying = playing
            if playing { autoplayBlocked = false }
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

    /// With the fixture, an address nobody answers at: what a phone without a network sees.
    private static var playerAPI: String {
        LaunchArguments.contains("--youtube-offline-fixture") ? "https://127.0.0.1:9/iframe_api" : "https://www.youtube.com/iframe_api"
    }

    func makeUIView(context: Context) -> WKWebView {
        let config = WKWebViewConfiguration()
        config.allowsInlineMediaPlayback = true
        config.mediaTypesRequiringUserActionForPlayback = []
        config.userContentController.add(playback, name: "youtube")
        config.userContentController.addUserScript(WKUserScript(source: Self.codecPreferenceScript,
            injectionTime: .atDocumentStart, forMainFrameOnly: false))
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
        </script><script src="\(Self.playerAPI)" onerror="webkit.messageHandlers.youtube.postMessage({unreachable:true})"></script></body></html>
        """, baseURL: URL(string: "https://com.rubleuskia.foreignlanguagelearner"))
    }

    func updateUIView(_ view: WKWebView, context: Context) {}
    static func dismantleUIView(_ view: WKWebView, coordinator: ()) {
        view.evaluateJavaScript("player?.pauseVideo()", completionHandler: nil)
        view.configuration.userContentController.removeScriptMessageHandler(forName: "youtube")
        view.stopLoading()
    }
}
