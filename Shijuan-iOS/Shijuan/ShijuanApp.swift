import SwiftUI
import UIKit
import BackgroundTasks

@main
struct ShijuanApp: App {
    @StateObject private var state: AppState
    @StateObject private var novelBackground = NovelBackground()

    init() {
        let appState = AppState()
        _state = StateObject(wrappedValue: appState)
        BGTaskScheduler.shared.register(forTaskWithIdentifier: "com.storm.shijuan.ios.cache", using: nil) { task in
            Task { @MainActor in
                appState.handleCacheRefresh(task: task)
            }
        }
    }

    var body: some Scene {
        WindowGroup {
            ContentView()
                .environmentObject(state)
                .environmentObject(novelBackground)
                .tint(.accentColor)
                .onReceive(NotificationCenter.default.publisher(for: UIApplication.didEnterBackgroundNotification)) { _ in
                    state.scheduleCacheRefresh()
                }
        }
    }
}
