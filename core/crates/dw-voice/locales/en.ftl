# Spoken prompts. Text here is read aloud by a speech engine, so write units in full.
# Every message must exist in every locale with the same variables.

distance-meters = { $n } meters
distance-kilometers = { $n ->
    [one] { $n } kilometer
   *[other] { $n } kilometers
}
# $n is already formatted with the decimal separator of the locale, such as "1.5".
distance-kilometers-decimal = { $n } kilometers
distance-feet = { $n } feet
distance-miles = { $n ->
    [one] { $n } mile
   *[other] { $n } miles
}
distance-miles-decimal = { $n } miles

announce-ahead = in { $distance }, { $action }
announce-ahead-onto = in { $distance }, { $action } onto { $street }
announce-now = { $action }
announce-now-onto = { $action } onto { $street }
announce-then = { $said }, then { $action }
announce-exit = { $said }, exit { $exit }
announce-toward = { $said } toward { $toward }

action-continue = continue straight
action-u-turn = make a U-turn
action-sharp-left = turn sharp left
action-left = turn left
action-slight-left = turn slightly left
action-slight-right = turn slightly right
action-right = turn right
action-sharp-right = turn sharp right
action-keep-left = keep left
action-keep-middle = keep to the middle
action-keep-right = keep right
action-merge = merge
action-take-ramp = take the ramp
action-take-exit = take the exit
action-enter-roundabout = enter the roundabout
action-leave-roundabout = at the roundabout, leave
action-roundabout = { $exit ->
    [1] at the roundabout, take the first exit
    [2] at the roundabout, take the second exit
    [3] at the roundabout, take the third exit
    [4] at the roundabout, take the fourth exit
   *[other] at the roundabout, take exit { $exit }
}
action-arrive = you will arrive at your destination

status-arrived = you have arrived at your destination
status-arrived-stop = you have arrived at your stop
status-off-route = you have left the route
status-guiding-back = you have left the route, guiding you back
status-recalculating = you have left the route, recalculating
status-back-on-route = you are back on the route
status-wrong-way = you are driving the route in the wrong direction
status-no-road-known = no road to this place is known. Follow the direction and the distance on the screen
status-moving-away = you are moving away from the place
status-take-break = you have been driving for a long time. Consider taking a break
place-ahead = the place is { $distance } ahead
place-right = the place is { $distance } away, to your right
place-behind = the place is { $distance } behind you
place-left = the place is { $distance } away, to your left
camera-ahead = speed camera in { $distance }
status-danger-zone = speed check zone ahead
status-red-light = red light camera ahead
status-camera-near = speed camera near the route
status-low-emission = low emission zone ahead
status-school-zone = school zone ahead
status-toll = toll ahead
status-kept-no-road = no road on the map ahead
status-kept-wrong-way = one way street against you ahead
status-kept-not-cars = road not for cars ahead
status-kept-banned-turn = turn not allowed ahead
status-kept-low-bridge = low bridge ahead, check that you fit
status-kept-narrow = narrow road ahead, check that you fit
status-kept-weak = weight limit ahead, check your weight
status-kept-refused = a place you avoid is ahead
status-sun-glare = low sun ahead, it may dazzle you
status-charge-short = the battery may not last to the end of the route. Charge on the way
status-average-zone = average speed zone
status-average-zone-end = end of the average speed zone
status-speed-bump = speed bump ahead
status-hole = hole ahead
status-level-crossing = level crossing ahead
status-unpaved = unpaved road ahead
status-rough-paving = rough paving ahead
status-flood-prone = stretch that floods in heavy rain ahead
status-closed-road = road closed ahead
average-zone-limit = average speed zone, limit { $limit }
stretch-length = { $said }, for { $distance }
toll-price = toll ahead, { $price }
# $n is the price already written, and $count its amount.
money-ars = { $n } { $count ->
    [one] peso
   *[other] pesos
}
money-aud = { $n } { $count ->
    [one] dollar
   *[other] dollars
}
money-brl = { $n } { $count ->
    [one] real
   *[other] reais
}
money-cad = { $n } { $count ->
    [one] dollar
   *[other] dollars
}
money-clp = { $n } { $count ->
    [one] peso
   *[other] pesos
}
money-cny = { $n } yuan
money-cop = { $n } { $count ->
    [one] peso
   *[other] pesos
}
money-czk = { $n } koruna
money-dkk = { $n } { $count ->
    [one] krone
   *[other] kroner
}
money-eur = { $n } { $count ->
    [one] euro
   *[other] euros
}
money-gbp = { $n } { $count ->
    [one] pound
   *[other] pounds
}
money-huf = { $n } forint
money-inr = { $n } { $count ->
    [one] rupee
   *[other] rupees
}
money-jpy = { $n } yen
money-krw = { $n } won
money-mxn = { $n } { $count ->
    [one] peso
   *[other] pesos
}
money-nok = { $n } { $count ->
    [one] krone
   *[other] kroner
}
money-pen = { $n } { $count ->
    [one] sol
   *[other] soles
}
money-pln = { $n } zloty
money-sek = { $n } { $count ->
    [one] krona
   *[other] kronor
}
money-usd = { $n } { $count ->
    [one] dollar
   *[other] dollars
}
money-zar = { $n } rand

# Dangerous weather on the way. "-now" is said when the driver is in it already.
weather-heavy-rain = heavy rain in about { $distance }. Slow down
weather-heavy-rain-now = heavy rain here. Slow down
weather-storm = thunderstorm in about { $distance }. Slow down
weather-storm-now = thunderstorm here. Slow down
weather-ice = freezing rain in about { $distance }. The road may be icy, slow down
weather-ice-now = freezing rain here. The road may be icy, slow down
