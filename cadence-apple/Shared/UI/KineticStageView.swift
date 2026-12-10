import SwiftUI
#if os(macOS)
import AppKit
#endif

enum StageVisualizerStyle: String, CaseIterable, Identifiable, Sendable {
    case auroraOcean = "Aurora"
    case terrain3D = "3D Terrain"
    case warpTunnel = "Tunnel"
    case ambientBloom = "Bloom"
    case pulseHalo = "Pulse"

    var id: String { rawValue }

    var icon: String {
        switch self {
        case .auroraOcean: return "water.waves"
        case .terrain3D: return "mountain.2.fill"
        case .warpTunnel: return "square.stack.3d.forward.dottedline"
        case .ambientBloom: return "sparkles"
        case .pulseHalo: return "waveform.circle.fill"
        }
    }
}

struct KineticLyricsState: Equatable, Sendable {
    let previousWord: String?
    let currentWord: String
    let nextWord: String?
    let wordProgress: Double
    let isWordSynced: Bool
    let isSynced: Bool
}

enum KineticLyricsResolver {
    static func resolve(
        lyrics: LyricsData?,
        positionMs: Int,
        durationMs: Int,
        fallbackTitle: String,
        fallbackArtist: String
    ) -> KineticLyricsState {
        guard let lyrics, !lyrics.lines.isEmpty else {
            let title = fallbackTitle.isEmpty ? "Cadence" : fallbackTitle
            let artist = fallbackArtist.isEmpty ? nil : fallbackArtist
            return KineticLyricsState(previousWord: nil, currentWord: title, nextWord: artist, wordProgress: 0.5, isWordSynced: false, isSynced: false)
        }

        let allLines = lyrics.lines
        let nonEmpty = allLines.filter { !$0.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
        guard !nonEmpty.isEmpty else {
            return KineticLyricsState(previousWord: nil, currentWord: fallbackTitle, nextWord: fallbackArtist, wordProgress: 0.5, isWordSynced: false, isSynced: lyrics.isSynced)
        }

        let lineIdx: Int
        let lineStartMs: Int
        let lineEndMs: Int

        if lyrics.isSynced {
            // Do not show lyrics before the first vocal timestamp!
            if positionMs < nonEmpty[0].startMs - 150 {
                return KineticLyricsState(
                    previousWord: nil,
                    currentWord: "♪",
                    nextWord: fallbackTitle,
                    wordProgress: 0.5,
                    isWordSynced: lyrics.hasWordTiming,
                    isSynced: true
                )
            }

            // Preserve empty LRC gap markers so instrumental breaks don't freeze on the last word
            let rawIdx = allLines.lastIndex(where: { $0.startMs <= positionMs }) ?? 0
            if allLines[rawIdx].text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                return KineticLyricsState(
                    previousWord: nil,
                    currentWord: "♪",
                    nextWord: nil,
                    wordProgress: 0.5,
                    isWordSynced: lyrics.hasWordTiming,
                    isSynced: true
                )
            }

            let found = nonEmpty.lastIndex(where: { $0.startMs <= positionMs }) ?? 0
            lineIdx = found
            lineStartMs = nonEmpty[found].startMs
            let nextStart = found + 1 < nonEmpty.count ? nonEmpty[found + 1].startMs : (lineStartMs + 4200)
            if let explicitEnd = nonEmpty[found].endMs, explicitEnd > lineStartMs {
                if positionMs > explicitEnd + 1200 {
                    return KineticLyricsState(
                        previousWord: nil,
                        currentWord: "♪",
                        nextWord: nil,
                        wordProgress: 0.5,
                        isWordSynced: lyrics.hasWordTiming,
                        isSynced: true
                    )
                }
                lineEndMs = explicitEnd
            } else {
                lineEndMs = lineStartMs + min(6000, max(1200, nextStart - lineStartMs))
            }
        } else {
            let total = max(nonEmpty.count * 2800, durationMs)
            let perLine = max(1200, total / max(1, nonEmpty.count))
            let idx = min(nonEmpty.count - 1, max(0, positionMs / perLine))
            lineIdx = idx
            lineStartMs = idx * perLine
            lineEndMs = lineStartMs + perLine
        }

        let activeLine = nonEmpty[lineIdx]
        if !activeLine.words.isEmpty {
            let timedWords = activeLine.words
            let wordIdx = timedWords.lastIndex(where: { $0.startMs <= positionMs }) ?? 0
            let w = timedWords[wordIdx]
            let span = Double(max(80, w.endMs - w.startMs))
            let prog = min(1.0, max(0.0, Double(positionMs - w.startMs) / span))
            let prevWord: String? = wordIdx > 0 ? timedWords[wordIdx - 1].text : nil
            let nextWord: String? = wordIdx + 1 < timedWords.count ? timedWords[wordIdx + 1].text : nil
            return KineticLyricsState(
                previousWord: prevWord,
                currentWord: w.text,
                nextWord: nextWord,
                wordProgress: prog,
                isWordSynced: true,
                isSynced: true
            )
        }

        let words = activeLine.text
            .split(whereSeparator: { $0.isWhitespace })
            .map(String.init)
        guard !words.isEmpty else {
            return KineticLyricsState(previousWord: nil, currentWord: "♪", nextWord: nil, wordProgress: 0.5, isWordSynced: false, isSynced: lyrics.isSynced)
        }

        // Syllable/length-weighted fallback when only line-level timing is available
        let weights = words.map { Double(max(2, $0.count)) }
        let totalWeight = max(1.0, weights.reduce(0, +))
        let elapsed = Double(max(0, positionMs - lineStartMs))
        let span = Double(max(400, lineEndMs - lineStartMs))
        let lineProgress = min(0.999, max(0.0, elapsed / span))
        let targetWeight = lineProgress * totalWeight

        var acc = 0.0
        var wordIdx = 0
        var wordProgress = 0.0
        for (idx, w) in weights.enumerated() {
            if targetWeight <= acc + w || idx == weights.count - 1 {
                wordIdx = idx
                wordProgress = min(1.0, max(0.0, (targetWeight - acc) / w))
                break
            }
            acc += w
        }

        let prevWord: String? = wordIdx > 0 ? words[wordIdx - 1] : nil
        let curWord = words[wordIdx]
        let nextWord: String? = wordIdx + 1 < words.count ? words[wordIdx + 1] : nil

        return KineticLyricsState(
            previousWord: prevWord,
            currentWord: curWord,
            nextWord: nextWord,
            wordProgress: wordProgress,
            isWordSynced: false,
            isSynced: lyrics.isSynced
        )
    }
}

