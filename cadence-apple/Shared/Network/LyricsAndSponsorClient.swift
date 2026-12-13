import Foundation

final class LyricsAndSponsorClient: @unchecked Sendable {
    private let session: URLSession
    private let ytmClient: YtmClient
    private let lyricsCacheDir: URL

    init(session: URLSession = .shared, ytmClient: YtmClient) {
        self.session = session
        self.ytmClient = ytmClient
        let appSup = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first!
        lyricsCacheDir = appSup.appendingPathComponent("CadenceLyricsCacheV2", isDirectory: true)
        try? FileManager.default.createDirectory(at: lyricsCacheDir, withIntermediateDirectories: true)
    }

    private func loadCachedLyrics(videoId: String) -> LyricsData? {
        let url = lyricsCacheDir.appendingPathComponent("\(videoId).json")
        guard let data = try? Data(contentsOf: url) else { return nil }
        return try? JSONDecoder().decode(LyricsData.self, from: data)
    }

    private func saveCachedLyrics(videoId: String, lyrics: LyricsData) {
        let url = lyricsCacheDir.appendingPathComponent("\(videoId).json")
        if let data = try? JSONEncoder().encode(lyrics) {
            try? data.write(to: url, options: .atomic)
        }
    }

    func fetchLyrics(track: Track) async -> LyricsData? {
        if let cached = loadCachedLyrics(videoId: track.id), cached.hasWordTiming {
            return cached
        }

        let cleanedTitle = Self.cleanTrackTitle(track.title)
        let rawArtist = track.artists.first ?? track.artistDisplay
        let primaryArtist = Self.cleanArtistName(rawArtist)

        // 1. Try LyricsPlus (real Apple Music / Musixmatch word-synced)
        let plusLyrics = await fetchLyricsPlus(title: cleanedTitle, artist: primaryArtist, durationSec: track.durationSeconds)
        if let plusLyrics, plusLyrics.hasWordTiming {
            saveCachedLyrics(videoId: track.id, lyrics: plusLyrics)
            return plusLyrics
        }

        // 2. Try Apple Music Word-Synced TTML via lyrics-api.boidu.dev
        let ttmlLyrics = await fetchBoiduTtmlLyrics(title: cleanedTitle, artist: primaryArtist, durationSec: track.durationSeconds)
        if let ttmlLyrics, ttmlLyrics.hasWordTiming {
            saveCachedLyrics(videoId: track.id, lyrics: ttmlLyrics)
            return ttmlLyrics
        }

        // 3. Check LRCLIB (may have word-synced YAML `lyricsfile` even when Apple Music only has line-sync)
        let lrcLyrics = await fetchLrclibLyrics(title: cleanedTitle, artist: primaryArtist, durationSec: track.durationSeconds)
        if let lrcLyrics, lrcLyrics.hasWordTiming {
            saveCachedLyrics(videoId: track.id, lyrics: lrcLyrics)
            return lrcLyrics
        }

        // 4. Otherwise synthesize word-level timing from synced lines
        if let synced = plusLyrics ?? ttmlLyrics ?? lrcLyrics {
            let wordSynced = Self.synthesizeWordTiming(for: synced)
            saveCachedLyrics(videoId: track.id, lyrics: wordSynced)
            return wordSynced
        }

        // 5. Fallback: YouTube Music plain lyrics
        if let ytmPlain = await ytmClient.fetchYtmLyrics(videoId: track.id) {
            let lines = ytmPlain.components(separatedBy: .newlines).enumerated().map { idx, line in
                LyricLine(startMs: idx * 3000, text: line)
            }
            let plainData = LyricsData(lines: lines, isSynced: false, source: "YouTube Music")
            saveCachedLyrics(videoId: track.id, lyrics: plainData)
            return plainData
        }
        return loadCachedLyrics(videoId: track.id)
    }

