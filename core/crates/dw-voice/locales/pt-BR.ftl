distance-meters = { $n } metros
distance-kilometers = { $n ->
    [one] { $n } quilômetro
   *[other] { $n } quilômetros
}
distance-kilometers-decimal = { $n } quilômetros
distance-feet = { $n } pés
distance-miles = { $n ->
    [one] { $n } milha
   *[other] { $n } milhas
}
distance-miles-decimal = { $whole ->
    [0] { $n } milha
   *[other] { $n } milhas
}

announce-ahead = em { $distance }, { $action }
announce-ahead-onto = em { $distance }, { $action } { $gender ->
        [feminine] na
        [masculine] no
       *[other] em
    } { $street }
announce-now = { $action }
announce-now-onto = { $action } { $gender ->
        [feminine] na
        [masculine] no
       *[other] em
    } { $street }
announce-then = { $said } e depois { $action }
announce-exit = { $said }, saída { $exit }
announce-toward = { $said } sentido { $toward }

action-continue = siga em frente
action-u-turn = faça o retorno
action-sharp-left = faça a curva fechada à esquerda
action-left = vire à esquerda
action-slight-left = vire levemente à esquerda
action-slight-right = vire levemente à direita
action-right = vire à direita
action-sharp-right = faça a curva fechada à direita
action-keep-left = mantenha-se à esquerda
action-keep-middle = mantenha-se no meio
action-keep-right = mantenha-se à direita
action-merge = entre na via
action-take-ramp = pegue o acesso
action-take-exit = pegue a saída
action-enter-roundabout = entre na rotatória
action-leave-roundabout = na rotatória, saia
action-roundabout = { $exit ->
    [1] na rotatória, pegue a primeira saída
    [2] na rotatória, pegue a segunda saída
    [3] na rotatória, pegue a terceira saída
    [4] na rotatória, pegue a quarta saída
   *[other] na rotatória, pegue a saída { $exit }
}
action-arrive = você chegará ao seu destino

status-arrived = você chegou ao seu destino
status-arrived-stop = você chegou à sua parada
status-off-route = você saiu da rota
status-guiding-back = você saiu da rota, vou guiar você de volta
status-recalculating = você saiu da rota, recalculando
status-back-on-route = você voltou para a rota
status-wrong-way = você está percorrendo a rota no sentido contrário
status-no-road-known = não há caminho conhecido até este lugar. Siga a direção e a distância na tela
status-moving-away = você está se afastando do lugar
status-take-break = você está dirigindo há bastante tempo. Considere fazer uma pausa
place-ahead = o lugar está a { $distance }, à frente
place-right = o lugar está a { $distance }, à sua direita
place-behind = o lugar está a { $distance }, atrás de você
place-left = o lugar está a { $distance }, à sua esquerda
camera-ahead = radar a { $distance }
status-danger-zone = zona de fiscalização de velocidade à frente
status-red-light = câmera de avanço de sinal à frente
status-camera-near = radar perto da rota
status-low-emission = zona de baixa emissão à frente
status-school-zone = zona escolar à frente
status-toll = pedágio à frente
status-kept-no-road = trecho sem estrada no mapa à frente
status-kept-wrong-way = contramão à frente
status-kept-not-cars = via não permitida para carros à frente
status-kept-banned-turn = conversão proibida à frente
status-kept-low-bridge = altura limitada à frente, confira se o veículo passa
status-kept-narrow = via estreita à frente, confira se o veículo passa
status-kept-weak = limite de peso à frente, confira o peso
status-kept-refused = um lugar que você evita está à frente
status-sun-glare = sol baixo à frente, pode ofuscar a visão
status-charge-short = a bateria pode não chegar ao fim da rota. Recarregue no caminho
status-average-zone = trecho de velocidade média
status-average-zone-end = fim do trecho de velocidade média
status-speed-bump = lombada à frente
status-hole = buraco à frente
status-level-crossing = passagem de nível à frente
status-unpaved = estrada de terra à frente
status-rough-paving = paralelepípedo à frente
status-flood-prone = trecho que alaga com chuva forte à frente
status-closed-road = via interditada à frente
average-zone-limit = trecho de velocidade média, limite { $limit }
stretch-length = { $said }, por { $distance }
toll-price = pedágio à frente, { $price }
# $n is the price already written, and $count its amount.
money-ars = { $n } { $count ->
    [1] peso
   *[other] pesos
}
money-aud = { $n } { $count ->
    [1] dólar
   *[other] dólares
}
money-brl = { $n } { $count ->
    [1] real
   *[other] reais
}
money-cad = { $n } { $count ->
    [1] dólar
   *[other] dólares
}
money-clp = { $n } { $count ->
    [1] peso
   *[other] pesos
}
money-cny = { $n } { $count ->
    [1] yuan
   *[other] yuans
}
money-cop = { $n } { $count ->
    [1] peso
   *[other] pesos
}
money-czk = { $n } { $count ->
    [1] coroa
   *[other] coroas
}
money-dkk = { $n } { $count ->
    [1] coroa
   *[other] coroas
}
money-eur = { $n } { $count ->
    [1] euro
   *[other] euros
}
money-gbp = { $n } { $count ->
    [1] libra
   *[other] libras
}
money-huf = { $n } { $count ->
    [1] florim
   *[other] florins
}
money-inr = { $n } { $count ->
    [1] rúpia
   *[other] rúpias
}
money-jpy = { $n } { $count ->
    [1] iene
   *[other] ienes
}
money-krw = { $n } { $count ->
    [1] won
   *[other] wons
}
money-mxn = { $n } { $count ->
    [1] peso
   *[other] pesos
}
money-nok = { $n } { $count ->
    [1] coroa
   *[other] coroas
}
money-pen = { $n } { $count ->
    [1] sol
   *[other] soles
}
money-pln = { $n } { $count ->
    [1] zloty
   *[other] zlotys
}
money-sek = { $n } { $count ->
    [1] coroa
   *[other] coroas
}
money-usd = { $n } { $count ->
    [1] dólar
   *[other] dólares
}
money-zar = { $n } { $count ->
    [1] rand
   *[other] rands
}

# Dangerous weather on the way. "-now" is said when the driver is in it already.
weather-heavy-rain = chuva forte daqui a cerca de { $distance }. Reduza a velocidade
weather-heavy-rain-now = chuva forte neste trecho. Reduza a velocidade
weather-storm = temporal daqui a cerca de { $distance }. Reduza a velocidade
weather-storm-now = temporal neste trecho. Reduza a velocidade
weather-ice = chuva congelante daqui a cerca de { $distance }. Pode haver gelo na pista, reduza a velocidade
weather-ice-now = chuva congelante neste trecho. Pode haver gelo na pista, reduza a velocidade
