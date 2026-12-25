import SwiftUI

struct YouTubeResourceMenu: View {
    let item: LearningItem
    /// Only a reader has the controls that the tutorial points at.
    var showTutorial: (() -> Void)? = nil

    var body: some View {
        if let url = item.youtubeURL {
            Menu {
                Link("Open on YouTube", destination: url)
                if let showTutorial {
                    Button("Show tutorial", systemImage: "lightbulb", action: showTutorial)
                        .accessibilityIdentifier("reader.show-tutorial")
                }
            } label: {
                Image(systemName: "ellipsis").rotationEffect(.degrees(90)).frame(minWidth: 44, minHeight: 44)
            }
            .accessibilityLabel("YouTube actions")
            .accessibilityIdentifier("youtube.actions")
        }
    }
}
