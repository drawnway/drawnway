package app.drawnway

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VoiceCommandTest {
    private fun route(
        id: String,
        name: String?,
    ) = SavedRoute(id, name, lengthMeters = 1_000.0, turns = 0, addedAtMillis = 0)

    private val home = route("a", "Casa")
    private val work = route("b", "São João, trabalho")
    private val saved = listOf(home, work, route("c", null))

    private fun hear(
        language: String,
        text: String,
    ) = heardCommand(text, voiceGrammar(language), saved)

    /** One sentence for each command that takes nothing, in the order of the languages below. */
    private val sentences =
        mapOf(
            SpokenAction.Pause to listOf("Pause the trip", "Pausar a viagem", "Pausar el viaje", "暂停导航"),
            SpokenAction.Resume to listOf("Continue", "Continuar", "Continúa", "继续"),
            SpokenAction.Stop to listOf("Stop navigation, please.", "Encerrar a viagem", "Terminar el viaje", "请结束行程"),
            SpokenAction.Mute to listOf("Mute", "Desligar a voz", "Apagar la voz", "静音"),
            SpokenAction.Unmute to listOf("Turn on the voice", "Ligar a voz", "Activar la voz", "取消静音"),
            SpokenAction.Fuel to listOf("Find a gas station", "Achar um posto", "Buscar una gasolinera", "找加油站"),
            SpokenAction.Parking to listOf("Find parking", "Procurar estacionamento", "Buscar aparcamiento", "找停车场"),
            SpokenAction.Charging to listOf("Find a charger", "Achar um carregador", "Buscar un cargador", "找充电站"),
            SpokenAction.Food to listOf("Find a restaurant", "Achar restaurante", "Buscar un restaurante", "找餐厅"),
            SpokenAction.Menu to listOf("Open the menu", "Abrir o menu", "Abrir el menú", "打开菜单"),
            SpokenAction.AvoidedPlaces to listOf("Open places to avoid", "Abrir lugares a evitar", "Abrir lugares a evitar", "打开避开的地点"),
            SpokenAction.Search to listOf("Where to?", "Para onde?", "¿A dónde?", "去哪里"),
            SpokenAction.Yes to listOf("Yes", "Sim", "Sí", "好的"),
            SpokenAction.No to listOf("No", "Não", "No", "取消"),
        )
    private val languages = listOf("en", "pt", "es", "zh")

    @Test
    fun eachCommandIsUnderstoodInTheFourLanguages() {
        assertEquals(SpokenAction.entries.toSet(), sentences.keys)
        for ((action, said) in sentences) {
            languages.zip(said).forEach { (language, text) ->
                assertEquals("$language: $text", VoiceCommand.Plain(action), hear(language, text))
            }
        }
    }

    @Test
    fun aSavedRouteIsFoundByItsNameInTheFourLanguages() {
        val asked = listOf("use route Casa", "usar a rota casa", "abre la ruta Casa", "使用路线 Casa")
        languages.zip(asked).forEach { (language, text) ->
            assertEquals(text, VoiceCommand.UseRoute(listOf(home)), hear(language, text))
        }
    }

    @Test
    fun aStreetKeepsTheSpellingItWasHeardWith() {
        assertEquals(VoiceCommand.AvoidStreet("Main Street"), hear("en", "Avoid Main Street, please"))
        assertEquals(VoiceCommand.AvoidStreet("Rua São João"), hear("pt", "Drawnway, evitar a Rua São João"))
        assertEquals(VoiceCommand.AvoidStreet("Calle Mayor"), hear("es", "Evita la Calle Mayor"))
        assertEquals(VoiceCommand.AvoidStreet("人民路"), hear("zh", "避开人民路"))
    }

    @Test
    fun aPartOfANameOrASlipStillFindsTheRoute() {
        assertEquals(listOf(work), saved.called("sao joao"))
        assertEquals(listOf(work), saved.called("trabalio"))
        assertEquals(emptyList<SavedRoute>(), saved.called("praia"))
    }

    @Test
    fun aRouteNamedJustSoIsNotMistakenForOneThatHoldsTheName() {
        val both = saved + route("d", "Casa da praia")

        assertEquals(listOf(home), both.called("casa"))
    }

    @Test
    fun whatIsNotACommandIsNotUnderstoodAndDoesNothing() {
        for (text in listOf("", "bom dia", "usar", "evitar", "achar sim", "posto velho")) assertNull(text, hear("pt", text))

        assertEquals(CommandAnswer.Refuse(CommandRefusal.NotUnderstood), answerTo(null, Phase.Driving, hasRoute = true))
    }

    @Test
    fun whatChangesATripWaitsForAYes() {
        val stop = VoiceCommand.Plain(SpokenAction.Stop)
        val use = VoiceCommand.UseRoute(listOf(home))

        assertEquals(CommandAnswer.Ask(stop), answerTo(stop, Phase.Driving, hasRoute = true))
        assertEquals(CommandAnswer.Ask(use), answerTo(use, Phase.Driving, hasRoute = true))
        assertEquals(CommandAnswer.Ask(use), answerTo(use, Phase.Idle, hasRoute = false))
    }

    @Test
    fun twoRoutesByOneNameAreOfferedAndNoneIsRefused() {
        assertEquals(
            CommandAnswer.Which(listOf(home, work)),
            answerTo(VoiceCommand.UseRoute(listOf(home, work)), Phase.Idle, hasRoute = false),
        )
        assertEquals(
            CommandAnswer.Refuse(CommandRefusal.NoSuchRoute),
            answerTo(VoiceCommand.UseRoute(emptyList()), Phase.Idle, hasRoute = false),
        )
    }

    @Test
    fun aCommandThatDoesNotFitTheMomentSaysWhy() {
        val refused = { action: SpokenAction, phase: Phase ->
            (answerTo(VoiceCommand.Plain(action), phase, hasRoute = false) as? CommandAnswer.Refuse)?.why
        }

        assertEquals(CommandRefusal.OnlyOnTrip, refused(SpokenAction.Pause, Phase.Idle))
        assertEquals(CommandRefusal.OnlyOnTrip, refused(SpokenAction.Stop, Phase.Ready))
        assertEquals(CommandRefusal.OnlyOffTrip, refused(SpokenAction.Search, Phase.Driving))
        assertEquals(CommandRefusal.NeedsRoute, refused(SpokenAction.Fuel, Phase.Idle))
        assertNull(refused(SpokenAction.Mute, Phase.Idle))
        assertEquals(
            CommandAnswer.Refuse(CommandRefusal.OnlyOffTrip),
            answerTo(VoiceCommand.AvoidStreet("Main Street"), Phase.Driving, hasRoute = true),
        )
    }
}
