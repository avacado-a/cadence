import AVFoundation
import SwiftUI

private struct IntroBarSpec {
    let xOffsetFactor: CGFloat
    let heightFactor: CGFloat
    let topColor: Color
    let bottomColor: Color
    let waveFreq: Double
    let wavePhase: Double
    let waveAmpFactor: CGFloat
}

private let cadenceIntroBars: [IntroBarSpec] = [
    IntroBarSpec(xOffsetFactor: -22 / 108, heightFactor: 20 / 108, topColor: Color(red: 0.62, green: 0.55, blue: 1.0), bottomColor: Color(red: 0.40, green: 0.26, blue: 1.0), waveFreq: 1.4, wavePhase: 0.0, waveAmpFactor: -0.85),
    IntroBarSpec(xOffsetFactor: -11 / 108, heightFactor: 40 / 108, topColor: Color(red: 0.73, green: 0.69, blue: 1.0), bottomColor: Color(red: 0.45, green: 0.31, blue: 1.0), waveFreq: 2.1, wavePhase: 0.9, waveAmpFactor: -0.35),
    IntroBarSpec(xOffsetFactor: 0 / 108, heightFactor: 30 / 108, topColor: Color(red: 0.89, green: 0.87, blue: 1.0), bottomColor: Color(red: 0.54, green: 0.44, blue: 1.0), waveFreq: 2.8, wavePhase: 1.8, waveAmpFactor: 0.15),
    IntroBarSpec(xOffsetFactor: 11 / 108, heightFactor: 48 / 108, topColor: Color(red: 0.53, green: 0.93, blue: 1.0), bottomColor: Color(red: 0.48, green: 0.42, blue: 1.0), waveFreq: 3.4, wavePhase: 2.6, waveAmpFactor: 0.55),
    IntroBarSpec(xOffsetFactor: 22 / 108, heightFactor: 16 / 108, topColor: Color(red: 0.93, green: 0.53, blue: 1.0), bottomColor: Color(red: 0.56, green: 0.32, blue: 1.0), waveFreq: 4.1, wavePhase: 3.5, waveAmpFactor: 0.95),
]

private final class IntroChimePlayer {
    private var player: AVAudioPlayer?

    func play() {
        DispatchQueue.global(qos: .userInitiated).async {
            let wav = Self.buildStereoWav()
            DispatchQueue.main.async {
                self.player = try? AVAudioPlayer(data: wav)
                self.player?.prepareToPlay()
                self.player?.play()
            }
        }
    }

    func stop() {
        player?.stop()
        player = nil
    }

    private static func buildStereoWav() -> Data {
        let sampleRate = 48000
        let durationSec = 2.15
        let totalFrames = Int(Double(sampleRate) * durationSec)
        var pcm = [Int16](repeating: 0, count: totalFrames * 2)

        for i in 0..<totalFrames {
            let t = Double(i) / Double(sampleRate)
            let twoPiT = 2.0 * .pi * t
            var l = 0.0
            var r = 0.0

            if t >= 0.01 {
                let dt = t - 0.01
                let pluck = exp(-dt * 5.2) * (1.0 - exp(-dt * 120.0))
                let sub = sin(twoPiT * 73.42) * 0.55 + sin(twoPiT * 146.83) * 0.35
                l += sub * pluck * 0.42
                r += sub * pluck * 0.42

                let ping = exp(-dt * 4.5) * (1.0 - exp(-dt * 200.0))
                l += (sin(twoPiT * 880.0) * 0.6 + sin(twoPiT * 1318.51) * 0.25) * ping * 0.14
                r += (sin(twoPiT * 882.2) * 0.6 + sin(twoPiT * 1320.0) * 0.25) * ping * 0.14
            }

            if t >= 0.24 && t <= 1.35 {
                let u = min(1.0, max(0.0, (t - 0.24) / 0.90))
                let env = t < 1.12 ? u * u : exp(-(t - 1.12) * 9.0)
                l += (sin(twoPiT * 146.83) * 0.30 + sin(twoPiT * 220.0) * 0.28 + sin(twoPiT * 329.63) * 0.22) * env * 0.26
                r += (sin(twoPiT * 147.20) * 0.30 + sin(twoPiT * 219.4) * 0.28 + sin(twoPiT * 330.40) * 0.22) * env * 0.26
            }

            if t >= 1.06 {
                let dt = t - 1.06
                let body = exp(-dt * 2.15) * (1.0 - exp(-dt * 48.0))
                let subEnv = exp(-dt * 4.2) * (1.0 - exp(-dt * 110.0))
                let sub = sin(twoPiT * 73.42) * 0.72 + sin(twoPiT * 146.83) * 0.28
                l += sub * subEnv * 0.44
                r += sub * subEnv * 0.44

                l += (sin(twoPiT * 146.83) * 0.26 + sin(twoPiT * 220.0) * 0.22 + sin(twoPiT * 329.63) * 0.20 + sin(twoPiT * 369.99) * 0.18 + sin(twoPiT * 587.33) * 0.10) * body * 0.42
                r += (sin(twoPiT * 147.25) * 0.26 + sin(twoPiT * 219.5) * 0.22 + sin(twoPiT * 330.35) * 0.20 + sin(twoPiT * 370.75) * 0.18 + sin(twoPiT * 588.40) * 0.10) * body * 0.42
            }

            let fadeIn = min(1.0, t / 0.015)
            let fadeOut = min(1.0, (durationSec - t) / 0.16)
            let master = 0.72 * fadeIn * fadeOut
            pcm[i * 2] = Int16(max(-0.98, min(0.98, l * master)) * 32767.0)
            pcm[i * 2 + 1] = Int16(max(-0.98, min(0.98, r * master)) * 32767.0)
        }

        var data = Data()
        let dataSize = UInt32(pcm.count * 2)
        let chunkSize = UInt32(36) + dataSize
        func append(_ s: String) { data.append(s.data(using: .ascii)!) }
        func appendU32(_ v: UInt32) { var le = v.littleEndian; data.append(Data(bytes: &le, count: 4)) }
        func appendU16(_ v: UInt16) { var le = v.littleEndian; data.append(Data(bytes: &le, count: 2)) }

        append("RIFF"); appendU32(chunkSize); append("WAVE")
        append("fmt "); appendU32(16); appendU16(1); appendU16(2)
        appendU32(UInt32(sampleRate)); appendU32(UInt32(sampleRate * 4)); appendU16(4); appendU16(16)
        append("data"); appendU32(dataSize)
        pcm.withUnsafeBytes { data.append(contentsOf: $0) }
        return data
    }
}

