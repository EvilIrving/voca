import Foundation

/// 采集起不来的原因与界面归类提示。
public enum CaptureFailure: Hashable, Sendable {
    case offline
    case busy
    case permission
    case device

    public var notice: String {
        switch self {
        case .offline: return "网络异常，正在重连"
        case .busy: return "麦克风被占用"
        case .permission: return "麦克风不可用，请检查权限"
        case .device: return "麦克风不可用，请重启应用"
        }
    }
}
