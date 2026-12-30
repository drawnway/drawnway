distance-meters = { $n } metros
distance-kilometers = { $n ->
    [one] { $n } kilómetro
   *[other] { $n } kilómetros
}
distance-kilometers-decimal = { $n } kilómetros
distance-feet = { $n } pies
distance-miles = { $n ->
    [one] { $n } milla
   *[other] { $n } millas
}
distance-miles-decimal = { $n } millas

announce-ahead = en { $distance }, { $action }
announce-ahead-onto = en { $distance }, { $action } hacia { $street }
announce-now = { $action }
announce-now-onto = { $action } hacia { $street }
announce-then = { $said } y luego { $action }
announce-exit = { $said }, salida { $exit }
announce-toward = { $said } en dirección a { $toward }

action-continue = continúa recto
action-u-turn = haz un cambio de sentido
action-sharp-left = haz un giro cerrado a la izquierda
action-left = gira a la izquierda
action-slight-left = gira ligeramente a la izquierda
action-slight-right = gira ligeramente a la derecha
action-right = gira a la derecha
action-sharp-right = haz un giro cerrado a la derecha
action-keep-left = mantente a la izquierda
action-keep-middle = mantente en el centro
action-keep-right = mantente a la derecha
action-merge = incorpórate a la vía
action-take-ramp = toma el acceso
action-take-exit = toma la salida
action-enter-roundabout = entra en la rotonda
action-leave-roundabout = en la rotonda, sal
action-roundabout = { $exit ->
    [1] en la rotonda, toma la primera salida
    [2] en la rotonda, toma la segunda salida
    [3] en la rotonda, toma la tercera salida
    [4] en la rotonda, toma la cuarta salida
   *[other] en la rotonda, toma la salida { $exit }
}
action-arrive = llegarás a tu destino

status-arrived = has llegado a tu destino
status-arrived-stop = has llegado a tu parada
status-off-route = has salido de la ruta
status-guiding-back = has salido de la ruta, te guío de vuelta
status-recalculating = has salido de la ruta, recalculando
status-back-on-route = has vuelto a la ruta
status-wrong-way = estás recorriendo la ruta en sentido contrario
status-no-road-known = no se conoce un camino hasta este lugar. Sigue la dirección y la distancia en la pantalla
status-moving-away = te estás alejando del lugar
status-take-break = llevas mucho tiempo conduciendo. Considera hacer una pausa
place-ahead = el lugar está a { $distance }, al frente
place-right = el lugar está a { $distance }, a tu derecha
place-behind = el lugar está a { $distance }, detrás de ti
place-left = el lugar está a { $distance }, a tu izquierda
camera-ahead = radar a { $distance }
status-danger-zone = zona de control de velocidad más adelante
status-red-light = cámara de semáforo más adelante
status-camera-near = radar cerca de la ruta
status-low-emission = zona de bajas emisiones más adelante
status-school-zone = zona escolar más adelante
status-toll = peaje más adelante
status-kept-no-road = tramo sin carretera en el mapa más adelante
status-kept-wrong-way = sentido contrario más adelante
status-kept-not-cars = vía no apta para coches más adelante
status-kept-banned-turn = giro prohibido más adelante
status-kept-low-bridge = altura limitada más adelante, comprueba que cabes
status-kept-narrow = vía estrecha más adelante, comprueba que cabes
status-kept-weak = límite de peso más adelante, comprueba tu peso
status-kept-refused = un lugar que evitas está más adelante
status-sun-glare = sol bajo de frente, puede deslumbrar
status-charge-short = puede que la batería no llegue al final de la ruta. Carga por el camino
status-average-zone = tramo de velocidad media
status-average-zone-end = fin del tramo de velocidad media
status-speed-bump = reductor de velocidad más adelante
status-hole = bache más adelante
status-level-crossing = paso a nivel más adelante
status-unpaved = camino sin asfaltar más adelante
status-rough-paving = empedrado más adelante
status-flood-prone = tramo que se inunda con lluvia fuerte más adelante
status-closed-road = vía cortada más adelante
average-zone-limit = tramo de velocidad media, límite { $limit }
stretch-length = { $said }, durante { $distance }
toll-price = peaje más adelante, { $price }
# $n is the price already written, and $count its amount.
money-ars = { $n } { $count ->
    [one] peso
   *[other] pesos
}
money-aud = { $n } { $count ->
    [one] dólar
   *[other] dólares
}
money-brl = { $n } { $count ->
    [one] real
   *[other] reales
}
money-cad = { $n } { $count ->
    [one] dólar
   *[other] dólares
}
money-clp = { $n } { $count ->
    [one] peso
   *[other] pesos
}
money-cny = { $n } { $count ->
    [one] yuan
   *[other] yuanes
}
money-cop = { $n } { $count ->
    [one] peso
   *[other] pesos
}
money-czk = { $n } { $count ->
    [one] corona
   *[other] coronas
}
money-dkk = { $n } { $count ->
    [one] corona
   *[other] coronas
}
money-eur = { $n } { $count ->
    [one] euro
   *[other] euros
}
money-gbp = { $n } { $count ->
    [one] libra
   *[other] libras
}
money-huf = { $n } { $count ->
    [one] florín
   *[other] florines
}
money-inr = { $n } { $count ->
    [one] rupia
   *[other] rupias
}
money-jpy = { $n } { $count ->
    [one] yen
   *[other] yenes
}
money-krw = { $n } { $count ->
    [one] won
   *[other] wones
}
money-mxn = { $n } { $count ->
    [one] peso
   *[other] pesos
}
money-nok = { $n } { $count ->
    [one] corona
   *[other] coronas
}
money-pen = { $n } { $count ->
    [one] sol
   *[other] soles
}
money-pln = { $n } { $count ->
    [one] esloti
   *[other] eslotis
}
money-sek = { $n } { $count ->
    [one] corona
   *[other] coronas
}
money-usd = { $n } { $count ->
    [one] dólar
   *[other] dólares
}
money-zar = { $n } { $count ->
    [one] rand
   *[other] rands
}

# Dangerous weather on the way. "-now" is said when the driver is in it already.
weather-heavy-rain = lluvia fuerte en aproximadamente { $distance }. Reduce la velocidad
weather-heavy-rain-now = lluvia fuerte en este tramo. Reduce la velocidad
weather-storm = tormenta eléctrica en aproximadamente { $distance }. Reduce la velocidad
weather-storm-now = tormenta eléctrica en este tramo. Reduce la velocidad
weather-ice = lluvia helada en aproximadamente { $distance }. Puede haber hielo en la calzada, reduce la velocidad
weather-ice-now = lluvia helada en este tramo. Puede haber hielo en la calzada, reduce la velocidad
