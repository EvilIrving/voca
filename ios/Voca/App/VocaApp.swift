import SwiftUI

@main
struct VocaApp: App {
    @StateObject private var vm: ChatViewModel

    init() {
        let startMs = Int64(Date().timeIntervalSince1970 * 1000)
        VocaFonts.registerBundledFontsIfNeeded()
        CrashGuard.install()
        VoiceRecorder.pruneOrphanCache(maxAgeMs: 0)
        let graph = AppGraph.shared
        _vm = StateObject(wrappedValue: graph.chatViewModel)
        let elapsedMs = max(0, Int64(Date().timeIntervalSince1970 * 1000) - startMs)
        Telemetry.shared.recordTiming(stage: "cold_start", durationMs: elapsedMs, ok: true)
    }

    var body: some Scene {
        WindowGroup {
            VocaRoot(vm: vm)
        }
    }
}