struct KineticStageView: View {
    @ObservedObject var audioEngine: CadenceAudioEngine
    var onClose: () -> Void

    @State private var selectedStyle: StageVisualizerStyle = .auroraOcean
    @State private var autoCycle: Bool = true
    @State private var showHud: Bool = true
    @State private var hudHideTask: Task<Void, Never>?

    private let cycleIntervalSec: Double = 14.0

    var body: some View {
        TimelineView(.animation(minimumInterval: 1.0 / 60.0)) { timeline in
            let time = timeline.date.timeIntervalSinceReferenceDate
            let (bands, beat) = currentSpectrum(time: time)
            let activeStyle = resolvedStyle(time: time)
            let kinetic = KineticLyricsResolver.resolve(
                lyrics: audioEngine.lyrics,
                positionMs: audioEngine.positionMs,
                durationMs: audioEngine.durationMs,
                fallbackTitle: audioEngine.currentTrack?.title ?? "Cadence",
                fallbackArtist: audioEngine.currentTrack?.artistDisplay ?? ""
            )

            ZStack {
                Color.black.ignoresSafeArea()

                visualizerLayer(style: activeStyle, now: timeline.date, time: time, bands: bands, beat: beat)
                    .ignoresSafeArea()
                    .animation(.easeInOut(duration: 0.8), value: activeStyle)

                if activeStyle != .pulseHalo {
                    PulseHaloCanvasView(
                        now: timeline.date,
                        isPlaying: audioEngine.isPlaying,
                        bands: bands,
                        beat: beat,
                        primaryColor: Color(red: 0.55, green: 0.48, blue: 1.0),
                        accentColor: Color(red: 0.53, green: 0.93, blue: 1.0),
                        showHaloRing: false
                    )
                    .opacity(0.45)
                    .allowsHitTesting(false)
                    .ignoresSafeArea()
                }

                kineticLyricsLayer(style: activeStyle, state: kinetic, beat: beat)
                    .padding(.horizontal, 28)

                if showHud {
                    hudOverlay(activeStyle: activeStyle, kinetic: kinetic)
                        .transition(.opacity)
                }
            }
            .contentShape(Rectangle())
            .onTapGesture {
                revealHud()
            }
            #if os(macOS)
            .onContinuousHover { phase in
                if case .active = phase {
                    revealHud()
                }
            }
            #endif
        }
        .onAppear {
            revealHud()
        }
        .onDisappear {
            hudHideTask?.cancel()
        }
        #if os(macOS)
        .onExitCommand {
            onClose()
        }
        #endif
    }

