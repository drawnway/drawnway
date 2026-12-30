# Voice packs

A voice pack is a set of recorded clips. Drawnway joins them into the sentences it speaks,
in place of the speech engine of the device. A pack holds data only, never code.

A sentence is said with clips only when the pack has every clip of it. If one is missing, or
the sentence needs a number with no clip, the speech engine says the whole sentence. No clip
holds a name: the names of streets and of exit signs are left out of what a pack says. One
sentence never mixes two voices. Only `announce-then-between` may be missing: the two
instructions are then said one after the other. When the second instruction is missing and no
speech engine works, the first one is still said.

## The archive

A ZIP file with its files at the top, no folders:

- `voice.json`, the manifest
- one audio file per clip, named `<clip id>.ogg` or `<clip id>.wav`

```sh
cd my-voice && zip ../my-voice.zip voice.json *.ogg
```

## The manifest

```json
{
  "format": 1,
  "name": "Calm voice",
  "language": "pt-BR",
  "author": "Your name",
  "license": "CC-BY-4.0",
  "url": "https://example.org"
}
```

| Field | Rule |
|---|---|
| `format` | The number 1 |
| `name`, `author`, `license` | Text, 1 to 60 characters |
| `language` | BCP 47 tag of `en`, `pt`, `es` or `zh`, such as `pt-BR` |
| `url` | Optional, up to 200 characters. Kept as text, never opened |

The file is UTF-8, at most 8 KB, one object with no nested objects or lists. The values are
shown as plain text.

## Audio

- OGG Vorbis (not Opus), or WAV with PCM 16 bit mono samples and a plain 44 byte header
- Mono. 44100 Hz or 22050 Hz are good choices
- One phrase per file, with little silence before and after
- The same voice, distance from the microphone and loudness in every clip
- A sentence that takes longer than about 10 seconds plus a quarter second per letter is cut

## Limits

| What | Limit |
|---|---|
| Archive | 30 MB |
| Entries | 500 |
| One file, unpacked | 2 MB |
| All files, unpacked | 60 MB |
| File name | `voice.json`, or `a-z`, `0-9` and `-` (up to 64) with `.ogg` or `.wav` |

An archive with any other name in it (a folder, `..`, `__MACOSX`, a hidden file) is refused.
One clip may not come in two formats. Files named after no clip below, and files whose audio
header does not match, are left out.

## Licence

Record a voice yourself, or use one you have the right to share. Do not copy the voice or the
clips of another product, or of a person who did not agree. Say the licence in the manifest.
Whoever imports a pack is told that Drawnway neither made nor checked it.

## Testing a pack

1. Zip it and copy it to the phone.
2. In Settings, Voice, choose "Import a voice".
3. Press the play button of the pack. It says a turn 300 meters ahead, or a few clips when
   the pack cannot say that.
4. Choose the pack and replay a route with no street names, such as a GPX track.

The app can also make a pack: Settings, Voice, "Record my voice". Its Export button writes an
archive in this format.

## Offering a pack to the project

Open a pull request that adds the archive to a `voice-packs` folder at the top of the
repository. Before that, run the check the pull request runs. It needs Python and `ffmpeg`:

```sh
python3 -I core/tools/check_voice_pack.py my-voice.zip
```

It refuses a pack with a wrong manifest, without all the sentence clips and one whole set of
distances, too loud or too quiet, or with a clip more than 6 dB away from the others.

## Clips

The clips and what to say in each. A pack needs the sentence clips of its language and the
distances of the units its users drive in. A pack with both serves everyone. The same clip id
may hold different words in different languages, as word order differs.

### English (`en`)

121 clips in metric, 126 in imperial, 169 with both.

#### Sentences