struct CadenceIntroOverlay: View {
    let onFinished: () -> Void

    @State private var startDate: Date = .now
    @State private var audioPlayer = IntroChimePlayer()
    private let totalDuration: Double = 2.10

    var body: some View {
        TimelineView(.animation) { timeline in
            let elapsed = timeline.date.timeIntervalSince(startDate)
            let progress = min(1.0, max(0.0, elapsed / totalDuration))
            let exitT = min(1.0, max(0.0, (progress - 0.82) / 0.18))
            let overlayAlpha = 1.0 - easeInOutCubic(exitT)
            let wordT = easeOutCubic(min(1.0, max(0.0, (progress - 0.56) / 0.22)))

            ZStack {
                Color(red: 0.031, green: 0.027, blue: 0.051)
                    .ignoresSafeArea()

                Canvas { context, size in
                    let w = size.width
                    let h = size.height
                    let cx = w * 0.5
                    let cy = h * 0.46
                    let logoSize: CGFloat = 116
                    let barWidth = logoSize * (6.5 / 108.0)
                    let cornerR = barWidth * 0.5

                    let auraP = easeOutCubic(min(1.0, progress / 0.65))
                    let auraR = logoSize * (1.2 + auraP * 1.4)
                    context.fill(
                        Path(ellipseIn: CGRect(x: cx - auraR, y: cy - auraR, width: auraR * 2, height: auraR * 2)),
                        with: .radialGradient(
                            Gradient(colors: [
                                Color(red: 0.24, green: 0.15, blue: 0.54).opacity(0.34 * auraP),
                                Color(red: 0.10, green: 0.07, blue: 0.23).opacity(0.18 * auraP),
                                .clear,
                            ]),
                            center: CGPoint(x: cx, y: cy),
                            startRadius: 0,
                            endRadius: auraR
                        )
                    )

                    // Act 1 ripple
                    let rippleT = min(1.0, progress / 0.42)
                    if rippleT < 1.0 {
                        let r1 = logoSize * (0.08 + easeOutCubic(rippleT) * 2.1)
                        context.stroke(
                            Path(ellipseIn: CGRect(x: cx - r1, y: cy - r1, width: r1 * 2, height: r1 * 2)),
                            with: .color(Color(red: 0.77, green: 0.71, blue: 0.99).opacity(pow(1.0 - rippleT, 1.6) * 0.65)),
                            lineWidth: 3.5 * (1.0 - rippleT) + 0.8
                        )
                    }

                    // Act 1 & 2 spectral ribbons
                    let waveVis: Double = progress < 0.56
                        ? easeOutCubic(min(1.0, max(0.0, (progress - 0.03) / 0.14))) *
                          (1.0 - easeInOutCubic(min(1.0, max(0.0, (progress - 0.40) / 0.16))))
                        : 0.0

                    if waveVis > 0.005 {
                        let convergeT = easeInOutCubic(min(1.0, max(0.0, (progress - 0.20) / 0.34)))
                        let spreadHalfW = w * 0.48 * (1.0 - convergeT * 0.84)
                        let samples = 44
                        for bar in cadenceIntroBars {
                            var path = Path()
                            let ySpread = logoSize * 0.55 * bar.waveAmpFactor * (1.0 - convergeT)
                            let waveAmp = logoSize * 0.24 * (1.0 - convergeT * 0.88)
                            let targetX = cx + bar.xOffsetFactor * logoSize
                            for s in 0...samples {
                                let u = Double(s) / Double(samples)
                                let x = (cx - spreadHalfW) + CGFloat(u) * (spreadHalfW * 2.0)
                                let bx = x * (1.0 - convergeT * 0.45) + targetX * (convergeT * 0.45)
                                let env = sin(u * .pi)
                                let dy = sin(u * .pi * bar.waveFreq * 2.0 + bar.wavePhase + progress * 14.0) * Double(waveAmp) * env
                                let pt = CGPoint(x: bx, y: cy + ySpread + CGFloat(dy))
                                if s == 0 { path.move(to: pt) } else { path.addLine(to: pt) }
                            }
                            context.stroke(
                                path,
                                with: .linearGradient(
                                    Gradient(colors: [.clear, bar.topColor.opacity(0.85 * waveVis), .white.opacity(0.9 * waveVis), bar.bottomColor.opacity(0.85 * waveVis), .clear]),
                                    startPoint: CGPoint(x: cx - spreadHalfW, y: cy),
                                    endPoint: CGPoint(x: cx + spreadHalfW, y: cy)
                                ),
                                style: StrokeStyle(lineWidth: 3.2, lineCap: .round)
                            )
                        }
                    }

                    // Act 2 & 3 squircle badge
                    let badgeT = easeOutCubic(min(1.0, max(0.0, (progress - 0.42) / 0.22)))
                    if badgeT > 0.005 {
                        let rect = CGRect(x: cx - logoSize / 2, y: cy - logoSize / 2, width: logoSize, height: logoSize)
                        let rr = Path(roundedRect: rect, cornerRadius: 28)
                        context.fill(
                            rr,
                            with: .radialGradient(
                                Gradient(colors: [
                                    Color(red: 0.12, green: 0.09, blue: 0.24).opacity(badgeT),
                                    Color(red: 0.07, green: 0.05, blue: 0.14).opacity(badgeT),
                                    Color(red: 0.03, green: 0.03, blue: 0.05).opacity(badgeT),
                                ]),
                                center: CGPoint(x: cx, y: cy - logoSize * 0.08),
                                startRadius: 0,
                                endRadius: logoSize * 0.7
                            )
                        )
                    }

                    // 5 Cadence bars
                    if progress > 0.36 {
                        for (idx, bar) in cadenceIntroBars.enumerated() {
                            let stagger = Double(idx) * 0.032
                            let rawT = min(1.0, max(0.0, (progress - (0.36 + stagger)) / 0.24))
                            let riseT = easeOutCubic(rawT)
                            let finalH = bar.heightFactor * logoSize
                            let curH = max(barWidth, finalH * riseT)
                            let bx = cx + bar.xOffsetFactor * logoSize - barWidth * 0.5
                            let by = cy - curH * 0.5
                            let alpha = easeOutCubic(min(1.0, rawT * 1.4))
                            if alpha > 0.01 {
                                let barRect = CGRect(x: bx, y: by, width: barWidth, height: curH)
                                context.fill(
                                    Path(roundedRect: barRect, cornerRadius: cornerR),
                                    with: .linearGradient(
                                        Gradient(colors: [bar.topColor.opacity(alpha), bar.bottomColor.opacity(alpha)]),
                                        startPoint: CGPoint(x: bx, y: by),
                                        endPoint: CGPoint(x: bx, y: by + curH)
                                    )
                                )
                            }
                        }
                    }
                }

                Text("Cadence")
                    .font(.system(size: 27, weight: .heavy))
                    .foregroundStyle(.white)
                    .tracking(6.0 - 5.2 * wordT)
                    .offset(y: 82 + (1.0 - wordT) * 14)
                    .opacity(wordT)
            }
            .opacity(overlayAlpha)
            .onChange(of: progress >= 1.0) { _, done in
                if done { onFinished() }
            }
        }
        .contentShape(Rectangle())
        .onTapGesture {
            audioPlayer.stop()
            onFinished()
        }
        .onAppear {
            startDate = .now
            audioPlayer.play()
        }
        .onDisappear {
            audioPlayer.stop()
        }
    }

    private func easeOutCubic(_ t: Double) -> Double {
        let inv = 1.0 - min(1.0, max(0.0, t))
        return 1.0 - inv * inv * inv
    }

    private func easeInOutCubic(_ t: Double) -> Double {
        let x = min(1.0, max(0.0, t))
        return x < 0.5 ? 4 * x * x * x : 1.0 - pow(-2 * x + 2, 3) / 2.0
    }
}