    private func resolvedStyle(time: TimeInterval) -> StageVisualizerStyle {
        guard autoCycle else { return selectedStyle }
        let all = StageVisualizerStyle.allCases
        let idx = Int(time / cycleIntervalSec) % all.count
        return all[idx]
    }

    private func currentSpectrum(time _: TimeInterval) -> ([Float], Float) {
        guard audioEngine.isPlaying else {
            return ([Float](repeating: 0.04, count: 32), 0.0)
        }
        return audioEngine.fftAnalyzer.sampleSpectrum()
    }

    @ViewBuilder
    private func visualizerLayer(style: StageVisualizerStyle, now: Date, time: Double, bands: [Float], beat: Float) -> some View {
        switch style {
        case .auroraOcean:
            AuroraOceanCanvas(time: time, bands: bands, beat: beat)
        case .terrain3D:
            Terrain3DCanvas(time: time, bands: bands, beat: beat)
        case .warpTunnel:
            WarpTunnelCanvas(time: time, bands: bands, beat: beat)
        case .ambientBloom:
            AmbientBloomCanvas(time: time, bands: bands, beat: beat)
        case .pulseHalo:
            PulseHaloCanvasView(
                now: now,
                isPlaying: audioEngine.isPlaying,
                bands: bands,
                beat: beat,
                primaryColor: Color(red: 0.55, green: 0.48, blue: 1.0),
                accentColor: Color(red: 0.53, green: 0.93, blue: 1.0),
                showHaloRing: true
            )
            .background(Color(red: 0.04, green: 0.04, blue: 0.07))
        }
    }

    @ViewBuilder
    private func kineticLyricsLayer(style: StageVisualizerStyle, state: KineticLyricsState, beat: Float) -> some View {
        let popScale = 1.0 + CGFloat(beat) * 0.06 + CGFloat(sin(state.wordProgress * .pi)) * 0.04
        let tiltDeg: Double = style == .ambientBloom ? -8 : 0

        VStack(spacing: 12) {
            if let prev = state.previousWord {
                if style == .terrain3D {
                    Text(prev)
                        .font(.system(size: 26, weight: .bold, design: .rounded))
                        .foregroundStyle(.white)
                        .padding(.horizontal, 14)
                        .padding(.vertical, 4)
                        .background(Color(red: 0.90, green: 0.15, blue: 0.78), in: RoundedRectangle(cornerRadius: 6))
                } else {
                    Text(prev)
                        .font(.system(size: 30, weight: .heavy, design: .rounded))
                        .foregroundStyle(.white.opacity(0.65))
                }
            }

            Text(state.currentWord)
                .font(.system(size: style == .ambientBloom ? 72 : 62, weight: .black, design: .rounded))
                .foregroundStyle(mainWordColor(for: style))
                .shadow(color: .black.opacity(0.65), radius: 18, y: 6)
                .multilineTextAlignment(.center)
                .lineLimit(2)
                .minimumScaleFactor(0.45)
                .scaleEffect(popScale)

            if let next = state.nextWord {
                if style == .terrain3D {
                    Text(next)
                        .font(.system(size: 24, weight: .bold, design: .rounded))
                        .foregroundStyle(Color(red: 0.45, green: 0.85, blue: 1.0))
                } else {
                    Text(next)
                        .font(.system(size: 32, weight: .heavy, design: .rounded))
                        .foregroundStyle(.white.opacity(0.82))
                }
            }
        }
        .rotation3DEffect(.degrees(tiltDeg), axis: (x: 0.2, y: 1.0, z: 0.0))
        .animation(.spring(response: 0.28, dampingFraction: 0.76), value: state.currentWord)
    }

