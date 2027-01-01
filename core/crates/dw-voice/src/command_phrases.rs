//! The phrases each language has for a command. Fixed on purpose: what is not here is not
//! understood, and nothing is guessed while driving.

use crate::Locale;
use crate::command::SpokenAction;

/// How a command that takes a name may begin: each verb alone and with each ending, and the others.
pub(crate) struct Openings {
    verbs: &'static [&'static str],
    endings: &'static [&'static str],
    others: &'static [&'static str],
}

impl Openings {
    pub(crate) fn phrases(&self) -> impl Iterator<Item = String> {
        let whole = self
            .verbs
            .iter()
            .chain(self.others)
            .map(|it| (*it).to_owned());
        let joined = self.verbs.iter().flat_map(|verb| {
            self.endings
                .iter()
                .map(move |ending| format!("{verb} {ending}"))
        });
        whole.chain(joined)
    }
}

pub(crate) struct Grammar {
    /// Said before the name of a saved route.
    pub use_route: Openings,
    /// Said before the name of a street.
    pub avoid: Openings,
    /// May be said before a kind of place or a screen.
    pub find: Openings,
    /// Said around a command, and left out of it.
    pub courtesy: &'static [&'static str],
    pub actions: &'static [(SpokenAction, &'static [&'static str])],
}

pub(crate) const fn grammar(locale: Locale) -> &'static Grammar {
    match locale {
        Locale::En => &ENGLISH,
        Locale::PtBr => &PORTUGUESE,
        Locale::Es => &SPANISH,
        Locale::ZhCn => &CHINESE,
    }
}

const ENGLISH: Grammar = Grammar {
    use_route: Openings {
        verbs: &[
            "use",
            "use route",
            "use the route",
            "use my route",
            "open",
            "open route",
            "open the route",
            "take route",
            "take the route",
        ],
        endings: &[],
        others: &[],
    },
    avoid: Openings {
        verbs: &[
            "avoid",
            "avoid the",
            "never take",
            "never use",
            "don't take",
            "do not take",
            "stay off",
        ],
        endings: &[],
        others: &[],
    },
    find: Openings {
        verbs: &[
            "find",
            "find a",
            "find me a",
            "find the nearest",
            "look for",
            "look for a",
            "show",
            "show the",
            "open",
            "open the",
        ],
        endings: &[],
        others: &[],
    },
    courtesy: &["drawnway", "please", "hey", "ok drawnway"],
    actions: &[
        (
            SpokenAction::Pause,
            &["pause", "pause trip", "pause the trip", "pause guidance"],
        ),
        (
            SpokenAction::Resume,
            &[
                "resume",
                "continue",
                "keep going",
                "resume the trip",
                "continue the trip",
            ],
        ),
        (
            SpokenAction::Stop,
            &[
                "stop",
                "end trip",
                "end the trip",
                "stop the trip",
                "stop navigation",
                "end navigation",
            ],
        ),
        (
            SpokenAction::Mute,
            &[
                "mute",
                "be quiet",
                "silence",
                "voice off",
                "turn off the voice",
            ],
        ),
        (
            SpokenAction::Unmute,
            &["unmute", "voice on", "turn on the voice", "speak again"],
        ),
        (
            SpokenAction::Fuel,
            &["fuel", "gas", "gas station", "petrol", "petrol station"],
        ),
        (
            SpokenAction::Parking,
            &["parking", "parking lot", "car park", "place to park"],
        ),
        (
            SpokenAction::Charging,
            &["charger", "charging", "charging station"],
        ),
        (
            SpokenAction::Food,
            &["food", "restaurant", "restaurants", "something to eat"],
        ),
        (SpokenAction::Menu, &["menu", "settings"]),
        (
            SpokenAction::AvoidedPlaces,
            &[
                "places to avoid",
                "streets to avoid",
                "avoided places",
                "avoided streets",
            ],
        ),
        (SpokenAction::Search, &["search", "where to"]),
        (
            SpokenAction::Yes,
            &["yes", "yeah", "yep", "ok", "okay", "sure", "confirm"],
        ),
        (SpokenAction::No, &["no", "nope", "cancel", "never mind"]),
    ],
};

