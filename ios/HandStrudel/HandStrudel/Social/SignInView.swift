import AuthenticationServices
import SwiftUI

/// Sign in (Apple or emailed code), then pick a username and accept the terms.
/// Dismisses itself once the account is ready to post.
struct SignInView: View {
    @Environment(\.studioPalette) private var palette
    @ObservedObject var auth: AuthManager
    var reason = "Sign in to post your performances."
    @Environment(\.dismiss) private var dismiss
    @Environment(\.layoutContext) private var layout

    @State private var email = ""
    @State private var code = ""
    @State private var codeSent = false
    @State private var busy = false

    var body: some View {
        NavigationStack {
            Group {
                if auth.isSignedIn {
                    ProfileSetupView(auth: auth)
                } else {
                    signInForm
                }
            }
            // Regular width: a 420 pt column in the form sheet. Compact: unchanged.
            .readableWidth(420)
            .scrollContentBackground(.hidden)
            .background(palette.background)
            .navigationTitle(auth.isSignedIn ? "Your profile" : "Sign in")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Close") { dismiss() } }
            }
            .alert("Something went wrong", isPresented: Binding(
                get: { auth.errorMessage != nil }, set: { if !$0 { auth.errorMessage = nil } })) {
                Button("OK", role: .cancel) {}
            } message: { Text(auth.errorMessage ?? "") }
        }
        .tint(palette.accent)
        .onChange(of: auth.needsProfileSetup) { needs in
            if !needs && auth.isSignedIn { dismiss() }
        }
    }

    private var signInForm: some View {
        Form {
            Section {
                Text(reason)
                    .font(.subheadline)
                    .foregroundStyle(palette.muted)
                    .listRowBackground(palette.surface)
                SignInWithAppleButton(.signIn) { _ in } onCompletion: { _ in }
                    .signInWithAppleButtonStyle(.white)
                    .frame(height: 48)
                    .overlay {
                        // Our own ASAuthorizationController flow (needs the nonce);
                        // the system button is just the approved artwork.
                        Color.clear.contentShape(Rectangle())
                            .onTapGesture { Task { await auth.signInWithApple() } }
                    }
                    .listRowInsets(EdgeInsets())
                    .listRowBackground(palette.surface)
            }
            if SocialConfig.emailSignInEnabled { emailSection }
        }
    }

    private var emailSection: some View {
        Group {
            Section("Or use your email") {
                TextField("you@example.com", text: $email)
                    .textContentType(.emailAddress)
                    .keyboardType(.emailAddress)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .listRowBackground(palette.surface)
                    .onSubmit { if layout.isRegular && !codeSent { sendCode() } }
                if codeSent {
                    TextField("6-digit code", text: $code)
                        .textContentType(.oneTimeCode)
                        .keyboardType(.numberPad)
                        .listRowBackground(palette.surface)
                        .onSubmit { if layout.isRegular { verifyCode() } }
                    Button("Sign in", action: verifyCode)
                    .accessibilityIdentifier("verify-sign-in-code")
                    .disabled(code.count < 6 || busy)
                    .listRowBackground(palette.surface)
                } else {
                    Button("Email me a code", action: sendCode)
                    .disabled(!email.contains("@") || busy)
                    .listRowBackground(palette.surface)
                }
            }
        }
    }

    private func sendCode() {
        guard email.contains("@"), !busy else { return }
        Task { busy = true; codeSent = await auth.sendEmailCode(to: email); busy = false }
    }

    private func verifyCode() {
        guard code.count >= 6, !busy else { return }
        Task { busy = true; await auth.verifyEmailCode(code, email: email); busy = false }
    }
}

/// Username + terms acceptance (required before posting; App Store 1.2).
struct ProfileSetupView: View {
    @ObservedObject var auth: AuthManager
    @State private var username = ""
    @State private var agreed = false
    @State private var busy = false
    @State private var inviteCode = InviteManager.shared.pendingCode ?? ""
    @State private var introducer: IntroducerCandidate?
    @State private var inviteError: String?

    var body: some View {
        Form {
            Section {
                TextField("username", text: $username)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .onChange(of: username) { username = Profile.normalizeUsername($0) }
            } header: {
                Text("Choose a username")
            } footer: {
                Text("3–20 characters: lowercase letters, numbers and _")
            }
            Section {
                Toggle(isOn: $agreed) {
                    Text("I agree to the [Terms](\(SocialConfig.termsURL.absoluteString)) and [Community Guidelines](\(SocialConfig.guidelinesURL.absoluteString)). No objectionable content or abusive behavior.")
                        .font(.footnote)
                }
            }
            IntroducerEntry(code: $inviteCode, picked: $introducer, error: inviteError)
            Section {
                Button("Continue") {
                    Task { busy = true; await finish(); busy = false }
                }
                .disabled(!Profile.isValidUsername(username) || !agreed || busy)
            }
        }
        .onAppear { username = auth.profile?.username ?? "" }
        .onChange(of: inviteCode) { _ in inviteError = nil }
        .onChange(of: introducer) { _ in inviteError = nil }
    }

    /// Records who introduced this account (if anyone) before saving the profile, since saving
    /// closes this screen. The intro counts now; the reward waits for the first screened post.
    private func finish() async {
        let invites = InviteManager.shared
        let outcome: InviteRedeemOutcome?
        if let introducer {
            outcome = await invites.redeem(introducer: introducer.id)
        } else if !inviteCode.isEmpty {
            outcome = await invites.redeem(inviteCode)
        } else {
            invites.setPending(nil)
            outcome = nil
        }
        if case .rejected(let message) = outcome {
            inviteError = message + " Clear it to continue without it."
            return
        }
        _ = await auth.completeProfile(username: username)
    }
}