    private func mainWordColor(for style: StageVisualizerStyle) -> Color {
        switch style {
        case .auroraOcean: return Color(red: 1.0, green: 0.86, blue: 0.92)
        case .terrain3D: return Color(red: 0.46, green: 1.0, blue: 0.22)
        case .warpTunnel: return .white
        case .ambientBloom: return Color(red: 1.0, green: 0.96, blue: 0.88)
        case .pulseHalo: return Color(red: 0.53, green: 0.93, blue: 1.0)
        }
    }

    private func hudOverlay(activeStyle: StageVisualizerStyle, kinetic: KineticLyricsState) -> some View {
        VStack {
            // Top bar: track info + style pills + close
            HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 2) {
                    HStack(spacing: 6) {
                        Text(audioEngine.currentTrack?.title ?? "Cadence Stage")
                            .font(.subheadline.bold())
                            .foregroundStyle(.white)
                            .lineLimit(1)
                        if audioEngine.lyrics != nil {
                            let badgeText = kinetic.isWordSynced ? "Word-Synced" : (kinetic.isSynced ? "Line-Synced" : "Unsynced")
                            let badgeBg: Color = kinetic.isWordSynced
                                ? Color(red: 0.46, green: 1.0, blue: 0.22)
                                : (kinetic.isSynced ? Color.white.opacity(0.22) : Color.orange.opacity(0.45))
                            Text(badgeText)
                                .font(.caption2.bold())
                                .foregroundStyle(kinetic.isWordSynced ? Color.black : Color.white)
                                .padding(.horizontal, 6)
                                .padding(.vertical, 2)
                                .background(Capsule().fill(badgeBg))
                        }
                    }
                    Text(audioEngine.currentTrack?.artistDisplay ?? "")
                        .font(.caption)
                        .foregroundStyle(.white.opacity(0.72))
                        .lineLimit(1)
                }

                Spacer()

                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 6) {
                        ForEach(StageVisualizerStyle.allCases) { style in
                            let isSelected = activeStyle == style
                            Button {
                                autoCycle = false
                                selectedStyle = style
                                revealHud()
                            } label: {
                                Label(style.rawValue, systemImage: style.icon)
                                    .font(.caption.bold())
                                    .foregroundStyle(isSelected ? .black : .white)
                                    .padding(.horizontal, 10)
                                    .padding(.vertical, 6)
                                    .background(
                                        Capsule().fill(isSelected ? Color.white : Color.white.opacity(0.16))
                                    )
                            }
                            .buttonStyle(.plain)
                        }

                        Button {
                            autoCycle.toggle()
                            revealHud()
                        } label: {
                            Text("Auto")
                                .font(.caption.bold())
                                .foregroundStyle(autoCycle ? .black : .white)
                                .padding(.horizontal, 10)
                                .padding(.vertical, 6)
                                .background(
                                    Capsule().fill(autoCycle ? Color(red: 0.53, green: 0.93, blue: 1.0) : Color.white.opacity(0.16))
                                )
                        }
                        .buttonStyle(.plain)
                    }
                }
                .frame(maxWidth: 420)

                #if os(macOS)
                Button {
                    (NSApp.mainWindow ?? NSApp.keyWindow)?.toggleFullScreen(nil)
                    revealHud()
                } label: {
                    Image(systemName: "arrow.up.left.and.arrow.down.right")
                        .font(.subheadline.bold())
                        .foregroundStyle(.white)
                        .padding(8)
                        .background(Color.white.opacity(0.16), in: Circle())
                }
                .buttonStyle(.plain)
                .help("Toggle Fullscreen")
                #endif

                Button(action: onClose) {
                    Image(systemName: "xmark")
                        .font(.subheadline.bold())
                        .foregroundStyle(.white)
                        .padding(8)
                        .background(Color.white.opacity(0.18), in: Circle())
                }
                .buttonStyle(.plain)
            }
            .padding(16)
            .background(
                LinearGradient(colors: [.black.opacity(0.65), .clear], startPoint: .top, endPoint: .bottom)
            )

            Spacer()

            // Bottom transport bar
            HStack(spacing: 28) {
                Button { audioEngine.skipPrevious(); revealHud() } label: {
                    Image(systemName: "backward.fill")
                        .font(.title2)
                        .foregroundStyle(.white)
                }
                .buttonStyle(.plain)

                Button { audioEngine.togglePlayPause(); revealHud() } label: {
                    Image(systemName: audioEngine.isPlaying ? "pause.circle.fill" : "play.circle.fill")
                        .font(.system(size: 46))
                        .foregroundStyle(.white)
                }
                .buttonStyle(.plain)

                Button { audioEngine.skipNext(); revealHud() } label: {
                    Image(systemName: "forward.fill")
                        .font(.title2)
                        .foregroundStyle(.white)
                }
                .buttonStyle(.plain)
            }
            .padding(.vertical, 18)
            .frame(maxWidth: .infinity)
            .background(
                LinearGradient(colors: [.clear, .black.opacity(0.65)], startPoint: .top, endPoint: .bottom)
            )
        }
    }

    private func revealHud() {
        withAnimation(.easeOut(duration: 0.2)) {
            showHud = true
        }
        hudHideTask?.cancel()
        hudHideTask = Task { @MainActor in
            try? await Task.sleep(nanoseconds: 3_500_000_000)
            guard !Task.isCancelled else { return }
            withAnimation(.easeInOut(duration: 0.45)) {
                showHud = false
            }
        }
    }
}

