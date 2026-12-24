package app.drawnway

/** A command with nothing to fill in. */
internal enum class SpokenAction {
    Pause,
    Resume,
    Stop,
    Mute,
    Unmute,
    Fuel,
    Parking,
    Charging,
    Food,
    Menu,
    AvoidedPlaces,
    Search,
    Yes,
    No,
}

/**
 * The phrases a language has for each command. Fixed on purpose: what is not here is not
 * understood, and nothing is guessed while driving.
 */
internal class VoiceGrammar(
    /** Said before the name of a saved route. */
    use: List<String>,
    /** Said before the name of a street. */
    avoid: List<String>,
    /** May be said before a kind of place or a screen. */
    find: List<String>,
    /** Said around a command, and left out of it. */
    courtesy: List<String>,
    actions: Map<SpokenAction, List<String>>,
) {
    // The longest first: "avoid the street" is not "avoid" and a street called "the street".
    val use = use.map(::keysOf).sortedByDescending { it.size }
    val avoid = avoid.map(::keysOf).sortedByDescending { it.size }
    val find = find.map(::keysOf).sortedByDescending { it.size }
    val courtesy = courtesy.map(::keysOf)
    val actions = actions.flatMap { (action, phrases) -> phrases.map { keysOf(it) to action } }.toMap()
}

private fun keysOf(phrase: String) = spokenWords(phrase).map { it.key }

private val ENGLISH by lazy {
    VoiceGrammar(
        use =
            listOf(
                "use",
                "use route",
                "use the route",
                "use my route",
                "open",
                "open route",
                "open the route",
                "take route",
                "take the route",
            ),
        avoid = listOf("avoid", "avoid the", "never take", "never use", "don't take", "do not take", "stay off"),
        find = listOf("find", "find a", "find me a", "find the nearest", "look for", "look for a", "show", "show the", "open", "open the"),
        courtesy = listOf("drawnway", "please", "hey", "ok drawnway"),
        actions =
            mapOf(
                SpokenAction.Pause to listOf("pause", "pause trip", "pause the trip", "pause guidance"),
                SpokenAction.Resume to listOf("resume", "continue", "keep going", "resume the trip", "continue the trip"),
                SpokenAction.Stop to listOf("stop", "end trip", "end the trip", "stop the trip", "stop navigation", "end navigation"),
                SpokenAction.Mute to listOf("mute", "be quiet", "silence", "voice off", "turn off the voice"),
                SpokenAction.Unmute to listOf("unmute", "voice on", "turn on the voice", "speak again"),
                SpokenAction.Fuel to listOf("fuel", "gas", "gas station", "petrol", "petrol station"),
                SpokenAction.Parking to listOf("parking", "parking lot", "car park", "place to park"),
                SpokenAction.Charging to listOf("charger", "charging", "charging station"),
                SpokenAction.Food to listOf("food", "restaurant", "restaurants", "something to eat"),
                SpokenAction.Menu to listOf("menu", "settings"),
                SpokenAction.AvoidedPlaces to listOf("places to avoid", "streets to avoid", "avoided places", "avoided streets"),
                SpokenAction.Search to listOf("search", "where to"),
                SpokenAction.Yes to listOf("yes", "yeah", "yep", "ok", "okay", "sure", "confirm"),
                SpokenAction.No to listOf("no", "nope", "cancel", "never mind"),
            ),
    )
}

private val PORTUGUESE by lazy {
    VoiceGrammar(
        use =
            listOf("usar", "use", "usa", "abrir", "abra", "abre").flatMap { verb ->
                listOf(verb, "$verb rota", "$verb a rota", "$verb minha rota", "$verb a minha rota")
            },
        avoid =
            listOf("evitar", "evite", "evita", "bloquear", "bloqueie", "bloqueia").flatMap { listOf(it, "$it a", "$it o") } +
                listOf("não passar na", "não passar pela", "não passe na", "não passe pela", "nunca passar na", "nunca passar pela"),
        find =
            listOf(
                "achar",
                "ache",
                "acha",
                "encontrar",
                "encontre",
                "procurar",
                "procure",
                "procura",
                "buscar",
                "mostrar",
                "mostre",
                "mostra",
            ).flatMap { listOf(it, "$it um", "$it o", "$it os") } +
                listOf("abrir", "abrir o", "abrir os", "abra o", "abra os", "abre o", "abre os"),
        courtesy = listOf("drawnway", "por favor", "ei"),
        actions =
            mapOf(
                SpokenAction.Pause to listOf("pausar", "pausa", "pause", "pausar viagem", "pausar a viagem"),
                SpokenAction.Resume to listOf("continuar", "continue", "continua", "retomar", "continuar a viagem", "retomar a viagem"),
                SpokenAction.Stop to
                    listOf(
                        "parar",
                        "pare",
                        "encerrar",
                        "encerrar viagem",
                        "encerrar a viagem",
                        "parar a viagem",
                        "terminar a viagem",
                        "parar navegação",
                    ),
                SpokenAction.Mute to listOf("silenciar", "silêncio", "mudo", "sem som", "sem voz", "desligar a voz", "desliga a voz"),
                SpokenAction.Unmute to listOf("com som", "com voz", "ativar som", "ligar a voz", "liga a voz", "voltar a falar"),
                SpokenAction.Fuel to listOf("posto", "posto de gasolina", "posto de combustível", "combustível", "gasolina"),
                SpokenAction.Parking to listOf("estacionamento", "lugar para estacionar", "vaga"),
                SpokenAction.Charging to listOf("carregador", "ponto de recarga", "recarga"),
                SpokenAction.Food to listOf("restaurante", "restaurantes", "comida", "lugar para comer"),
                SpokenAction.Menu to listOf("menu", "configurações", "opções"),
                SpokenAction.AvoidedPlaces to listOf("lugares a evitar", "ruas a evitar", "ruas evitadas", "lugares evitados"),
                SpokenAction.Search to listOf("busca", "pesquisa", "para onde"),
                SpokenAction.Yes to listOf("sim", "isso", "ok", "pode", "confirmar", "confirma", "claro"),
                SpokenAction.No to listOf("não", "cancelar", "cancela", "deixa"),
            ),
    )
}

