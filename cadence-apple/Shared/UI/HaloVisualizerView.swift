import SwiftUI

private final class AppleAirParticle {
    var x: CGFloat
    var y: CGFloat
    var vx: CGFloat
    var vy: CGFloat
    let baseSize: CGFloat
    let bandIndex: Int
    let phaseOffset: CGFloat
    let isAccent: Bool

    init(
        x: CGFloat,
        y: CGFloat,
        vx: CGFloat,
        vy: CGFloat,
        baseSize: CGFloat,
        bandIndex: Int,
        phaseOffset: CGFloat,
        isAccent: Bool
    ) {
        self.x = x
        self.y = y
        self.vx = vx
        self.vy = vy
        self.baseSize = baseSize
        self.bandIndex = bandIndex
        self.phaseOffset = phaseOffset
        self.isAccent = isAccent
    }
}

private final class PulseSimState {
    let particles: [AppleAirParticle] = (0..<48).map { idx in
        AppleAirParticle(
            x: CGFloat.random(in: 0...1),
            y: CGFloat.random(in: 0...1),
            vx: CGFloat.random(in: -0.02...0.02),
            vy: CGFloat.random(in: -0.02...0.02),
            baseSize: CGFloat.random(in: 1.8...5.5),
            bandIndex: idx % 32,
            phaseOffset: CGFloat.random(in: 0...(2 * .pi)),
            isAccent: idx % 3 == 0
        )
    }
    var lastTick: Date = .now
    var prevBeat: Float = 0
}

struct PulseHaloCanvasView: View {
    let now: Date
    let isPlaying: Bool
    let bands: [Float]
    let beat: Float
    let primaryColor: Color
    let accentColor: Color
    let showHaloRing: Bool

    @State private var sim = PulseSimState()

