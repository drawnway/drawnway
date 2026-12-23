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

action-continue = continúe recto
action-u-turn = haga un cambio de sentido
action-sharp-left = gire cerradamente a la izquierda
action-left = gire a la izquierda
action-slight-left = gire ligeramente a la izquierda
action-slight-right = gire ligeramente a la derecha
action-right = gire a la derecha
action-sharp-right = gire cerradamente a la derecha
action-keep-left = manténgase a la izquierda
action-keep-middle = manténgase en el centro
action-keep-right = manténgase a la derecha
action-merge = incorpórese a la vía
action-take-ramp = tome el acceso
action-take-exit = tome la salida
action-enter-roundabout = entre en la rotonda
action-leave-roundabout = en la rotonda, salga
action-roundabout = { $exit ->
    [1] en la rotonda, tome la primera salida
    [2] en la rotonda, tome la segunda salida
    [3] en la rotonda, tome la tercera salida
    [4] en la rotonda, tome la cuarta salida
   *[other] en la rotonda, tome la salida { $exit }
}
action-arrive = llegará a su destino

status-arrived = ha llegado a su destino
status-arrived-stop = ha llegado a su parada
status-off-route = ha salido de la ruta
status-guiding-back = ha salido de la ruta, le guío de vuelta
status-back-on-route = ha vuelto a la ruta
status-wrong-way = está recorriendo la ruta en sentido contrario
status-no-road-known = no se conoce un camino hasta este lugar. Siga la dirección y la distancia en la pantalla
status-moving-away = se está alejando del lugar
status-take-break = lleva mucho tiempo conduciendo. Considere hacer una pausa
place-ahead = el lugar está a { $distance }, al frente
place-right = el lugar está a { $distance }, a su derecha
place-behind = el lugar está a { $distance }, detrás de usted
place-left = el lugar está a { $distance }, a su izquierda
camera-ahead = radar a { $distance }
status-danger-zone = zona de control de velocidad más adelante
status-red-light = cámara de semáforo en rojo más adelante
status-average-zone = tramo de velocidad media
status-average-zone-end = fin del tramo de velocidad media
status-speed-bump = reductor de velocidad más adelante
status-level-crossing = paso a nivel más adelante
status-unpaved = camino sin asfaltar más adelante
status-rough-paving = empedrado más adelante
average-zone-limit = tramo de velocidad media, límite { $limit }