| Clip | Say |
|---|---|
| `status-arrived` | You have arrived at your destination |
| `status-arrived-stop` | You have arrived at your stop |
| `status-off-route` | You have left the route |
| `status-guiding-back` | You have left the route, guiding you back |
| `status-recalculating` | You have left the route, recalculating |
| `status-back-on-route` | You are back on the route |
| `status-wrong-way` | You are driving the route in the wrong direction |
| `status-no-road-known` | No road to this place is known. Follow the direction and the distance on the screen |
| `status-moving-away` | You are moving away from the place |
| `status-take-break` | You have been driving for a long time. Consider taking a break |
| `status-danger-zone` | Speed check zone ahead |
| `status-red-light` | Red light camera ahead |
| `status-average-zone` | Average speed zone |
| `status-average-zone-end` | End of the average speed zone |
| `status-speed-bump` | Speed bump ahead |
| `status-hole` | Hole ahead |
| `status-level-crossing` | Level crossing ahead |
| `status-unpaved` | Unpaved road ahead |
| `status-rough-paving` | Rough paving ahead |
| `status-flood-prone` | Stretch that floods in heavy rain ahead |
| `status-closed-road` | Road closed ahead |
| `status-camera-near` | Speed camera near the route |
| `status-low-emission` | Low emission zone ahead |
| `status-school-zone` | School zone ahead |
| `status-toll` | Toll ahead |
| `status-kept-no-road` | No road on the map ahead |
| `status-kept-wrong-way` | One way street against you ahead |
| `status-kept-not-cars` | Road not for cars ahead |
| `status-kept-banned-turn` | Turn not allowed ahead |
| `status-kept-low-bridge` | Low bridge ahead, check that you fit |
| `status-kept-narrow` | Narrow road ahead, check that you fit |
| `status-kept-weak` | Weight limit ahead, check your weight |
| `status-kept-refused` | A place you avoid is ahead |
| `status-charge-short` | The battery may not last to the end of the route. Charge on the way |
| `status-sun-glare` | Low sun ahead, it may dazzle you |
| `weather-heavy-rain-now` | Heavy rain here. Slow down |
| `weather-storm-now` | Thunderstorm here. Slow down |
| `weather-ice-now` | Freezing rain here. The road may be icy, slow down |
| `action-continue` | Continue straight |
| `action-u-turn` | Make a U-turn |
| `action-sharp-left` | Turn sharp left |
| `action-left` | Turn left |
| `action-slight-left` | Turn slightly left |
| `action-slight-right` | Turn slightly right |
| `action-right` | Turn right |
| `action-sharp-right` | Turn sharp right |
| `action-keep-left` | Keep left |
| `action-keep-middle` | Keep to the middle |
| `action-keep-right` | Keep right |
| `action-merge` | Merge |
| `action-take-ramp` | Take the ramp |
| `action-take-exit` | Take the exit |
| `action-enter-roundabout` | Enter the roundabout |
| `action-arrive` | You will arrive at your destination |
| `action-roundabout-1` | at the roundabout, take the first exit |
| `action-roundabout-2` | at the roundabout, take the second exit |
| `action-roundabout-3` | at the roundabout, take the third exit |
| `action-roundabout-4` | at the roundabout, take the fourth exit |
| `action-roundabout-5` | at the roundabout, take exit 5 |
| `action-roundabout-6` | at the roundabout, take exit 6 |
| `action-roundabout-7` | at the roundabout, take exit 7 |
| `action-roundabout-8` | at the roundabout, take exit 8 |
| `announce-ahead-before` | in |
| `announce-then-between` | then |
| `camera-ahead-before` | speed camera in |
| `place-ahead-before` | the place is |
| `place-ahead-after` | ahead |
| `place-right-before` | the place is |
| `place-right-after` | away, to your right |
| `place-behind-before` | the place is |
| `place-behind-after` | behind you |
| `place-left-before` | the place is |
| `place-left-after` | away, to your left |
| `weather-heavy-rain-before` | heavy rain in about |
| `weather-heavy-rain-after` | Slow down |
| `weather-storm-before` | thunderstorm in about |
| `weather-storm-after` | Slow down |
| `weather-ice-before` | freezing rain in about |
| `weather-ice-after` | The road may be icy, slow down |

#### Metric distances

| Clip | Say |
|---|---|
| `meters-10` | 10 meters |
| `meters-20` | 20 meters |
| `meters-30` | 30 meters |
| `meters-40` | 40 meters |
| `meters-50` | 50 meters |
| `meters-60` | 60 meters |
| `meters-70` | 70 meters |
| `meters-80` | 80 meters |
| `meters-90` | 90 meters |
| `meters-100` | 100 meters |
| `meters-150` | 150 meters |
| `meters-200` | 200 meters |
| `meters-250` | 250 meters |
| `meters-300` | 300 meters |
| `meters-350` | 350 meters |
| `meters-400` | 400 meters |
| `meters-450` | 450 meters |
| `meters-500` | 500 meters |
| `meters-550` | 550 meters |
| `meters-600` | 600 meters |
| `meters-650` | 650 meters |
| `meters-700` | 700 meters |
| `meters-750` | 750 meters |
| `meters-800` | 800 meters |
| `meters-850` | 850 meters |
| `meters-900` | 900 meters |
| `meters-950` | 950 meters |
| `kilometers-1` | 1 kilometer |
| `kilometers-1-1` | 1.1 kilometers |
| `kilometers-1-2` | 1.2 kilometers |
| `kilometers-1-3` | 1.3 kilometers |
| `kilometers-1-4` | 1.4 kilometers |
| `kilometers-1-5` | 1.5 kilometers |
| `kilometers-1-6` | 1.6 kilometers |
| `kilometers-1-7` | 1.7 kilometers |
| `kilometers-1-8` | 1.8 kilometers |
| `kilometers-1-9` | 1.9 kilometers |
| `kilometers-2` | 2 kilometers |
| `kilometers-2-5` | 2.5 kilometers |
| `kilometers-3` | 3 kilometers |
| `kilometers-3-5` | 3.5 kilometers |
| `kilometers-4` | 4 kilometers |
| `kilometers-5` | 5 kilometers |

