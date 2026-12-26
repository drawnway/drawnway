//! The text of a place and an encoded line come from strangers. See `damage` for what is asked
//! of their readers, and for the long run.

mod damage;

use std::path::PathBuf;

use dw_geo::{LatLng, decode, parse_place, place_name};

const SEEDS: [&str; 10] = [
    "-17.7134, 178.065",
    "17°42'48.24\"S 178°3'54\"E",
    "1,2 S 3,4 O",
    "geo:0,0?q=-17.7134%2C178.065(Lookout)",
    "google.navigation:q=48.85837,2.29448&mode=d",
    "https://www.google.com/maps/place/X/@48.8584,2.2919,17z/data=!3d48.8584!4d2.2945",
    "https://www.openstreetmap.org/?mlat=-17.7134&mlon=178.065#map=15/-17.5/178.2",
    "8FVC9G8F+6X Zurich",
    "9G8F+6X",
    "_p~iF~ps|U_ulLnnqC_mqNvxq`@",
];

const PIECES: [&[u8]; 12] = [
    b"geo:",
    b"?q=",
    b"&q=",
    b"https://",
    b"#map=",
    b"/@",
    b"!3d",
    b"%",
    b"+",
    b",",
    "°".as_bytes(),
    "é".as_bytes(),
];

fn read_with_everything(bytes: &[u8]) {
    // Bytes that are no text reach a reader of text as this makes them.
    let text = String::from_utf8_lossy(bytes);
    for near in [None, LatLng::new(47.4, 8.6).ok()] {
        for west_o in [false, true] {
            let _ = parse_place(&text, near, west_o);
            let _ = place_name(&text);
        }
    }
    let _ = (decode(&text, 5), decode(&text, 6));
}

#[test]
fn no_damage_breaks_a_reader() {
    let seeds: Vec<_> = SEEDS
        .iter()
        .enumerate()
        .map(|(nth, seed)| {
            (
                PathBuf::from(format!("seed {nth}")),
                seed.as_bytes().to_vec(),
            )
        })
        .collect();
    damage::break_nothing(&seeds, &PIECES, read_with_everything);
}