const PORTUGUESE: Grammar = Grammar {
    use_route: Openings {
        verbs: &["usar", "use", "usa", "abrir", "abra", "abre"],
        endings: &["rota", "a rota", "minha rota", "a minha rota"],
        others: &[],
    },
    avoid: Openings {
        verbs: &[
            "evitar", "evite", "evita", "bloquear", "bloqueie", "bloqueia",
        ],
        endings: &["a", "o"],
        others: &[
            "não passar na",
            "não passar pela",
            "não passe na",
            "não passe pela",
            "nunca passar na",
            "nunca passar pela",
        ],
    },
    find: Openings {
        verbs: &[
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
        ],
        endings: &["um", "o", "os"],
        others: &[
            "abrir", "abrir o", "abrir os", "abra o", "abra os", "abre o", "abre os",
        ],
    },
    courtesy: &["drawnway", "por favor", "ei"],
    actions: &[
        (
            SpokenAction::Pause,
            &[
                "pausar",
                "pausa",
                "pause",
                "pausar viagem",
                "pausar a viagem",
            ],
        ),
        (
            SpokenAction::Resume,
            &[
                "continuar",
                "continue",
                "continua",
                "retomar",
                "continuar a viagem",
                "retomar a viagem",
            ],
        ),
        (
            SpokenAction::Stop,
            &[
                "parar",
                "pare",
                "encerrar",
                "encerrar viagem",
                "encerrar a viagem",
                "parar a viagem",
                "terminar a viagem",
                "parar navegação",
            ],
        ),
        (
            SpokenAction::Mute,
            &[
                "silenciar",
                "silêncio",
                "mudo",
                "sem som",
                "sem voz",
                "desligar a voz",
                "desliga a voz",
            ],
        ),
        (
            SpokenAction::Unmute,
            &[
                "com som",
                "com voz",
                "ativar som",
                "ligar a voz",
                "liga a voz",
                "voltar a falar",
            ],
        ),
        (
            SpokenAction::Fuel,
            &[
                "posto",
                "posto de gasolina",
                "posto de combustível",
                "combustível",
                "gasolina",
            ],
        ),
        (
            SpokenAction::Parking,
            &["estacionamento", "lugar para estacionar", "vaga"],
        ),
        (
            SpokenAction::Charging,
            &["carregador", "ponto de recarga", "recarga"],
        ),
        (
            SpokenAction::Food,
            &["restaurante", "restaurantes", "comida", "lugar para comer"],
        ),
        (SpokenAction::Menu, &["menu", "configurações", "opções"]),
        (
            SpokenAction::AvoidedPlaces,
            &[
                "lugares a evitar",
                "ruas a evitar",
                "ruas evitadas",
                "lugares evitados",
            ],
        ),
        (SpokenAction::Search, &["busca", "pesquisa", "para onde"]),
        (
            SpokenAction::Yes,
            &[
                "sim",
                "isso",
                "ok",
                "pode",
                "confirmar",
                "confirma",
                "claro",
            ],
        ),
        (SpokenAction::No, &["não", "cancelar", "cancela", "deixa"]),
    ],
};