#### Imperial distances

| Clip | Say |
|---|---|
| `feet-10` | 10 feet |
| `feet-20` | 20 feet |
| `feet-30` | 30 feet |
| `feet-40` | 40 feet |
| `feet-50` | 50 feet |
| `feet-60` | 60 feet |
| `feet-70` | 70 feet |
| `feet-80` | 80 feet |
| `feet-90` | 90 feet |
| `feet-100` | 100 feet |
| `feet-150` | 150 feet |
| `feet-200` | 200 feet |
| `feet-250` | 250 feet |
| `feet-300` | 300 feet |
| `feet-350` | 350 feet |
| `feet-400` | 400 feet |
| `feet-450` | 450 feet |
| `feet-500` | 500 feet |
| `feet-550` | 550 feet |
| `feet-600` | 600 feet |
| `feet-650` | 650 feet |
| `feet-700` | 700 feet |
| `feet-750` | 750 feet |
| `feet-800` | 800 feet |
| `feet-850` | 850 feet |
| `feet-900` | 900 feet |
| `feet-950` | 950 feet |
| `miles-0-2` | 0.2 miles |
| `miles-0-3` | 0.3 miles |
| `miles-0-4` | 0.4 miles |
| `miles-0-5` | 0.5 miles |
| `miles-0-6` | 0.6 miles |
| `miles-0-7` | 0.7 miles |
| `miles-0-8` | 0.8 miles |
| `miles-0-9` | 0.9 miles |
| `miles-1` | 1 mile |
| `miles-1-1` | 1.1 miles |
| `miles-1-2` | 1.2 miles |
| `miles-1-3` | 1.3 miles |
| `miles-1-4` | 1.4 miles |
| `miles-1-5` | 1.5 miles |
| `miles-1-6` | 1.6 miles |
| `miles-1-7` | 1.7 miles |
| `miles-1-8` | 1.8 miles |
| `miles-1-9` | 1.9 miles |
| `miles-2` | 2 miles |
| `miles-2-5` | 2.5 miles |
| `miles-3` | 3 miles |

### Portuguese (Brazil) (`pt-BR`)

121 clips in metric, 126 in imperial, 169 with both.

#### Sentences

| Clip | Say |
|---|---|
| `status-arrived` | Você chegou ao seu destino |
| `status-arrived-stop` | Você chegou à sua parada |
| `status-off-route` | Você saiu da rota |
| `status-guiding-back` | Você saiu da rota, vou guiar você de volta |
| `status-recalculating` | Você saiu da rota, recalculando |
| `status-back-on-route` | Você voltou para a rota |
| `status-wrong-way` | Você está percorrendo a rota no sentido contrário |
| `status-no-road-known` | Não há caminho conhecido até este lugar. Siga a direção e a distância na tela |
| `status-moving-away` | Você está se afastando do lugar |
| `status-take-break` | Você está dirigindo há bastante tempo. Considere fazer uma pausa |
| `status-danger-zone` | Zona de fiscalização de velocidade à frente |
| `status-red-light` | Câmera de avanço de sinal à frente |
| `status-average-zone` | Trecho de velocidade média |
| `status-average-zone-end` | Fim do trecho de velocidade média |
| `status-speed-bump` | Lombada à frente |
| `status-hole` | Buraco à frente |
| `status-level-crossing` | Passagem de nível à frente |
| `status-unpaved` | Estrada de terra à frente |
| `status-rough-paving` | Paralelepípedo à frente |
| `status-flood-prone` | Trecho que alaga com chuva forte à frente |
| `status-closed-road` | Via interditada à frente |
| `status-camera-near` | Radar perto da rota |
| `status-low-emission` | Zona de baixa emissão à frente |
| `status-school-zone` | Zona escolar à frente |
| `status-toll` | Pedágio à frente |
| `status-kept-no-road` | Trecho sem estrada no mapa à frente |
| `status-kept-wrong-way` | Contramão à frente |
| `status-kept-not-cars` | Via não permitida para carros à frente |
| `status-kept-banned-turn` | Conversão proibida à frente |
| `status-kept-low-bridge` | Altura limitada à frente, confira se o veículo passa |
| `status-kept-narrow` | Via estreita à frente, confira se o veículo passa |
| `status-kept-weak` | Limite de peso à frente, confira o peso |
| `status-kept-refused` | Um lugar que você evita está à frente |
| `status-charge-short` | A bateria pode não chegar ao fim da rota. Recarregue no caminho |
| `status-sun-glare` | Sol baixo à frente, pode ofuscar a visão |
| `weather-heavy-rain-now` | Chuva forte neste trecho. Reduza a velocidade |
| `weather-storm-now` | Temporal neste trecho. Reduza a velocidade |
| `weather-ice-now` | Chuva congelante neste trecho. Pode haver gelo na pista, reduza a velocidade |
| `action-continue` | Siga em frente |
| `action-u-turn` | Faça o retorno |
| `action-sharp-left` | Faça a curva fechada à esquerda |
| `action-left` | Vire à esquerda |
| `action-slight-left` | Vire levemente à esquerda |
| `action-slight-right` | Vire levemente à direita |
| `action-right` | Vire à direita |
| `action-sharp-right` | Faça a curva fechada à direita |
| `action-keep-left` | Mantenha-se à esquerda |
| `action-keep-middle` | Mantenha-se no meio |
| `action-keep-right` | Mantenha-se à direita |
| `action-merge` | Entre na via |
| `action-take-ramp` | Pegue o acesso |
| `action-take-exit` | Pegue a saída |
| `action-enter-roundabout` | Entre na rotatória |
| `action-arrive` | Você chegará ao seu destino |
| `action-roundabout-1` | na rotatória, pegue a primeira saída |
| `action-roundabout-2` | na rotatória, pegue a segunda saída |
| `action-roundabout-3` | na rotatória, pegue a terceira saída |
| `action-roundabout-4` | na rotatória, pegue a quarta saída |
| `action-roundabout-5` | na rotatória, pegue a saída 5 |
| `action-roundabout-6` | na rotatória, pegue a saída 6 |
| `action-roundabout-7` | na rotatória, pegue a saída 7 |
| `action-roundabout-8` | na rotatória, pegue a saída 8 |
| `announce-ahead-before` | em |
| `announce-then-between` | e depois |
| `camera-ahead-before` | radar a |
| `place-ahead-before` | o lugar está a |
| `place-ahead-after` | à frente |
| `place-right-before` | o lugar está a |
| `place-right-after` | à sua direita |
| `place-behind-before` | o lugar está a |
| `place-behind-after` | atrás de você |
| `place-left-before` | o lugar está a |
| `place-left-after` | à sua esquerda |
| `weather-heavy-rain-before` | chuva forte daqui a cerca de |
| `weather-heavy-rain-after` | Reduza a velocidade |
| `weather-storm-before` | temporal daqui a cerca de |
| `weather-storm-after` | Reduza a velocidade |
| `weather-ice-before` | chuva congelante daqui a cerca de |
| `weather-ice-after` | Pode haver gelo na pista, reduza a velocidade |

