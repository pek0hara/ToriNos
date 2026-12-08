import UIKit
import UserNotifications
import FirebaseCore
import FirebaseMessaging
import ComposeApp

/// プッシュ通知（docs/push-notification-app-design.md 7章）。
/// GoogleService-Info.plist がない版では Firebase を初期化せず、アプリは「この版では通知を使えません」とする。
final class AppDelegate: NSObject, UIApplicationDelegate, UNUserNotificationCenterDelegate, MessagingDelegate {
    func application(
        _ application: UIApplication,
        didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil
    ) -> Bool {
        // 終了中に通知をタップして起動したときも didReceive が呼ばれるよう、起動の処理の中で delegate を付ける。
        UNUserNotificationCenter.current().delegate = self
        guard Bundle.main.path(forResource: "GoogleService-Info", ofType: "plist") != nil else { return true }
        FirebaseApp.configure()
        Messaging.messaging().delegate = self
        PushPlatform.shared.setAvailable(platformName: "ios")
        // APNs への登録は通知の許可がなくてもできる。許可は設定で通知をオンにしたときに求める。
        application.registerForRemoteNotifications()
        return true
    }

    func application(_ application: UIApplication, didRegisterForRemoteNotificationsWithDeviceToken deviceToken: Data) {
        Messaging.messaging().apnsToken = deviceToken
    }

    func messaging(_ messaging: Messaging, didReceiveRegistrationToken fcmToken: String?) {
        guard let fcmToken else { return }
        PushPlatform.shared.updateToken(token: fcmToken)
    }

    /// 前面にいるときも、バナーと通知の一覧に出す。
    func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        willPresent notification: UNNotification,
        withCompletionHandler completionHandler: @escaping (UNNotificationPresentationOptions) -> Void
    ) {
        completionHandler([.banner, .list, .sound])
    }

    /// 通知のタップ。data の値だけを Kotlin に渡し、ログインの後に開く。
    func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        didReceive response: UNNotificationResponse,
        withCompletionHandler completionHandler: @escaping () -> Void
    ) {
        var data: [String: String] = [:]
        for (key, value) in response.notification.request.content.userInfo {
            if let key = key as? String, let value = value as? String { data[key] = value }
        }
        IosPushKt.handlePushOpened(data: data)
        completionHandler()
    }
}