    private func fetchLyricsPlus(title: String, artist: String, durationSec: Int) async -> LyricsData? {
        var comps = URLComponents(string: "https://lyricsplus.binimum.org/v2/lyrics/get")
        var items = [
            URLQueryItem(name: "title", value: title),
            URLQueryItem(name: "artist", value: artist),
            URLQueryItem(name: "source", value: "apple,lyricsplus,musixmatch"),
        ]
        if durationSec > 0 {
            items.append(URLQueryItem(name: "duration", value: "\(durationSec)"))
        }
        comps?.queryItems = items
        guard let url = comps?.url else { return nil }

        var req = URLRequest(url: url)
        req.timeoutInterval = 6.0
        guard let (data, resp) = try? await session.data(for: req),
              let http = resp as? HTTPURLResponse,
              http.statusCode == 200,
              let root = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let arr = root["lyrics"] as? [[String: Any]],
              !arr.isEmpty else {
            return nil
        }

        var lines: [LyricLine] = []
        for item in arr {
            let lineStart = item["time"] as? Int ?? 0
            let lineDur = item["duration"] as? Int ?? 0
            let lineEnd = lineDur > 0 ? (lineStart + lineDur) : nil
            let text = (item["text"] as? String ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            guard !text.isEmpty else { continue }

            var words: [LyricWord] = []
            if let syllabus = item["syllabus"] as? [[String: Any]], !syllabus.isEmpty {
                var curWord = ""
                var curStart: Int? = nil
                var curEnd = 0
                for syl in syllabus {
                    let sText = syl["text"] as? String ?? ""
                    let sStart = syl["time"] as? Int ?? lineStart
                    let sDur = syl["duration"] as? Int ?? 250
                    let trimmed = sText.trimmingCharacters(in: .whitespacesAndNewlines)
                    if !trimmed.isEmpty {
                        if curStart == nil { curStart = sStart }
                        curWord += trimmed
                        curEnd = max(sStart + 50, sStart + sDur)
                    }
                    if sText.hasSuffix(" ") || sText.hasSuffix("\t") {
                        if let st = curStart, !curWord.isEmpty {
                            words.append(LyricWord(startMs: st, endMs: max(st + 50, curEnd), text: curWord))
                        }
                        curWord = ""
                        curStart = nil
                        curEnd = 0
                    }
                }
                if let st = curStart, !curWord.isEmpty {
                    words.append(LyricWord(startMs: st, endMs: max(st + 50, curEnd), text: curWord))
                }
            }
            lines.append(LyricLine(startMs: lineStart, endMs: lineEnd, text: text, words: words))
        }
        guard !lines.isEmpty else { return nil }
        let lyricsType = (root["type"] as? String ?? "").lowercased()
        let hasTimestamps = lines.contains { $0.startMs > 0 }
        if lyricsType == "unsynced" || (lines.count > 1 && !hasTimestamps) {
            return nil
        }
        let hasWords = lines.contains { !$0.words.isEmpty }
        return LyricsData(lines: lines, isSynced: true, source: hasWords ? "Apple Music (Word-Synced)" : "LyricsPlus")
    }

    static func synthesizeWordTiming(for lyrics: LyricsData) -> LyricsData {
        guard lyrics.isSynced, !lyrics.hasWordTiming else { return lyrics }
        var outLines: [LyricLine] = []
        for idx in lyrics.lines.indices {
            let line = lyrics.lines[idx]
            let tokens = line.text.split(whereSeparator: { $0.isWhitespace }).map(String.init)
            guard !tokens.isEmpty else {
                outLines.append(line)
                continue
            }
            let nextStart = (idx + 1 < lyrics.lines.count) ? lyrics.lines[idx + 1].startMs : (line.startMs + 3500)
            let rawEnd = line.endMs ?? nextStart
            let windowMs = max(600, min(max(1200, tokens.count * 420), rawEnd - line.startMs))

            let weights: [Double] = tokens.map { tok in
                let base = Double(max(1, tok.count))
                let pause: Double = (tok.hasSuffix(",") || tok.hasSuffix(".") || tok.hasSuffix("!") || tok.hasSuffix("?")) ? 1.5 : 0.0
                return base + pause
            }
            let totalWeight = max(1.0, weights.reduce(0, +))
            var cursor = Double(line.startMs)
            var words: [LyricWord] = []
            for (wIdx, tok) in tokens.enumerated() {
                let dur = Double(windowMs) * (weights[wIdx] / totalWeight)
                let wStart = Int(cursor.rounded())
                let wEnd = max(wStart + 60, Int((cursor + dur).rounded()))
                words.append(LyricWord(startMs: wStart, endMs: wEnd, text: tok))
                cursor += dur
            }
            outLines.append(LyricLine(startMs: line.startMs, endMs: line.endMs, text: line.text, words: words))
        }
        return LyricsData(lines: outLines, isSynced: true, source: "\(lyrics.source) (Word-Synced)")
    }

    private func fetchBoiduTtmlLyrics(title: String, artist: String, durationSec: Int) async -> LyricsData? {
        var comps = URLComponents(string: "https://lyrics-api.boidu.dev/getLyrics")
        var items = [
            URLQueryItem(name: "s", value: title),
            URLQueryItem(name: "a", value: artist),
        ]
        if durationSec > 0 {
            items.append(URLQueryItem(name: "d", value: "\(durationSec)"))
        }
        comps?.queryItems = items
        guard let url = comps?.url else { return nil }

        var req = URLRequest(url: url)
        req.timeoutInterval = 5.0
        guard let (data, resp) = try? await session.data(for: req),
              let http = resp as? HTTPURLResponse,
              http.statusCode == 200,
              let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let ttml = obj["ttml"] as? String,
              !ttml.isEmpty else {
            return nil
        }

        let parsed = Self.parseTtml(ttml)
        guard !parsed.isEmpty else { return nil }
        let hasWords = parsed.contains { !$0.words.isEmpty }
        return LyricsData(
            lines: parsed,
            isSynced: true,
            source: hasWords ? "Apple Music (Word-Synced)" : "Apple Music"
        )
    }

    private func fetchLrclibLyrics(title: String, artist: String, durationSec: Int) async -> LyricsData? {
        var comps = URLComponents(string: "https://lrclib.net/api/get")
        var items = [
            URLQueryItem(name: "track_name", value: title),
            URLQueryItem(name: "artist_name", value: artist),
        ]
        if durationSec > 0 {
            items.append(URLQueryItem(name: "duration", value: "\(durationSec)"))
        }
        comps?.queryItems = items
        if let url = comps?.url,
           let (data, resp) = try? await session.data(from: url),
           let http = resp as? HTTPURLResponse,
           http.statusCode == 200,
           let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
           let parsed = parseLrclibObject(obj) {
            return parsed
        }

        // Search fallback when exact duration/title differs slightly
        var searchComps = URLComponents(string: "https://lrclib.net/api/search")
        searchComps?.queryItems = [
            URLQueryItem(name: "track_name", value: title),
            URLQueryItem(name: "artist_name", value: artist),
        ]
        if let searchUrl = searchComps?.url,
           let (data, resp) = try? await session.data(from: searchUrl),
           let http = resp as? HTTPURLResponse,
           http.statusCode == 200,
           let arr = try? JSONSerialization.jsonObject(with: data) as? [[String: Any]],
           !arr.isEmpty {
            let best = arr.min { a, b in
                let da = abs(Int((a["duration"] as? Double ?? 0).rounded()) - durationSec)
                let db = abs(Int((b["duration"] as? Double ?? 0).rounded()) - durationSec)
                return da < db
            } ?? arr[0]
            if let parsed = parseLrclibObject(best) {
                return parsed
            }
        }
        return nil
    }

    private func parseLrclibObject(_ obj: [String: Any]) -> LyricsData? {
        if let yaml = obj["lyricsfile"] as? String, !yaml.isEmpty {
            let parsed = Self.parseLrclibYaml(yaml)
            if !parsed.isEmpty {
                let hasWords = parsed.contains { !$0.words.isEmpty }
                return LyricsData(
                    lines: parsed,
                    isSynced: true,
                    source: hasWords ? "LRCLIB (Word-Synced)" : "LRCLIB"
                )
            }
        }
        if let synced = obj["syncedLyrics"] as? String, !synced.isEmpty {
            let parsed = parseLrc(synced)
            if !parsed.isEmpty {
                return LyricsData(lines: parsed, isSynced: true, source: "LRCLIB")
            }
        }
        if let plain = obj["plainLyrics"] as? String, !plain.isEmpty {
            let lines = plain.components(separatedBy: .newlines).enumerated().map { idx, line in
                LyricLine(startMs: idx * 3000, text: line)
            }
            return LyricsData(lines: lines, isSynced: false, source: "LRCLIB")
        }
        return nil
    }

    func fetchSponsorSegments(videoId: String) async -> [SponsorSegment] {
        var comps = URLComponents(string: "https://sponsor.ajay.app/api/skipSegments")
        comps?.queryItems = [
            URLQueryItem(name: "videoID", value: videoId),
            URLQueryItem(name: "categories", value: "[\"music_offtopic\",\"intro\",\"outro\"]"),
        ]
        guard let url = comps?.url,
              let (data, resp) = try? await session.data(from: url),
              let http = resp as? HTTPURLResponse,
              http.statusCode == 200,
              let arr = try? JSONSerialization.jsonObject(with: data) as? [[String: Any]] else {
            return []
        }
        return arr.compactMap { item in
            guard let seg = item["segment"] as? [Double], seg.count >= 2 else { return nil }
            let cat = item["category"] as? String ?? "music_offtopic"
            return SponsorSegment(startMs: Int(seg[0] * 1000), endMs: Int(seg[1] * 1000), category: cat)
        }
    }

    static func cleanArtistName(_ raw: String) -> String {
        let parts = raw
            .replacingOccurrences(of: "·", with: "•")
            .components(separatedBy: "•")
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }

        let typePrefixes: Set<String> = ["song", "video", "single", "album", "ep", "podcast", "episode"]
        let filtered = parts.filter { part in
            let lower = part.lowercased()
            if typePrefixes.contains(lower) { return false }
            if lower.contains("views") || lower.contains("plays") || lower.contains("subscribers") { return false }
            if lower.range(of: #"^\d+:\d{2}$"#, options: .regularExpression) != nil { return false }
            return true
        }
        return filtered.first ?? raw.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    static func parseLrclibYaml(_ raw: String) -> [LyricLine] {
        var result: [LyricLine] = []
        var curLineText: String?
        var curLineStart: Int?
        var curLineEnd: Int?
        var curWords: [(text: String, startMs: Int, endMs: Int?)] = []
        var inWords = false
        var curWordText: String?
        var curWordStart: Int?

        func flushWord() {
            if let wt = curWordText?.trimmingCharacters(in: .whitespacesAndNewlines),
               !wt.isEmpty,
               let ws = curWordStart {
                curWords.append((text: wt, startMs: ws, endMs: nil))
            }
            curWordText = nil
            curWordStart = nil
        }

        func flushLine() {
            flushWord()
            if let text = curLineText?.trimmingCharacters(in: .whitespacesAndNewlines),
               !text.isEmpty,
               let start = curLineStart {
                var builtWords: [LyricWord] = []
                for idx in 0..<curWords.count {
                    let w = curWords[idx]
                    let nextStart = (idx + 1 < curWords.count) ? curWords[idx + 1].startMs : (curLineEnd ?? (w.startMs + 450))
                    let endMs = max(w.startMs + 60, nextStart)
                    builtWords.append(LyricWord(startMs: w.startMs, endMs: endMs, text: w.text))
                }
                result.append(LyricLine(startMs: start, endMs: curLineEnd, text: text, words: builtWords))
            }
            curLineText = nil
            curLineStart = nil
            curLineEnd = nil
            curWords = []
            inWords = false
        }

        func unquote(_ s: String) -> String {
            var v = s.trimmingCharacters(in: .whitespacesAndNewlines)
            if (v.hasPrefix("'") && v.hasSuffix("'")) || (v.hasPrefix("\"") && v.hasSuffix("\"")), v.count >= 2 {
                v = String(v.dropFirst().dropLast())
                v = v.replacingOccurrences(of: "''", with: "'")
            }
            return v
        }

        for line in raw.components(separatedBy: .newlines) {
            let trimmed = line.trimmingCharacters(in: .whitespaces)
            if trimmed.hasPrefix("- text:") && !line.hasPrefix("  -") {
                flushLine()
                curLineText = unquote(String(trimmed.dropFirst("- text:".count)))
            } else if curLineText != nil && !inWords && trimmed.hasPrefix("start_ms:") {
                curLineStart = Int(trimmed.dropFirst("start_ms:".count).trimmingCharacters(in: .whitespaces))
            } else if curLineText != nil && !inWords && trimmed.hasPrefix("end_ms:") {
                curLineEnd = Int(trimmed.dropFirst("end_ms:".count).trimmingCharacters(in: .whitespaces))
            } else if curLineText != nil && trimmed == "words:" {
                inWords = true
            } else if inWords && trimmed.hasPrefix("- text:") {
                flushWord()
                curWordText = unquote(String(trimmed.dropFirst("- text:".count)))
            } else if inWords && trimmed.hasPrefix("start_ms:") {
                curWordStart = Int(trimmed.dropFirst("start_ms:".count).trimmingCharacters(in: .whitespaces))
            } else if inWords && trimmed.hasPrefix("end_ms:") {
                if let e = Int(trimmed.dropFirst("end_ms:".count).trimmingCharacters(in: .whitespaces)),
                   let wt = curWordText?.trimmingCharacters(in: .whitespacesAndNewlines),
                   !wt.isEmpty,
                   let ws = curWordStart {
                    curWords.append((text: wt, startMs: ws, endMs: e))
                    curWordText = nil
                    curWordStart = nil
                }
            }
        }
        flushLine()
        return result.sorted { $0.startMs < $1.startMs }
    }

    static func cleanTrackTitle(_ raw: String) -> String {
        let patterns = [
            #"\s*[\(\[]official\s*(music\s*)?(video|audio|lyric\s*video|visualizer|hd|4k)[\)\]]"#,
            #"\s*[\(\[](explicit|remastered(\s*\d{4})?|audio|lyrics?)[\)\]]"#,
        ]
        var s = raw
        for pat in patterns {
            if let regex = try? NSRegularExpression(pattern: pat, options: [.caseInsensitive]) {
                s = regex.stringByReplacingMatches(in: s, range: NSRange(location: 0, length: (s as NSString).length), withTemplate: "")
            }
        }
        return s.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    static func parseTtml(_ xmlString: String) -> [LyricLine] {
        guard let data = xmlString.data(using: .utf8) else { return [] }
        let delegate = TtmlXmlDelegate()
        let parser = XMLParser(data: data)
        parser.delegate = delegate
        parser.parse()
        return delegate.lines.sorted { $0.startMs < $1.startMs }
    }

    static func parseTtmlTimeMs(_ raw: String?) -> Int? {
        guard let raw else { return nil }
        let s = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !s.isEmpty else { return nil }
        let parts = s.split(separator: ":").map(String.init)
        switch parts.count {
        case 1:
            guard let sec = Double(parts[0]) else { return nil }
            return Int((sec * 1000.0).rounded())
        case 2:
            guard let min = Double(parts[0]), let sec = Double(parts[1]) else { return nil }
            return Int(((min * 60.0 + sec) * 1000.0).rounded())
        case 3:
            guard let hr = Double(parts[0]), let min = Double(parts[1]), let sec = Double(parts[2]) else { return nil }
            return Int(((hr * 3600.0 + min * 60.0 + sec) * 1000.0).rounded())
        default:
            return nil
        }
    }

    private func parseLrc(_ raw: String) -> [LyricLine] {
        let regex = try? NSRegularExpression(pattern: #"\[(\d{1,2}):(\d{2})(?:\.(\d{1,3}))?\]\s*(.*)"#)
        var lines: [LyricLine] = []
        for row in raw.components(separatedBy: .newlines) {
            let ns = row as NSString
            guard let match = regex?.firstMatch(in: row, range: NSRange(location: 0, length: ns.length)) else { continue }
            let min = Int(ns.substring(with: match.range(at: 1))) ?? 0
            let sec = Int(ns.substring(with: match.range(at: 2))) ?? 0
            let fracStr = match.range(at: 3).location != NSNotFound ? ns.substring(with: match.range(at: 3)) : "0"
            let msPart: Int
            switch fracStr.count {
            case 1: msPart = (Int(fracStr) ?? 0) * 100
            case 2: msPart = (Int(fracStr) ?? 0) * 10
            default: msPart = Int(fracStr.prefix(3)) ?? 0
            }
            let text = ns.substring(with: match.range(at: 4)).trimmingCharacters(in: .whitespaces)
            lines.append(LyricLine(startMs: (min * 60 + sec) * 1000 + msPart, text: text))
        }
        return lines.sorted { $0.startMs < $1.startMs }
    }
}

private final class TtmlXmlDelegate: NSObject, XMLParserDelegate {
    var lines: [LyricLine] = []

    private var inP = false
    private var pStartMs = 0
    private var pEndMs: Int?
    private var pText = ""
    private var pWords: [LyricWord] = []

    private var spanDepth = 0
    private var bgDepth = 0
    private var curSpanStartMs: Int?
    private var curSpanEndMs: Int?
    private var curSpanText = ""

    func parser(
        _ parser: XMLParser,
        didStartElement elementName: String,
        namespaceURI: String?,
        qualifiedName qName: String?,
        attributes attributeDict: [String: String] = [:]
    ) {
        let local = elementName.components(separatedBy: ":").last ?? elementName
        if local == "p" {
            inP = true
            pStartMs = LyricsAndSponsorClient.parseTtmlTimeMs(attributeDict["begin"]) ?? 0
            pEndMs = LyricsAndSponsorClient.parseTtmlTimeMs(attributeDict["end"])
            pText = ""
            pWords = []
            spanDepth = 0
            bgDepth = 0
        } else if inP && local == "span" {
            spanDepth += 1
            let role = attributeDict["ttm:role"] ?? attributeDict["role"]
            if role == "x-bg" || bgDepth > 0 {
                bgDepth += 1
                return
            }
            curSpanStartMs = LyricsAndSponsorClient.parseTtmlTimeMs(attributeDict["begin"])
            curSpanEndMs = LyricsAndSponsorClient.parseTtmlTimeMs(attributeDict["end"])
            curSpanText = ""
        }
    }

    func parser(_ parser: XMLParser, foundCharacters string: String) {
        guard inP, bgDepth == 0 else { return }
        if spanDepth > 0 && curSpanStartMs != nil {
            curSpanText += string
        } else {
            pText += string
        }
    }

    func parser(
        _ parser: XMLParser,
        didEndElement elementName: String,
        namespaceURI: String?,
        qualifiedName qName: String?
    ) {
        let local = elementName.components(separatedBy: ":").last ?? elementName
        if local == "span" && inP {
            if bgDepth > 0 {
                bgDepth -= 1
                spanDepth = max(0, spanDepth - 1)
                return
            }
            if let ws = curSpanStartMs {
                let word = curSpanText.trimmingCharacters(in: .whitespacesAndNewlines)
                if !word.isEmpty {
                    let we = curSpanEndMs ?? (ws + 450)
                    pWords.append(LyricWord(startMs: ws, endMs: max(ws + 50, we), text: word))
                    if !pText.isEmpty && !pText.hasSuffix(" ") {
                        pText += " "
                    }
                    pText += word
                }
            }
            curSpanStartMs = nil
            curSpanEndMs = nil
            curSpanText = ""
            spanDepth = max(0, spanDepth - 1)
        } else if local == "p" && inP {
            let trimmed = pText.trimmingCharacters(in: .whitespacesAndNewlines)
            if !trimmed.isEmpty {
                lines.append(LyricLine(startMs: pStartMs, endMs: pEndMs, text: trimmed, words: pWords))
            }
            inP = false
        }
    }
}