#### Metric distances

| Clip | Say |
|---|---|
| `meters-10` | 10 metros |
| `meters-20` | 20 metros |
| `meters-30` | 30 metros |
| `meters-40` | 40 metros |
| `meters-50` | 50 metros |
| `meters-60` | 60 metros |
| `meters-70` | 70 metros |
| `meters-80` | 80 metros |
| `meters-90` | 90 metros |
| `meters-100` | 100 metros |
| `meters-150` | 150 metros |
| `meters-200` | 200 metros |
| `meters-250` | 250 metros |
| `meters-300` | 300 metros |
| `meters-350` | 350 metros |
| `meters-400` | 400 metros |
| `meters-450` | 450 metros |
| `meters-500` | 500 metros |
| `meters-550` | 550 metros |
| `meters-600` | 600 metros |
| `meters-650` | 650 metros |
| `meters-700` | 700 metros |
| `meters-750` | 750 metros |
| `meters-800` | 800 metros |
| `meters-850` | 850 metros |
| `meters-900` | 900 metros |
| `meters-950` | 950 metros |
| `kilometers-1` | 1 quilômetro |
| `kilometers-1-1` | 1,1 quilômetros |
| `kilometers-1-2` | 1,2 quilômetros |
| `kilometers-1-3` | 1,3 quilômetros |
| `kilometers-1-4` | 1,4 quilômetros |
| `kilometers-1-5` | 1,5 quilômetros |
| `kilometers-1-6` | 1,6 quilômetros |
| `kilometers-1-7` | 1,7 quilômetros |
| `kilometers-1-8` | 1,8 quilômetros |
| `kilometers-1-9` | 1,9 quilômetros |
| `kilometers-2` | 2 quilômetros |
| `kilometers-2-5` | 2,5 quilômetros |
| `kilometers-3` | 3 quilômetros |
| `kilometers-3-5` | 3,5 quilômetros |
| `kilometers-4` | 4 quilômetros |
| `kilometers-5` | 5 quilômetros |

#### Imperial distances

