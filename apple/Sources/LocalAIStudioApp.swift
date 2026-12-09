import SwiftUI

@main
struct LocalAIStudioApp: App {
    @StateObject private var viewModel = StudioViewModel()

    var body: some Scene {
        WindowGroup {
            RootStudioView(viewModel: viewModel)
                .preferredColorScheme(.dark)
        }
        #if os(macOS)
        .defaultSize(width: 1280, height: 840)
        #endif
    }
}
