import SwiftUI

struct YouTubeResourceMenu: View {
    let item: LearningItem

    var body: some View {
        if let url = item.youtubeURL {
            Menu {
                Link("Open on YouTube", destination: url)
            } label: {
                Image(systemName: "ellipsis").rotationEffect(.degrees(90)).frame(minWidth: 44, minHeight: 44)
            }
            .accessibilityLabel("YouTube actions")
            .accessibilityIdentifier("youtube.actions")
        }
    }
}