| Clip | Say |
|---|---|
| `feet-10` | 10 pés |
| `feet-20` | 20 pés |
| `feet-30` | 30 pés |
| `feet-40` | 40 pés |
| `feet-50` | 50 pés |
| `feet-60` | 60 pés |
| `feet-70` | 70 pés |
| `feet-80` | 80 pés |
| `feet-90` | 90 pés |
| `feet-100` | 100 pés |
| `feet-150` | 150 pés |
| `feet-200` | 200 pés |
| `feet-250` | 250 pés |
| `feet-300` | 300 pés |
| `feet-350` | 350 pés |
| `feet-400` | 400 pés |
| `feet-450` | 450 pés |
| `feet-500` | 500 pés |
| `feet-550` | 550 pés |
| `feet-600` | 600 pés |
| `feet-650` | 650 pés |
| `feet-700` | 700 pés |
| `feet-750` | 750 pés |
| `feet-800` | 800 pés |
| `feet-850` | 850 pés |
| `feet-900` | 900 pés |
| `feet-950` | 950 pés |
| `miles-0-2` | 0,2 milha |
| `miles-0-3` | 0,3 milha |
| `miles-0-4` | 0,4 milha |
| `miles-0-5` | 0,5 milha |
| `miles-0-6` | 0,6 milha |
| `miles-0-7` | 0,7 milha |
| `miles-0-8` | 0,8 milha |
| `miles-0-9` | 0,9 milha |
| `miles-1` | 1 milha |
| `miles-1-1` | 1,1 milhas |
| `miles-1-2` | 1,2 milhas |
| `miles-1-3` | 1,3 milhas |
| `miles-1-4` | 1,4 milhas |
| `miles-1-5` | 1,5 milhas |
| `miles-1-6` | 1,6 milhas |
| `miles-1-7` | 1,7 milhas |
| `miles-1-8` | 1,8 milhas |
| `miles-1-9` | 1,9 milhas |
| `miles-2` | 2 milhas |
| `miles-2-5` | 2,5 milhas |
| `miles-3` | 3 milhas |

### Spanish (`es`)

121 clips in metric, 126 in imperial, 169 with both.

#### Sentences

| Clip | Say |
|---|---|
| `status-arrived` | Has llegado a tu destino |
| `status-arrived-stop` | Has llegado a tu parada |
| `status-off-route` | Has salido de la ruta |
| `status-guiding-back` | Has salido de la ruta, te guío de vuelta |
| `status-recalculating` | Has salido de la ruta, recalculando |
| `status-back-on-route` | Has vuelto a la ruta |
| `status-wrong-way` | Estás recorriendo la ruta en sentido contrario |
| `status-no-road-known` | No se conoce un camino hasta este lugar. Sigue la dirección y la distancia en la pantalla |
| `status-moving-away` | Te estás alejando del lugar |
| `status-take-break` | Llevas mucho tiempo conduciendo. Considera hacer una pausa |
| `status-danger-zone` | Zona de control de velocidad más adelante |
| `status-red-light` | Cámara de semáforo más adelante |
| `status-average-zone` | Tramo de velocidad media |
| `status-average-zone-end` | Fin del tramo de velocidad media |
| `status-speed-bump` | Reductor de velocidad más adelante |
| `status-hole` | Bache más adelante |
| `status-level-crossing` | Paso a nivel más adelante |
| `status-unpaved` | Camino sin asfaltar más adelante |
| `status-rough-paving` | Empedrado más adelante |
| `status-flood-prone` | Tramo que se inunda con lluvia fuerte más adelante |
| `status-closed-road` | Vía cortada más adelante |
| `status-camera-near` | Radar cerca de la ruta |
| `status-low-emission` | Zona de bajas emisiones más adelante |
| `status-school-zone` | Zona escolar más adelante |
| `status-toll` | Peaje más adelante |
| `status-kept-no-road` | Tramo sin carretera en el mapa más adelante |
| `status-kept-wrong-way` | Sentido contrario más adelante |
| `status-kept-not-cars` | Vía no apta para coches más adelante |
| `status-kept-banned-turn` | Giro prohibido más adelante |
| `status-kept-low-bridge` | Altura limitada más adelante, comprueba que cabes |
| `status-kept-narrow` | Vía estrecha más adelante, comprueba que cabes |
| `status-kept-weak` | Límite de peso más adelante, comprueba tu peso |
| `status-kept-refused` | Un lugar que evitas está más adelante |
| `status-charge-short` | Puede que la batería no llegue al final de la ruta. Carga por el camino |
| `status-sun-glare` | Sol bajo de frente, puede deslumbrar |
| `weather-heavy-rain-now` | Lluvia fuerte en este tramo. Reduce la velocidad |
| `weather-storm-now` | Tormenta eléctrica en este tramo. Reduce la velocidad |
| `weather-ice-now` | Lluvia helada en este tramo. Puede haber hielo en la calzada, reduce la velocidad |
| `action-continue` | Continúa recto |
| `action-u-turn` | Haz un cambio de sentido |
| `action-sharp-left` | Haz un giro cerrado a la izquierda |
| `action-left` | Gira a la izquierda |
| `action-slight-left` | Gira ligeramente a la izquierda |
| `action-slight-right` | Gira ligeramente a la derecha |
| `action-right` | Gira a la derecha |
| `action-sharp-right` | Haz un giro cerrado a la derecha |
| `action-keep-left` | Mantente a la izquierda |
| `action-keep-middle` | Mantente en el centro |
| `action-keep-right` | Mantente a la derecha |
| `action-merge` | Incorpórate a la vía |
| `action-take-ramp` | Toma el acceso |
| `action-take-exit` | Toma la salida |
| `action-enter-roundabout` | Entra en la rotonda |
| `action-arrive` | Llegarás a tu destino |
| `action-roundabout-1` | en la rotonda, toma la primera salida |
| `action-roundabout-2` | en la rotonda, toma la segunda salida |
| `action-roundabout-3` | en la rotonda, toma la tercera salida |
| `action-roundabout-4` | en la rotonda, toma la cuarta salida |
| `action-roundabout-5` | en la rotonda, toma la salida 5 |
| `action-roundabout-6` | en la rotonda, toma la salida 6 |
| `action-roundabout-7` | en la rotonda, toma la salida 7 |
| `action-roundabout-8` | en la rotonda, toma la salida 8 |
| `announce-ahead-before` | en |
| `announce-then-between` | y luego |
| `camera-ahead-before` | radar a |
| `place-ahead-before` | el lugar está a |
| `place-ahead-after` | al frente |
| `place-right-before` | el lugar está a |
| `place-right-after` | a tu derecha |
| `place-behind-before` | el lugar está a |
| `place-behind-after` | detrás de ti |
| `place-left-before` | el lugar está a |
| `place-left-after` | a tu izquierda |
| `weather-heavy-rain-before` | lluvia fuerte en aproximadamente |
| `weather-heavy-rain-after` | Reduce la velocidad |
| `weather-storm-before` | tormenta eléctrica en aproximadamente |
| `weather-storm-after` | Reduce la velocidad |
| `weather-ice-before` | lluvia helada en aproximadamente |
| `weather-ice-after` | Puede haber hielo en la calzada, reduce la velocidad |

