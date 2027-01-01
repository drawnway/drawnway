import DrawnwayCore
import Foundation

extension DriveModel {
    var commandSetting: CommandSetting {
        CommandSetting(
            routes: routes.map { NamedRoute(id: $0.id.uuidString, name: $0.name) }, driving: driving,
            hasRoute: route != nil, trip: trip)
    }

    /// Nobody looks at the screen while they drive.
    func say(answer: String) { if !settings.muted { voice.sample(answer, language: language) } }

    /// Lets the driver hear a voice before they drive with it.
    func sample(_ pack: RecordedVoice) {
        // A pack may hold the sentences of either unit.
        let sentences = coreLanguage(pack.manifest.language).map { language in
            [Units.metric, .imperial].compactMap { try? voiceSampleClips(language: language, units: $0) }
        }
        voice.sample(L("voice_sample"), language: language, recorded: pack.sample(of: sentences ?? []))
    }

    func studio() -> VoiceStudio {
        VoiceStudio(language: language, units: settings.units, folder: shelf.folder, microphone: PhoneRecorder())
    }

    func sampleVoice() { voice.sample(L("voice_sample"), language: language) }

    /// Takes a voice made or brought in: it is the one the driver wants to hear.
    func take(_ pack: RecordedVoice) {
        settings.voice = pack.id
        chooseVoice()
    }

    func delete(_ pack: RecordedVoice) {
        do {
            try packs.delete(pack.id)
            if settings.voice == pack.id { settings.voice = nil }
        } catch {
            problem = error.text
        }
    }

    /// Goes with a route the driver asked for by its name, and said yes to. In a trip it goes on with that one.
    func use(_ named: NamedRoute) async {
        guard let kept = routes.first(where: { $0.id.uuidString == named.id }) else {
            problem = L("command_no_route")
            return
        }
        // A simulation is followed by no real trip.
        let drove = driving && !simulated
        if driving {
            stop()
            closeArrival()
        }
        await open(kept)
        if drove, route?.kept?.id == kept.id { await go() }
    }
}
