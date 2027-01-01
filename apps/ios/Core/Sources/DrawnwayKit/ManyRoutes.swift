import DrawnwayCore
import Foundation

/// How bringing in several routes at once ended.
struct RoutesBrought: Equatable {
    var added = 0
    /// Of `added`, the ones that were in the list before. None is kept twice.
    var known = 0
    /// The files, or the lines of one, that no route could be made of.
    var refused = 0
    /// The names of the files that could not be read.
    var failed: [String] = []
    /// The files past the most brought at once, which were not looked at.
    var left = 0

    var text: String {
        [
            added > 0 ? counted("brought_added", added) : nil,
            known > 0 ? counted("brought_known", known) : nil,
            refused > 0 ? counted("brought_refused", refused) : nil,
            failed.isEmpty ? nil : failed.joined(separator: "\n"),
            left > 0 ? counted("brought_left", left, with: left, DriveModel.mostFiles) : nil,
        ].compactMap(\.self).joined(separator: "\n")
    }
}

/// How far bringing in several files has come.
struct BringProgress: Equatable {
    var done: Int
    let total: Int
    var stopping = false
}

/// A file with more than one line in it: which of them to follow is the driver's to say.
struct TrackQuestion: Identifiable {
    let id = UUID()
    let bytes: Data
    let name: String
    let tracks: [Track]

    func name(of index: Int) -> String { tracks[index].name ?? L("tracks_unnamed", index + 1) }
}

/// A folder the driver picked, with the files in it. Folders inside it are not looked into.
struct PickedFolder: Identifiable, Equatable {
    let id = UUID()
    let place: URL
    let files: [URL]

    var name: String { place.lastPathComponent }
}

/// One line of a route file, as a route file of its own.
private struct LineFile: Sendable {
    let name: String?
    let bytes: Data
}

/// Keeping several routes at once: many files, or every line of one. None is opened, since which one to
/// drive was not said: all of them are in the list.
extension DriveModel {
    /// More files than this at once are not a choice of routes but a whole disk taken by mistake.
    nonisolated static let mostFiles = 200
    /// No list of files is read past this: far more than are ever brought in at once.
    private nonisolated static let mostListed = 5000

    /// Opens what the driver picked, or keeps it when it is several.
    func open(files: [URL]) async {
        if files.count == 1 { return await open(file: files[0]) }
        await bring(files)
    }

    /// Nothing for a folder that cannot be read. `place` stays open to this app until `bring` is done with it.
    nonisolated static func folder(at place: URL) async -> PickedFolder? {
        await Task.detached {
            let lent = place.startAccessingSecurityScopedResource()
            defer { if lent { place.stopAccessingSecurityScopedResource() } }
            let found = FileManager.default.enumerator(
                at: place, includingPropertiesForKeys: [.isRegularFileKey],
                options: [.skipsHiddenFiles, .skipsSubdirectoryDescendants])
            guard let found, (try? place.checkResourceIsReachable()) == true else { return nil }
            var files: [URL] = []
            while files.count < mostListed, let file = found.nextObject() as? URL {
                if (try? file.resourceValues(forKeys: [.isRegularFileKey]))?.isRegularFile == true {
                    files.append(file)
                }
            }
            return PickedFolder(
                place: place,
                files: files.sorted {
                    $0.lastPathComponent.localizedStandardCompare($1.lastPathComponent) == .orderedAscending
                })
        }.value
    }

    func bring(_ picked: PickedFolder, into folder: String?) async {
        let lent = picked.place.startAccessingSecurityScopedResource()
        defer { if lent { picked.place.stopAccessingSecurityScopedResource() } }
        await bring(picked.files, into: folder)
    }