#### Metric distances

| Clip | Say |
|---|---|
| `meters-10` | 10 metros |
| `meters-20` | 20 metros |
| `meters-30` | 30 metros |
| `meters-40` | 40 metros |
| `meters-50` | 50 metros |
| `meters-60` | 60 metros |
| `meters-70` | 70 metros |
| `meters-80` | 80 metros |
| `meters-90` | 90 metros |
| `meters-100` | 100 metros |
| `meters-150` | 150 metros |
| `meters-200` | 200 metros |
| `meters-250` | 250 metros |
| `meters-300` | 300 metros |
| `meters-350` | 350 metros |
| `meters-400` | 400 metros |
| `meters-450` | 450 metros |
| `meters-500` | 500 metros |
| `meters-550` | 550 metros |
| `meters-600` | 600 metros |
| `meters-650` | 650 metros |
| `meters-700` | 700 metros |
| `meters-750` | 750 metros |
| `meters-800` | 800 metros |
| `meters-850` | 850 metros |
| `meters-900` | 900 metros |
| `meters-950` | 950 metros |
| `kilometers-1` | 1 kilómetro |
| `kilometers-1-1` | 1,1 kilómetros |
| `kilometers-1-2` | 1,2 kilómetros |
| `kilometers-1-3` | 1,3 kilómetros |
| `kilometers-1-4` | 1,4 kilómetros |
| `kilometers-1-5` | 1,5 kilómetros |
| `kilometers-1-6` | 1,6 kilómetros |
| `kilometers-1-7` | 1,7 kilómetros |
| `kilometers-1-8` | 1,8 kilómetros |
| `kilometers-1-9` | 1,9 kilómetros |
| `kilometers-2` | 2 kilómetros |
| `kilometers-2-5` | 2,5 kilómetros |
| `kilometers-3` | 3 kilómetros |
| `kilometers-3-5` | 3,5 kilómetros |
| `kilometers-4` | 4 kilómetros |
| `kilometers-5` | 5 kilómetros |

#### Imperial distances