const SPANISH: Grammar = Grammar {
    use_route: Openings {
        verbs: &["usar", "usa", "abrir", "abre"],
        endings: &["ruta", "la ruta", "mi ruta"],
        others: &[],
    },
    avoid: Openings {
        verbs: &["evitar", "evita", "bloquear", "bloquea"],
        endings: &["la", "el"],
        others: &[
            "no pasar por",
            "no pasar por la",
            "no pases por",
            "no pases por la",
            "nunca pasar por",
            "nunca pasar por la",
        ],
    },
    find: Openings {
        verbs: &[
            "buscar",
            "busca",
            "encontrar",
            "encuentra",
            "mostrar",
            "muestra",
            "abrir",
            "abre",
        ],
        endings: &["un", "una", "el", "la", "los"],
        others: &[],
    },
    courtesy: &["drawnway", "por favor", "oye"],
    actions: &[
        (
            SpokenAction::Pause,
            &["pausar", "pausa", "pausar viaje", "pausar el viaje"],
        ),
        (
            SpokenAction::Resume,
            &[
                "continuar",
                "continúa",
                "reanudar",
                "continuar el viaje",
                "reanudar el viaje",
            ],
        ),
        (
            SpokenAction::Stop,
            &[
                "parar",
                "para",
                "detener",
                "terminar",
                "terminar viaje",
                "terminar el viaje",
                "detener el viaje",
                "detener navegación",
            ],
        ),
        (
            SpokenAction::Mute,
            &[
                "silenciar",
                "silencio",
                "sin voz",
                "sin sonido",
                "apagar la voz",
                "apaga la voz",
            ],
        ),
        (
            SpokenAction::Unmute,
            &[
                "con voz",
                "con sonido",
                "activar la voz",
                "activa la voz",
                "vuelve a hablar",
            ],
        ),
        (
            SpokenAction::Fuel,
            &[
                "gasolinera",
                "estación de servicio",
                "gasolina",
                "combustible",
            ],
        ),
        (
            SpokenAction::Parking,
            &[
                "aparcamiento",
                "estacionamiento",
                "parking",
                "lugar para aparcar",
                "lugar para estacionar",
            ],
        ),
        (
            SpokenAction::Charging,
            &["cargador", "punto de carga", "estación de carga"],
        ),
        (
            SpokenAction::Food,
            &["restaurante", "restaurantes", "comida", "lugar para comer"],
        ),
        (SpokenAction::Menu, &["menú", "ajustes", "opciones"]),
        (
            SpokenAction::AvoidedPlaces,
            &[
                "lugares a evitar",
                "calles a evitar",
                "lugares evitados",
                "calles evitadas",
            ],
        ),
        (SpokenAction::Search, &["búsqueda", "a dónde", "adónde"]),
        (
            SpokenAction::Yes,
            &["sí", "vale", "ok", "claro", "confirmar", "confirma"],
        ),
        (SpokenAction::No, &["no", "cancelar", "cancela", "déjalo"]),
    ],
};

const CHINESE: Grammar = Grammar {
    use_route: Openings {
        verbs: &["使用", "使用路线", "打开", "打开路线", "用路线", "走路线"],
        endings: &[],
        others: &[],
    },
    avoid: Openings {
        verbs: &["避开", "绕开", "不走", "不要走"],
        endings: &[],
        others: &[],
    },
    find: Openings {
        verbs: &[
            "找",
            "找一个",
            "查找",
            "寻找",
            "搜索",
            "附近的",
            "打开",
            "显示",
        ],
        endings: &[],
        others: &[],
    },
    courtesy: &["drawnway", "请", "你好"],
    actions: &[
        (SpokenAction::Pause, &["暂停", "暂停行程", "暂停导航"]),
        (SpokenAction::Resume, &["继续", "继续行程", "继续导航"]),
        (
            SpokenAction::Stop,
            &["停止", "结束", "结束行程", "停止导航", "结束导航"],
        ),
        (SpokenAction::Mute, &["静音", "关闭语音", "关闭声音"]),
        (SpokenAction::Unmute, &["取消静音", "打开语音", "打开声音"]),
        (SpokenAction::Fuel, &["加油站", "加油"]),
        (SpokenAction::Parking, &["停车场", "停车位", "停车"]),
        (SpokenAction::Charging, &["充电站", "充电桩", "充电"]),
        (SpokenAction::Food, &["餐厅", "饭店", "吃饭"]),
        (SpokenAction::Menu, &["菜单", "设置"]),
        (
            SpokenAction::AvoidedPlaces,
            &["要避开的地点", "避开的地点", "避开的街道"],
        ),
        (SpokenAction::Search, &["搜索", "去哪里"]),
        (
            SpokenAction::Yes,
            &["是", "是的", "好", "好的", "确定", "可以"],
        ),
        (SpokenAction::No, &["不", "不是", "不要", "取消"]),
    ],
};