// MARK: - Scene 1: Aurora Borealis + Perspective Topographic Sea

private struct AuroraOceanCanvas: View {
    let time: Double
    let bands: [Float]
    let beat: Float

    var body: some View {
        Canvas { ctx, size in
            let w = size.width
            let h = size.height
            let horizonY = h * 0.44

            // Sky gradient
            let skyRect = CGRect(x: 0, y: 0, width: w, height: horizonY)
            ctx.fill(
                Path(skyRect),
                with: .linearGradient(
                    Gradient(colors: [
                        Color(red: 0.04, green: 0.06, blue: 0.14),
                        Color(red: 0.12, green: 0.08, blue: 0.28),
                        Color(red: 0.08, green: 0.72, blue: 0.46).opacity(0.85),
                    ]),
                    startPoint: CGPoint(x: w * 0.5, y: 0),
                    endPoint: CGPoint(x: w * 0.5, y: horizonY)
                )
            )

            // Shimmering vertical aurora curtains
            let curtainCount = 28
            for i in 0..<curtainCount {
                let norm = Double(i) / Double(curtainCount)
                let bandVal = Double(bands[i % bands.count])
                let x = norm * w + sin(time * 0.7 + norm * 6.0) * 18.0
                let curtainW = (w / Double(curtainCount)) * (1.8 + bandVal)
                let topY = horizonY * (0.08 + 0.25 * sin(time * 0.5 + norm * 5.0))
                let rect = CGRect(x: x - curtainW * 0.5, y: topY, width: curtainW, height: horizonY - topY)
                let col = i % 3 == 0
                    ? Color(red: 0.48, green: 0.28, blue: 0.96).opacity(0.22 + bandVal * 0.25)
                    : Color(red: 0.16, green: 0.95, blue: 0.55).opacity(0.20 + bandVal * 0.30)
                ctx.fill(Path(rect), with: .color(col))
            }

            // Dark ocean floor
            let seaRect = CGRect(x: 0, y: horizonY, width: w, height: h - horizonY)
            ctx.fill(
                Path(seaRect),
                with: .linearGradient(
                    Gradient(colors: [Color(red: 0.03, green: 0.05, blue: 0.07), Color.black]),
                    startPoint: CGPoint(x: w * 0.5, y: horizonY),
                    endPoint: CGPoint(x: w * 0.5, y: h)
                )
            )

            // Perspective topographic contour waves
            let rowCount = 26
            let segCount = 48
            for r in 0..<rowCount {
                let depth = Double(r + 1) / Double(rowCount)
                let persp = pow(depth, 1.85)
                let baseY = horizonY + (h - horizonY) * persp
                let amp = (6.0 + Double(beat) * 26.0) * persp

                var path = Path()
                for s in 0...segCount {
                    let u = Double(s) / Double(segCount)
                    let x = u * w
                    let b = Double(bands[s % bands.count])
                    let ripple = sin(u * 12.0 + time * 2.2 - Double(r) * 0.55)
                        + cos(u * 7.0 - time * 1.4 + Double(r) * 0.35) * 0.6
                    let y = baseY + ripple * amp * (0.5 + b * 0.9)
                    if s == 0 {
                        path.move(to: CGPoint(x: x, y: y))
                    } else {
                        path.addLine(to: CGPoint(x: x, y: y))
                    }
                }
                let strokeColor = Color(red: 0.75, green: 0.95, blue: 0.90)
                    .opacity(0.18 + 0.52 * persp)
                ctx.stroke(path, with: .color(strokeColor), lineWidth: 0.8 + 1.1 * persp)
            }
        }
    }
}