| Clip | Say |
|---|---|
| `feet-10` | 10 pies |
| `feet-20` | 20 pies |
| `feet-30` | 30 pies |
| `feet-40` | 40 pies |
| `feet-50` | 50 pies |
| `feet-60` | 60 pies |
| `feet-70` | 70 pies |
| `feet-80` | 80 pies |
| `feet-90` | 90 pies |
| `feet-100` | 100 pies |
| `feet-150` | 150 pies |
| `feet-200` | 200 pies |
| `feet-250` | 250 pies |
| `feet-300` | 300 pies |
| `feet-350` | 350 pies |
| `feet-400` | 400 pies |
| `feet-450` | 450 pies |
| `feet-500` | 500 pies |
| `feet-550` | 550 pies |
| `feet-600` | 600 pies |
| `feet-650` | 650 pies |
| `feet-700` | 700 pies |
| `feet-750` | 750 pies |
| `feet-800` | 800 pies |
| `feet-850` | 850 pies |
| `feet-900` | 900 pies |
| `feet-950` | 950 pies |
| `miles-0-2` | 0,2 millas |
| `miles-0-3` | 0,3 millas |
| `miles-0-4` | 0,4 millas |
| `miles-0-5` | 0,5 millas |
| `miles-0-6` | 0,6 millas |
| `miles-0-7` | 0,7 millas |
| `miles-0-8` | 0,8 millas |
| `miles-0-9` | 0,9 millas |
| `miles-1` | 1 milla |
| `miles-1-1` | 1,1 millas |
| `miles-1-2` | 1,2 millas |
| `miles-1-3` | 1,3 millas |
| `miles-1-4` | 1,4 millas |
| `miles-1-5` | 1,5 millas |
| `miles-1-6` | 1,6 millas |
| `miles-1-7` | 1,7 millas |
| `miles-1-8` | 1,8 millas |
| `miles-1-9` | 1,9 millas |
| `miles-2` | 2 millas |
| `miles-2-5` | 2,5 millas |
| `miles-3` | 3 millas |

### Chinese (Simplified) (`zh-CN`)

118 clips in metric, 123 in imperial, 166 with both.

#### Sentences

| Clip | Say |
|---|---|
| `status-arrived` | 您已到达目的地 |
| `status-arrived-stop` | 您已到达途经点 |
| `status-off-route` | 您已偏离路线 |
| `status-guiding-back` | 您已偏离路线，正在引导您返回 |
| `status-recalculating` | 您已偏离路线，正在重新规划 |
| `status-back-on-route` | 您已回到路线 |
| `status-wrong-way` | 您正在逆向行驶 |
| `status-no-road-known` | 没有通往这个地点的已知道路。请按屏幕上的方向和距离前进 |
| `status-moving-away` | 您正在远离目的地 |
| `status-take-break` | 您已连续驾驶较长时间，建议休息一下 |
| `status-danger-zone` | 前方为测速路段 |
| `status-red-light` | 前方有闯红灯摄像头 |
| `status-average-zone` | 进入区间测速路段 |
| `status-average-zone-end` | 区间测速路段结束 |
| `status-speed-bump` | 前方有减速带 |
| `status-hole` | 前方路面有坑 |
| `status-level-crossing` | 前方有铁路道口 |
| `status-unpaved` | 前方为未铺装路面 |
| `status-rough-paving` | 前方为石块路面 |
| `status-flood-prone` | 前方路段遇强降雨易积水 |
| `status-closed-road` | 前方道路封闭 |
| `status-camera-near` | 路线附近有测速摄像头 |
| `status-low-emission` | 前方是低排放区 |
| `status-school-zone` | 前方是学校区域 |
| `status-toll` | 前方有收费站 |
| `status-kept-no-road` | 前方地图上没有道路 |
| `status-kept-wrong-way` | 前方为逆行路段 |
| `status-kept-not-cars` | 前方道路禁止汽车通行 |
| `status-kept-banned-turn` | 前方禁止转弯 |
| `status-kept-low-bridge` | 前方限高，请确认车辆能否通过 |
| `status-kept-narrow` | 前方道路狭窄，请确认车辆能否通过 |
| `status-kept-weak` | 前方限重，请确认车辆重量 |
| `status-kept-refused` | 前方是您要避开的地点 |
| `status-charge-short` | 电量可能不够跑完路线，请中途充电 |
| `status-sun-glare` | 前方太阳较低，小心眩光 |
| `weather-heavy-rain-now` | 您正处于强降雨路段，请减速慢行 |
| `weather-storm-now` | 您正处于雷暴路段，请减速慢行 |
| `weather-ice-now` | 您正处于冻雨路段，路面可能结冰，请减速慢行 |
| `action-continue` | 继续直行 |
| `action-u-turn` | 掉头 |
| `action-sharp-left` | 向左急转 |
| `action-left` | 左转 |
| `action-slight-left` | 稍向左转 |
| `action-slight-right` | 稍向右转 |
| `action-right` | 右转 |
| `action-sharp-right` | 向右急转 |
| `action-keep-left` | 靠左行驶 |
| `action-keep-middle` | 走中间道路 |
| `action-keep-right` | 靠右行驶 |
| `action-merge` | 并入车道 |
| `action-take-ramp` | 进入匝道 |
| `action-take-exit` | 从出口驶出 |
| `action-enter-roundabout` | 进入环岛 |
| `action-arrive` | 到达目的地 |
| `action-roundabout-1` | 在环岛从第1个出口驶出 |
| `action-roundabout-2` | 在环岛从第2个出口驶出 |
| `action-roundabout-3` | 在环岛从第3个出口驶出 |
| `action-roundabout-4` | 在环岛从第4个出口驶出 |
| `action-roundabout-5` | 在环岛从第5个出口驶出 |
| `action-roundabout-6` | 在环岛从第6个出口驶出 |
| `action-roundabout-7` | 在环岛从第7个出口驶出 |
| `action-roundabout-8` | 在环岛从第8个出口驶出 |
| `announce-ahead-between` | 后 |
| `announce-then-between` | 然后 |
| `camera-ahead-before` | 前方 |
| `camera-ahead-after` | 有测速摄像头 |
| `place-ahead-before` | 地点在前方 |
| `place-right-before` | 地点在您右侧 |
| `place-behind-before` | 地点在您后方 |
| `place-left-before` | 地点在您左侧 |
| `weather-heavy-rain-before` | 约 |
| `weather-heavy-rain-after` | 后有强降雨，请您减速慢行 |
| `weather-storm-before` | 约 |
| `weather-storm-after` | 后有雷暴，请您减速慢行 |
| `weather-ice-before` | 约 |
| `weather-ice-after` | 后有冻雨，路面可能结冰，请您减速慢行 |

