import XCTest

// Owner: integrator (frozen). Helpers shared by every UI test class. docs/ipad-native.md, section 3.1.

extension XCUIApplication {
    /// The gear menu in the Account header: how Account settings are shown in compact width.
    var accountSettingsGear: XCUIElement { buttons["Account settings"] }

    /// The list of the same items on the Account screen: how they are shown in regular width.
    var accountSettingsList: XCUIElement {
        descendants(matching: .any).matching(identifier: "account-settings-list").firstMatch
    }

    /// Waits until the Account screen offers its settings, as the gear menu or as the list.
    func waitForAccountSettings(timeout: TimeInterval = 5) -> Bool {
        let deadline = Date().addingTimeInterval(timeout)
        repeat {
            if accountSettingsGear.exists || accountSettingsList.exists { return true }
            Thread.sleep(forTimeInterval: 0.2)
        } while Date() < deadline
        return false
    }

    /// Opens one item of Account settings by its title ("Notifications", "Sign out", ...), on the Account
    /// screen. In compact width it opens the gear menu and taps the item; in regular width it scrolls the
    /// list to the row and taps it. Returns whether the item was tapped. It records no failure itself, so a
    /// test that needs the item asserts on the result.
    @discardableResult
    func openAccountSetting(_ title: String, timeout: TimeInterval = 5) -> Bool {
        guard waitForAccountSettings(timeout: timeout) else { return false }
        let item = buttons[title].firstMatch
        if accountSettingsList.exists {
            guard item.waitForExistence(timeout: timeout) else { return false }
            for _ in 0..<8 where !item.isHittable { accountSettingsList.swipeUp() }
            guard item.isHittable else { return false }
            item.tap()
            return true
        }
        accountSettingsGear.tap()
        guard item.waitForExistence(timeout: timeout) else { return false }
        item.tap()
        return true
    }
}
