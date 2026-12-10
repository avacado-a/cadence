import SwiftUI

struct ConnectDevicesSheet: View {
    @ObservedObject var connectClient: CadenceConnectClient
    @ObservedObject var audioEngine: CadenceAudioEngine
    @ObservedObject var authStore: AuthStore
    var onReconnect: (() -> Void)? = nil
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List {
                Section("This Device") {
                    HStack(spacing: 12) {
                        Image(systemName: connectClient.platformTag == "macos" ? "laptopcomputer" : "iphone")
                            .font(.title3)
                            .foregroundStyle(Color(red: 0.65, green: 0.58, blue: 1.0))
                        VStack(alignment: .leading, spacing: 2) {
                            Text(audioEngine.settings.deviceName.isEmpty ? connectClient.localDeviceName : audioEngine.settings.deviceName)
                                .font(.headline)
                            Text(audioEngine.currentTrack?.title ?? "Idle")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                        Spacer()
                        HStack(spacing: 6) {
                            Circle()
                                .fill(connectClient.isConnected ? Color.green : Color.orange)
                                .frame(width: 8, height: 8)
                            Text(connectClient.isConnected ? "Connected" : "Reconnecting")
                                .font(.caption.bold())
                                .foregroundStyle(connectClient.isConnected ? .green : .orange)
                        }
                    }
                }

                if authStore.session.isSignedIn || !audioEngine.settings.connectRoomOverride.isEmpty {
                    Section("Account Room") {
                        HStack {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(audioEngine.settings.connectRoomOverride.isEmpty
                                     ? authStore.session.connectIdentityLabel
                                     : "Room Code: \(audioEngine.settings.connectRoomOverride)")
                                    .font(.subheadline.weight(.medium))
                                if !connectClient.roomFingerprint.isEmpty {
                                    Text("Room ID: \(connectClient.roomFingerprint)")
                                        .font(.caption.monospaced())
                                        .foregroundStyle(.secondary)
                                }
                                if let err = connectClient.lastError, !connectClient.isConnected {
                                    Text(err)
                                        .font(.caption2)
                                        .foregroundStyle(.orange)
                                        .lineLimit(2)
                                }
                            }
                            Spacer()
                            if let onReconnect {
                                Button("Refresh") {
                                    onReconnect()
                                }
                                .buttonStyle(.bordered)
                            }
                        }
                    }
                }

                Section("Other Devices on Account") {
                    if !authStore.session.isSignedIn && audioEngine.settings.connectRoomOverride.isEmpty {
                        Text("Sign in to your YouTube Music account in Settings (or enter a shared Room Code) to switch playback seamlessly across your MacBook, iPhone, and Android.")
                            .font(.footnote)
                            .foregroundStyle(.secondary)
                    } else if connectClient.devices.isEmpty {
                        VStack(alignment: .leading, spacing: 6) {
                            Text("No other devices online right now")
                                .font(.subheadline)
                            Text(connectClient.isConnected
                                 ? "Open Cadence on another device signed into \(authStore.session.connectIdentityLabel) to hand off playback."
                                 : "Connecting to \(audioEngine.settings.connectRelayUrl)...")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                        .padding(.vertical, 4)
                    } else {
                        ForEach(connectClient.devices) { device in
                            HStack(spacing: 12) {
                                Image(systemName: iconForPlatform(device.platform))
                                    .font(.title3)
                                    .foregroundStyle(.white)
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(device.deviceName)
                                        .font(.headline)
                                    if let title = device.trackTitle {
                                        Text("\(device.isPlaying ? "Playing" : "Paused"): \(title)")
                                            .font(.caption)
                                            .foregroundStyle(.secondary)
                                            .lineLimit(1)
                                    } else {
                                        Text("Ready to receive playback")
                                            .font(.caption)
                                            .foregroundStyle(.secondary)
                                    }
                                }
                                Spacer()
                                if audioEngine.currentTrack != nil {
                                    Button("Switch") {
                                        audioEngine.handoffToDevice(device)
                                        dismiss()
                                    }
                                    .buttonStyle(.borderedProminent)
                                    .tint(Color(red: 0.55, green: 0.48, blue: 1.0))
                                } else if device.trackId != nil {
                                    Button(device.isPlaying ? "Pause" : "Play") {
                                        connectClient.sendRemoteCommand(to: device.deviceId, command: "toggle_play")
                                    }
                                    .buttonStyle(.bordered)
                                }
                            }
                            .padding(.vertical, 4)
                        }
                    }
                }
            }
            .navigationTitle("Cadence Connect")
            #if os(iOS)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                }
            }
        }
        #if os(macOS)
        .frame(minWidth: 420, minHeight: 400)
        #endif
    }

    private func iconForPlatform(_ platform: String) -> String {
        switch platform.lowercased() {
        case "macos": return "laptopcomputer"
        case "ios": return "iphone"
        case "android": return "smartphone"
        default: return "hifispeaker.fill"
        }
    }
}
