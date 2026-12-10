import Foundation

/// iOS 客户端单例依赖容器：组装本地数据库、凭据存储、音频管线、StoreKit 2、托管与四路供应商、词库引擎与 `ChatViewModel`。
@MainActor
public final class AppGraph {
    public static let shared = AppGraph()

    public let database: VocaDatabase
    public let sessionStore: SessionStore
    public let settingsStore: SettingsStore
    public let modelCatalogStore: ModelCatalogStore
    public let modelCatalogFetcher: ModelCatalogFetcher
    public let turnAudioStore: TurnAudioStore
    public let hostedAccountClient: HostedAccountClient
    public let storeKitBilling: StoreKitBillingService
    public let appleSignIn: AppleSignInService
    public let networkMonitor: NetworkMonitor
    public let remoteConfigStore: RemoteConfigStore
    public let clientReporter: ClientReporter
    public let coreLexicon: CoreLexicon
    public let noticeCenter: NoticeCenter
    public let audioSessionManager: AudioSessionManager
    public let voiceRecorder: VoiceRecorder
    public let localSpeechVad: LocalSpeechVad
    public let audioPlayer: AudioPlayer
    public let clipPlayer: ClipPlayer
    public let chatViewModel: ChatViewModel

    private init() {
        CrashGuard.install()

        let db: VocaDatabase
        do {
            db = try VocaDatabase()
        } catch {
            DiagLog.e("AppGraph", "database open failed, falling back to in-memory", error: error)
            db = try! VocaDatabase(path: ":memory:")
        }
        self.database = db

        let sessionStore = SessionStore(db: db)
        let settingsStore = SettingsStore()
        let modelCatalogStore = ModelCatalogStore(db: db)
        let modelCatalogFetcher = ModelCatalogFetcher()
        let turnAudioStore = TurnAudioStore()
        let hostedAccountClient = HostedAccountClient()
        let storeKitBilling = StoreKitBillingService()
        let appleSignIn = AppleSignInService()
        let networkMonitor = NetworkMonitor()
        let remoteConfigStore = RemoteConfigStore()
        let clientReporter = ClientReporter()
        let coreLexicon = CoreLexicon.loadBundled()
        let noticeCenter = NoticeCenter()
        let audioSessionManager = AudioSessionManager.shared
        let voiceRecorder = VoiceRecorder(audioSession: audioSessionManager)
        let localSpeechVad = LocalSpeechVad()
        let audioPlayer = AudioPlayer(audioSession: audioSessionManager)
        let clipPlayer = ClipPlayer(audioSession: audioSessionManager)

        self.sessionStore = sessionStore
        self.settingsStore = settingsStore
        self.modelCatalogStore = modelCatalogStore
        self.modelCatalogFetcher = modelCatalogFetcher
        self.turnAudioStore = turnAudioStore
        self.hostedAccountClient = hostedAccountClient
        self.storeKitBilling = storeKitBilling
        self.appleSignIn = appleSignIn
        self.networkMonitor = networkMonitor
        self.remoteConfigStore = remoteConfigStore
        self.clientReporter = clientReporter
        self.coreLexicon = coreLexicon
        self.noticeCenter = noticeCenter
        self.audioSessionManager = audioSessionManager
        self.voiceRecorder = voiceRecorder
        self.localSpeechVad = localSpeechVad
        self.audioPlayer = audioPlayer
        self.clipPlayer = clipPlayer

        self.chatViewModel = ChatViewModel(
            store: sessionStore,
            settingsStore: settingsStore,
            modelCatalogStore: modelCatalogStore,
            modelCatalogFetcher: modelCatalogFetcher,
            audioStore: turnAudioStore,
            hostedClient: hostedAccountClient,
            storeKit: storeKitBilling,
            appleSignIn: appleSignIn,
            networkMonitor: networkMonitor,
            remoteConfigStore: remoteConfigStore,
            clientReporter: clientReporter,
            lexicon: coreLexicon,
            noticeCenter: noticeCenter,
            audioSession: audioSessionManager,
            recorder: voiceRecorder,
            vad: localSpeechVad,
            audioPlayer: audioPlayer,
            clipPlayer: clipPlayer
        )

        Task.detached(priority: .background) {
            VoiceRecorder.pruneOrphanCache()
            await turnAudioStore.prune()
        }
    }
}