// MARK: - Scene 2: 3D Isometric Dot-Matrix Waveform Terrain

private struct Terrain3DCanvas: View {
    let time: Double
    let bands: [Float]
    let beat: Float

    var body: some View {
        Canvas { ctx, size in
            let w = size.width
            let h = size.height

            // Magenta/violet ambient edge glow
            ctx.fill(
                Path(CGRect(origin: .zero, size: size)),
                with: .radialGradient(
                    Gradient(colors: [
                        Color(red: 0.14, green: 0.03, blue: 0.18),
                        Color(red: 0.38, green: 0.04, blue: 0.36).opacity(0.65),
                        Color.black,
                    ]),
                    center: CGPoint(x: w * 0.5, y: h * 0.52),
                    startRadius: min(w, h) * 0.1,
                    endRadius: max(w, h) * 0.72
                )
            )

            let cols = 38
            let rows = 24
            let centerX = w * 0.5
            let centerY = h * 0.62
            let spanX = min(w * 0.86, 980)
            let spanY = min(h * 0.38, 340)

            for r in 0..<rows {
                let rz = Double(r) / Double(rows - 1) - 0.5
                for c in 0..<cols {
                    let cx = Double(c) / Double(cols - 1) - 0.5
                    let distFromCenter = sqrt(cx * cx * 2.2 + rz * rz * 1.4)
                    let envelope = max(0.0, 1.0 - distFromCenter * 1.35)
                    let bandVal = Double(bands[(c + r) % bands.count])
                    let ridge = (sin(cx * 10.0 + time * 2.4) * cos(rz * 8.0 - time * 1.6) * 0.5 + 0.5)
                    let heightPx = envelope * (30.0 + 135.0 * (bandVal * 0.65 + Double(beat) * 0.35) * (0.4 + ridge * 0.8))

                    // Isometric projection
                    let isoX = centerX + (cx - rz * 0.45) * spanX
                    let isoY = centerY + (rz * 0.85 + cx * 0.18) * spanY - heightPx

                    let dotSize = 2.0 + envelope * 2.2
                    let rect = CGRect(x: isoX - dotSize * 0.5, y: isoY - dotSize * 0.5, width: dotSize, height: dotSize)
                    let alpha = 0.25 + 0.75 * envelope
                    let color = heightPx > 85
                        ? Color.white.opacity(alpha)
                        : Color(red: 0.86, green: 0.62, blue: 1.0).opacity(alpha * 0.85)
                    ctx.fill(Path(ellipseIn: rect), with: .color(color))
                }
            }
        }
    }
}

// MARK: - Scene 3: Monochrome Perspective Warp Tunnel

private struct WarpTunnelCanvas: View {
    let time: Double
    let bands: [Float]
    let beat: Float