    var body: some View {
        Canvas { context, size in
            let dt = CGFloat(min(0.05, max(0.001, now.timeIntervalSince(sim.lastTick))))
            let t = CGFloat(now.timeIntervalSinceReferenceDate)
            let beatDelta = max(0, beat - sim.prevBeat)
            sim.lastTick = now
            sim.prevBeat = beat

            for p in sim.particles {
                let amp = CGFloat(bands[p.bandIndex])
                if isPlaying {
                    let dx = p.x - 0.5
                    let dy = p.y - 0.5
                    let dist = max(0.06, hypot(dx, dy))
                    let nx = dx / dist
                    let ny = dy / dist
                    let swirl = t * 0.55 + p.phaseOffset + dist * 3.2
                    let airVx = cos(swirl) * (0.022 + amp * 0.055)
                    let airVy = sin(swirl) * (0.022 + amp * 0.055) - 0.008
                    let gust = (CGFloat(beatDelta) * 0.95 + CGFloat(beat) * 0.06) / (dist * 1.6 + 0.25)
                    p.vx = p.vx * 0.94 + airVx * 0.06 + (nx * gust - ny * gust * 0.45) * dt
                    p.vy = p.vy * 0.94 + airVy * 0.06 + (ny * gust + nx * gust * 0.45) * dt
                } else {
                    let driftX = cos(t * 0.45 + p.phaseOffset) * 0.012
                    let driftY = sin(t * 0.38 + p.phaseOffset * 1.3) * 0.012 - 0.006
                    p.vx = p.vx * 0.96 + driftX * 0.04
                    p.vy = p.vy * 0.96 + driftY * 0.04
                }
                let speed = hypot(p.vx, p.vy)
                if speed > 0.42 {
                    p.vx = (p.vx / speed) * 0.42
                    p.vy = (p.vy / speed) * 0.42
                }
                p.x = (p.x + p.vx * dt + 1).truncatingRemainder(dividingBy: 1)
                p.y = (p.y + p.vy * dt + 1).truncatingRemainder(dividingBy: 1)
            }

            let w = size.width
            let h = size.height
            let cx = w * 0.5
            let cy = h * 0.5
            let minDim = min(w, h)
            let beatExpand = CGFloat(beat) * 0.042
            let baseR = minDim * (0.22 + beatExpand)
            let maxSpike = minDim * 0.095

            // Ambient radial aura
            let auraR = max(10, baseR + maxSpike * 1.25)
            let auraGrad = Gradient(colors: [
                primaryColor.opacity(min(0.45, 0.22 + Double(beat) * 0.18)),
                accentColor.opacity(min(0.22, 0.08 + Double(beat) * 0.10)),
                .clear,
            ])
            context.fill(
                Path(ellipseIn: CGRect(x: cx - auraR, y: cy - auraR, width: auraR * 2, height: auraR * 2)),
                with: .radialGradient(auraGrad, center: CGPoint(x: cx, y: cy), startRadius: 0, endRadius: auraR)
            )

            // Draw air particles
            for p in sim.particles {
                let amp = CGFloat(bands[p.bandIndex])
                let px = p.x * w
                let py = p.y * h
                let pColor = p.isAccent ? accentColor : .white
                let pSize = p.baseSize * (1 + amp * 0.55 + CGFloat(beat) * 0.25)
                let pAlpha = min(0.85, max(0.14, 0.20 + Double(amp) * 0.42 + Double(beat) * 0.18))

                context.fill(
                    Path(ellipseIn: CGRect(x: px - pSize * 2.5, y: py - pSize * 2.5, width: pSize * 5, height: pSize * 5)),
                    with: .color(pColor.opacity(pAlpha * 0.24))
                )
                context.fill(
                    Path(ellipseIn: CGRect(x: px - pSize, y: py - pSize, width: pSize * 2, height: pSize * 2)),
                    with: .color(pColor.opacity(pAlpha))
                )
            }

            guard showHaloRing else { return }

            // Smooth closed Bezier Halo
            let n = bands.count
            let vertices: [CGPoint] = (0..<n).map { i in
                let prev = bands[(i - 1 + n) % n]
                let cur = bands[i]
                let next = bands[(i + 1) % n]
                let smooth = CGFloat(prev * 0.22 + cur * 0.56 + next * 0.22)
                let r = baseR + smooth * maxSpike
                let angle = (Double(i) / Double(n)) * 2.0 * .pi - .pi / 2.0
                return CGPoint(x: cx + CGFloat(cos(angle)) * r, y: cy + CGFloat(sin(angle)) * r)
            }

            var haloPath = Path()
            let firstMid = CGPoint(
                x: (vertices[n - 1].x + vertices[0].x) * 0.5,
                y: (vertices[n - 1].y + vertices[0].y) * 0.5
            )
            haloPath.move(to: firstMid)
            for i in 0..<n {
                let p0 = vertices[i]
                let p1 = vertices[(i + 1) % n]
                let mid = CGPoint(x: (p0.x + p1.x) * 0.5, y: (p0.y + p1.y) * 0.5)
                haloPath.addQuadCurve(to: mid, control: p0)
            }
            haloPath.closeSubpath()

            let fillGrad = Gradient(colors: [
                primaryColor.opacity(min(0.28, 0.12 + Double(beat) * 0.12)),
                accentColor.opacity(min(0.36, 0.20 + Double(beat) * 0.14)),
            ])
            context.fill(
                haloPath,
                with: .radialGradient(fillGrad, center: CGPoint(x: cx, y: cy), startRadius: 0, endRadius: baseR + maxSpike)
            )

            let sweepGrad = Gradient(colors: [primaryColor, .white, accentColor, primaryColor])
            context.stroke(
                haloPath,
                with: .conicGradient(sweepGrad, center: CGPoint(x: cx, y: cy)),
                style: StrokeStyle(lineWidth: 7 + CGFloat(beat) * 2.5, lineCap: .round, lineJoin: .round)
            )
            context.stroke(
                haloPath,
                with: .conicGradient(sweepGrad, center: CGPoint(x: cx, y: cy)),
                style: StrokeStyle(lineWidth: 2.8 + CGFloat(beat) * 1.0, lineCap: .round, lineJoin: .round)
            )

            let innerR = max(8, baseR * 0.72)
            context.stroke(
                Path(ellipseIn: CGRect(x: cx - innerR, y: cy - innerR, width: innerR * 2, height: innerR * 2)),
                with: .color(.white.opacity(min(0.36, 0.16 + Double(beat) * 0.16))),
                style: StrokeStyle(lineWidth: 1.4)
            )
        }
    }
}

struct HaloVisualizerView: View {
    @ObservedObject var audioEngine: CadenceAudioEngine
    let primaryColor: Color
    let accentColor: Color

    var body: some View {
        VStack(spacing: 12) {
            TimelineView(.animation(minimumInterval: 1.0 / 60.0)) { timeline in
                let (bands, beat): ([Float], Float) = audioEngine.isPlaying
                    ? audioEngine.fftAnalyzer.sampleSpectrum()
                    : ([Float](repeating: 0.04, count: 32), Float(0))
                PulseHaloCanvasView(
                    now: timeline.date,
                    isPlaying: audioEngine.isPlaying,
                    bands: bands,
                    beat: beat,
                    primaryColor: primaryColor,
                    accentColor: accentColor,
                    showHaloRing: true
                )
            }

            if let track = audioEngine.currentTrack {
                VStack(spacing: 3) {
                    Text(track.title)
                        .font(.subheadline.bold())
                        .foregroundStyle(.white)
                        .lineLimit(1)
                    Text(track.artistDisplay)
                        .font(.caption)
                        .foregroundStyle(.white.opacity(0.7))
                        .lineLimit(1)
                }
            }
        }
        .padding(.horizontal, 20)
        .padding(.vertical, 12)
    }
}