#### Metric distances

| Clip | Say |
|---|---|
| `meters-10` | 10米 |
| `meters-20` | 20米 |
| `meters-30` | 30米 |
| `meters-40` | 40米 |
| `meters-50` | 50米 |
| `meters-60` | 60米 |
| `meters-70` | 70米 |
| `meters-80` | 80米 |
| `meters-90` | 90米 |
| `meters-100` | 100米 |
| `meters-150` | 150米 |
| `meters-200` | 200米 |
| `meters-250` | 250米 |
| `meters-300` | 300米 |
| `meters-350` | 350米 |
| `meters-400` | 400米 |
| `meters-450` | 450米 |
| `meters-500` | 500米 |
| `meters-550` | 550米 |
| `meters-600` | 600米 |
| `meters-650` | 650米 |
| `meters-700` | 700米 |
| `meters-750` | 750米 |
| `meters-800` | 800米 |
| `meters-850` | 850米 |
| `meters-900` | 900米 |
| `meters-950` | 950米 |
| `kilometers-1` | 1公里 |
| `kilometers-1-1` | 1.1公里 |
| `kilometers-1-2` | 1.2公里 |
| `kilometers-1-3` | 1.3公里 |
| `kilometers-1-4` | 1.4公里 |
| `kilometers-1-5` | 1.5公里 |
| `kilometers-1-6` | 1.6公里 |
| `kilometers-1-7` | 1.7公里 |
| `kilometers-1-8` | 1.8公里 |
| `kilometers-1-9` | 1.9公里 |
| `kilometers-2` | 2公里 |
| `kilometers-2-5` | 2.5公里 |
| `kilometers-3` | 3公里 |
| `kilometers-3-5` | 3.5公里 |
| `kilometers-4` | 4公里 |
| `kilometers-5` | 5公里 |

#### Imperial distances

| Clip | Say |
|---|---|
| `feet-10` | 10英尺 |
| `feet-20` | 20英尺 |
| `feet-30` | 30英尺 |
| `feet-40` | 40英尺 |
| `feet-50` | 50英尺 |
| `feet-60` | 60英尺 |
| `feet-70` | 70英尺 |
| `feet-80` | 80英尺 |
| `feet-90` | 90英尺 |
| `feet-100` | 100英尺 |
| `feet-150` | 150英尺 |
| `feet-200` | 200英尺 |
| `feet-250` | 250英尺 |
| `feet-300` | 300英尺 |
| `feet-350` | 350英尺 |
| `feet-400` | 400英尺 |
| `feet-450` | 450英尺 |
| `feet-500` | 500英尺 |
| `feet-550` | 550英尺 |
| `feet-600` | 600英尺 |
| `feet-650` | 650英尺 |
| `feet-700` | 700英尺 |
| `feet-750` | 750英尺 |
| `feet-800` | 800英尺 |
| `feet-850` | 850英尺 |
| `feet-900` | 900英尺 |
| `feet-950` | 950英尺 |
| `miles-0-2` | 0.2英里 |
| `miles-0-3` | 0.3英里 |
| `miles-0-4` | 0.4英里 |
| `miles-0-5` | 0.5英里 |
| `miles-0-6` | 0.6英里 |
| `miles-0-7` | 0.7英里 |
| `miles-0-8` | 0.8英里 |
| `miles-0-9` | 0.9英里 |
| `miles-1` | 1英里 |
| `miles-1-1` | 1.1英里 |
| `miles-1-2` | 1.2英里 |
| `miles-1-3` | 1.3英里 |
| `miles-1-4` | 1.4英里 |
| `miles-1-5` | 1.5英里 |
| `miles-1-6` | 1.6英里 |
| `miles-1-7` | 1.7英里 |
| `miles-1-8` | 1.8英里 |
| `miles-1-9` | 1.9英里 |
| `miles-2` | 2英里 |
| `miles-2-5` | 2.5英里 |
| `miles-3` | 3英里 |