    var body: some View {
        Canvas { ctx, size in
            let w = size.width
            let h = size.height
            ctx.fill(Path(CGRect(origin: .zero, size: size)), with: .color(.black))

            let vanishX = w * (0.58 + 0.08 * sin(time * 0.6))
            let vanishY = h * (0.36 + 0.06 * cos(time * 0.5))
            let ringCount = 34
            let pointsPerSide = 14

            for r in 0..<ringCount {
                let t = Double(r) / Double(ringCount - 1)
                let persp = pow(t, 1.45)
                let halfW = w * 0.75 * persp
                let halfH = h * 0.75 * persp
                let bandVal = Double(bands[r % bands.count])
                let warpAmp = (3.0 + Double(beat) * 22.0) * persp

                var path = Path()
                var pts: [CGPoint] = []

                // Top edge
                for i in 0..<pointsPerSide {
                    let u = Double(i) / Double(pointsPerSide)
                    let x = vanishX - halfW + u * halfW * 2.0
                    let wobble = sin(u * 8.0 + time * 3.0 - Double(r) * 0.4) * warpAmp * (0.4 + bandVal)
                    pts.append(CGPoint(x: x, y: vanishY - halfH + wobble))
                }
                // Right edge
                for i in 0..<pointsPerSide {
                    let u = Double(i) / Double(pointsPerSide)
                    let y = vanishY - halfH + u * halfH * 2.0
                    let wobble = cos(u * 9.0 - time * 2.6 + Double(r) * 0.35) * warpAmp * (0.4 + bandVal)
                    pts.append(CGPoint(x: vanishX + halfW + wobble, y: y))
                }
                // Bottom edge
                for i in 0..<pointsPerSide {
                    let u = Double(i) / Double(pointsPerSide)
                    let x = vanishX + halfW - u * halfW * 2.0
                    let wobble = sin(u * 8.0 - time * 2.9 + Double(r) * 0.4) * warpAmp * (0.4 + bandVal)
                    pts.append(CGPoint(x: x, y: vanishY + halfH + wobble))
                }
                // Left edge
                for i in 0..<pointsPerSide {
                    let u = Double(i) / Double(pointsPerSide)
                    let y = vanishY + halfH - u * halfH * 2.0
                    let wobble = cos(u * 9.0 + time * 2.4 - Double(r) * 0.35) * warpAmp * (0.4 + bandVal)
                    pts.append(CGPoint(x: vanishX - halfW + wobble, y: y))
                }

                if let first = pts.first {
                    path.move(to: first)
                    for p in pts.dropFirst() { path.addLine(to: p) }
                    path.closeSubpath()
                }
                let opacity = 0.20 + 0.72 * persp
                ctx.stroke(path, with: .color(Color.white.opacity(opacity)), lineWidth: 0.9 + 1.4 * persp)
            }
        }
    }
}

// MARK: - Scene 4: Soft Ambient Color Bloom

private struct AmbientBloomCanvas: View {
    let time: Double
    let bands: [Float]
    let beat: Float

    var body: some View {
        Canvas { ctx, size in
            let w = size.width
            let h = size.height
            ctx.fill(Path(CGRect(origin: .zero, size: size)), with: .color(Color(red: 0.05, green: 0.05, blue: 0.07)))

            let phase = (time * 0.12).truncatingRemainder(dividingBy: 3.0)
            let palette: [(Color, Color, Color)] = [
                (Color(red: 0.35, green: 0.82, blue: 0.48), Color(red: 0.75, green: 0.36, blue: 0.88), Color(red: 0.92, green: 0.85, blue: 0.70)),
                (Color(red: 0.94, green: 0.22, blue: 0.56), Color(red: 0.95, green: 0.65, blue: 0.14), Color(red: 0.45, green: 0.16, blue: 0.68)),
                (Color(red: 0.68, green: 0.74, blue: 0.42), Color(red: 0.25, green: 0.42, blue: 0.32), Color(red: 0.88, green: 0.82, blue: 0.58)),
            ]
            let pIdx = Int(phase) % palette.count
            let cols = palette[pIdx]
            let pulse = 1.0 + Double(beat) * 0.22

            let orbs: [(CGPoint, Double, Color)] = [
                (CGPoint(x: w * (0.28 + 0.14 * sin(time * 0.45)), y: h * (0.35 + 0.12 * cos(time * 0.38))), max(w, h) * 0.48 * pulse, cols.0),
                (CGPoint(x: w * (0.72 + 0.14 * cos(time * 0.40)), y: h * (0.58 + 0.14 * sin(time * 0.44))), max(w, h) * 0.52 * pulse, cols.1),
                (CGPoint(x: w * (0.50 + 0.12 * sin(time * 0.30)), y: h * (0.68 + 0.10 * cos(time * 0.35))), max(w, h) * 0.44 * pulse, cols.2),
            ]

            for (center, radius, color) in orbs {
                let rect = CGRect(x: center.x - radius, y: center.y - radius, width: radius * 2, height: radius * 2)
                ctx.fill(
                    Path(ellipseIn: rect),
                    with: .radialGradient(
                        Gradient(colors: [color.opacity(0.85), color.opacity(0.0)]),
                        center: center,
                        startRadius: 10,
                        endRadius: radius
                    )
                )
            }
        }
    }
}