    func bring(_ files: [URL], into folder: String? = nil) async {
        guard !files.isEmpty, !busy, !driving else { return }
        let taken = files.prefix(Self.mostFiles)
        let folder = folder.flatMap(routes.folderNamed)
        var told = RoutesBrought(left: files.count - taken.count)
        bringing = BringProgress(done: 0, total: taken.count)
        // One after another: together, large files would not fit in memory.
        for (index, file) in taken.enumerated() {
            if bringing?.stopping == true { break }
            bringing?.done = index
            await keep(file, in: folder, &told)
        }
        await endBringing(told)
    }

    /// The file under way is finished, and no other is begun. What came in stays.
    func stopBringing() { bringing?.stopping = true }

    private func endBringing(_ told: RoutesBrought) async {
        await refresh()
        bringing = nil
        // Stopped before the first one there is nothing to tell.
        if told != RoutesBrought() { brought = told }
    }

    private func keep(_ file: URL, in folder: String?, _ told: inout RoutesBrought) async {
        let name = file.deletingPathExtension().lastPathComponent
        let (lines, more) = (try? await Self.lines(of: Self.read(file))) ?? ([], false)
        let before = told.refused
        for line in lines { await keep(line, called: name, in: folder, &told) }
        // A file counts once, whatever is wrong in it.
        if lines.isEmpty || more || told.refused > before {
            told.refused = before + 1
            told.failed.append(file.lastPathComponent)
        }
    }

    private func keep(_ line: LineFile, called name: String, in folder: String?, _ told: inout RoutesBrought) async {
        let bytes = line.bytes
        do {
            let info = try await Task.detached { try routeInfo(bytes: bytes) }.value
            let (kept, isNew) = try await shelf.bring(
                bytes, name: [KeptRoute].cleanName(line.name ?? name) ?? L("unnamed_route"), info: info)
            told.added += 1
            if !isNew { told.known += 1 }
            if let folder { try await shelf.arrange { $0.put(kept.id, in: folder) } }
        } catch {
            told.refused += 1
        }
    }

    /// The lines of a file, and whether it holds `more` than are read.
    private nonisolated static func lines(of file: Data) async throws -> (lines: [LineFile], more: Bool) {
        try await Task.detached {
            let tracks = try routeTracks(bytes: file)
            guard tracks.isEmpty else {
                let lines = try tracks.enumerated().map { index, track in
                    LineFile(name: track.name, bytes: try routeOfTracks(bytes: file, index: UInt32(index)))
                }
                return (lines, (try? routeOfTracks(bytes: file, index: UInt32(tracks.count))) != nil)
            }
            // A route the app wrote and calculated is a line like any other once it is brought in.
            let bytes = broughtInRoute(bytes: file) ?? file
            return ([LineFile(name: try routeInfo(bytes: bytes).name, bytes: bytes)], false)
        }.value
    }

    // MARK: The lines of one file

    /// Follows one line of the file asked about, or all of them joined in order.
    func open(track index: Int?, of question: TrackQuestion) async {
        takingTrack = true
        defer { takingTrack = false }
        tracks = nil
        let asked = request
        let bytes = question.bytes
        let line = try? await Task.detached {
            try routeOfTracks(bytes: bytes, index: index.map(UInt32.init))
        }.value
        // The driver went on to something else.
        guard asked == request else { return }
        guard let line else {
            problem = L("error_bad_file")
            return
        }
        await open(bytes: line, name: index.map(question.name(of:)) ?? question.name)
    }

    /// Every line of the file, each under its own name.
    func openEach(of question: TrackQuestion) async {
        tracks = nil
        guard !busy, !driving else { return }
        var told = RoutesBrought()
        bringing = BringProgress(done: 0, total: question.tracks.count)
        let (lines, more) = (try? await Self.lines(of: question.bytes)) ?? ([], false)
        for (index, line) in lines.enumerated() {
            if bringing?.stopping == true { break }
            bringing?.done = index
            await keep(line, called: question.name(of: index), in: nil, &told)
        }
        if lines.isEmpty || more { told.refused += 1 }
        await endBringing(told)
    }
}