private val SPANISH by lazy {
    VoiceGrammar(
        use =
            listOf("usar", "usa", "abrir", "abre").flatMap { verb ->
                listOf(verb, "$verb ruta", "$verb la ruta", "$verb mi ruta")
            },
        avoid =
            listOf("evitar", "evita", "bloquear", "bloquea").flatMap { listOf(it, "$it la", "$it el") } +
                listOf("no pasar por", "no pasar por la", "no pases por", "no pases por la", "nunca pasar por", "nunca pasar por la"),
        find =
            listOf("buscar", "busca", "encontrar", "encuentra", "mostrar", "muestra", "abrir", "abre")
                .flatMap { listOf(it, "$it un", "$it una", "$it el", "$it la", "$it los") },
        courtesy = listOf("drawnway", "por favor", "oye"),
        actions =
            mapOf(
                SpokenAction.Pause to listOf("pausar", "pausa", "pausar viaje", "pausar el viaje"),
                SpokenAction.Resume to listOf("continuar", "continúa", "reanudar", "continuar el viaje", "reanudar el viaje"),
                SpokenAction.Stop to
                    listOf(
                        "parar",
                        "para",
                        "detener",
                        "terminar",
                        "terminar viaje",
                        "terminar el viaje",
                        "detener el viaje",
                        "detener navegación",
                    ),
                SpokenAction.Mute to listOf("silenciar", "silencio", "sin voz", "sin sonido", "apagar la voz", "apaga la voz"),
                SpokenAction.Unmute to listOf("con voz", "con sonido", "activar la voz", "activa la voz", "vuelve a hablar"),
                SpokenAction.Fuel to listOf("gasolinera", "estación de servicio", "gasolina", "combustible"),
                SpokenAction.Parking to listOf("aparcamiento", "estacionamiento", "parking", "lugar para aparcar", "lugar para estacionar"),
                SpokenAction.Charging to listOf("cargador", "punto de carga", "estación de carga"),
                SpokenAction.Food to listOf("restaurante", "restaurantes", "comida", "lugar para comer"),
                SpokenAction.Menu to listOf("menú", "ajustes", "opciones"),
                SpokenAction.AvoidedPlaces to listOf("lugares a evitar", "calles a evitar", "lugares evitados", "calles evitadas"),
                SpokenAction.Search to listOf("búsqueda", "a dónde", "adónde"),
                SpokenAction.Yes to listOf("sí", "vale", "ok", "claro", "confirmar", "confirma"),
                SpokenAction.No to listOf("no", "cancelar", "cancela", "déjalo"),
            ),
    )
}

private val CHINESE by lazy {
    VoiceGrammar(
        use = listOf("使用", "使用路线", "打开", "打开路线", "用路线", "走路线"),
        avoid = listOf("避开", "绕开", "不走", "不要走"),
        find = listOf("找", "找一个", "查找", "寻找", "搜索", "附近的", "打开", "显示"),
        courtesy = listOf("drawnway", "请", "你好"),
        actions =
            mapOf(
                SpokenAction.Pause to listOf("暂停", "暂停行程", "暂停导航"),
                SpokenAction.Resume to listOf("继续", "继续行程", "继续导航"),
                SpokenAction.Stop to listOf("停止", "结束", "结束行程", "停止导航", "结束导航"),
                SpokenAction.Mute to listOf("静音", "关闭语音", "关闭声音"),
                SpokenAction.Unmute to listOf("取消静音", "打开语音", "打开声音"),
                SpokenAction.Fuel to listOf("加油站", "加油"),
                SpokenAction.Parking to listOf("停车场", "停车位", "停车"),
                SpokenAction.Charging to listOf("充电站", "充电桩", "充电"),
                SpokenAction.Food to listOf("餐厅", "饭店", "吃饭"),
                SpokenAction.Menu to listOf("菜单", "设置"),
                SpokenAction.AvoidedPlaces to listOf("要避开的地点", "避开的地点", "避开的街道"),
                SpokenAction.Search to listOf("搜索", "去哪里"),
                SpokenAction.Yes to listOf("是", "是的", "好", "好的", "确定", "可以"),
                SpokenAction.No to listOf("不", "不是", "不要", "取消"),
            ),
    )
}

/** The phrases of a language of the app, by its two letters. */
internal fun voiceGrammar(language: String): VoiceGrammar =
    when (language) {
        "pt" -> PORTUGUESE
        "es" -> SPANISH
        "zh" -> CHINESE
        else -> ENGLISH
    }
