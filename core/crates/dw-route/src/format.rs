//! Tells the route file formats apart by their content, never by a file name.

use std::borrow::Cow;
use std::io::{Cursor, Read};

use zip::ZipArchive;

use crate::xml::{MAX_BYTES, check_size, with_document};
use crate::{DrawnFile, RouteError, geojson, gpx, itn, kml, tcx};

/// How a zip archive starts. A KMZ file is one.
const ZIP_MAGIC: &[u8] = b"PK\x03\x04";
/// How an archive with nothing inside starts.
const EMPTY_ZIP_MAGIC: &[u8] = b"PK\x05\x06";
const UTF8_BOM: &[u8] = b"\xEF\xBB\xBF";

impl DrawnFile {
    /// Reads a route file of any kind this crate knows: GPX, KML, KMZ, TCX, `GeoJSON` or a
    /// `TomTom` itinerary (ITN).
    ///
    /// # Errors
    /// Those of [`DrawnFile::from_gpx`], plus [`RouteError::Archive`] for a broken archive,
    /// [`RouteError::Compressed`] for an archive with no KML inside, [`RouteError::Json`] for
    /// broken JSON and [`RouteError::UnknownFormat`] for anything else.
    pub fn from_bytes(bytes: &[u8]) -> Result<Self, RouteError> {
        check_size(bytes)?;
        if bytes.starts_with(ZIP_MAGIC) || bytes.starts_with(EMPTY_ZIP_MAGIC) {
            return Self::from_kml(&kml_of_archive(bytes)?);
        }
        let text = bytes.strip_prefix(UTF8_BOM).unwrap_or(bytes);
        match text.iter().find(|byte| !byte.is_ascii_whitespace()) {
            Some(b'<') => with_document(bytes, |document| {
                let root = document.root_element();
                match root.tag_name().name() {
                    "gpx" => gpx::read(root),
                    "kml" => kml::read(root),
                    "TrainingCenterDatabase" => tcx::read(root),
                    _ => Err(RouteError::UnknownFormat),
                }
            }),
            Some(b'{') => geojson::read(text),
            _ => itn::read(text),
        }
    }
}

/// The usual file extension for a route file this crate reads, so a copy handed to another
/// app gets a name that app recognizes. It tells the formats apart the way
/// [`DrawnFile::from_bytes`] does, and answers `gpx` for XML it cannot name.
#[must_use]
pub fn file_extension(bytes: &[u8]) -> &'static str {
    if bytes.starts_with(ZIP_MAGIC) {
        return "kmz";
    }
    let text = bytes.strip_prefix(UTF8_BOM).unwrap_or(bytes);
    match text.iter().find(|byte| !byte.is_ascii_whitespace()) {
        Some(b'<') => with_document(bytes, |document| {
            Ok(match document.root_element().tag_name().name() {
                "kml" => "kml",
                "TrainingCenterDatabase" => "tcx",
                _ => "gpx",
            })
        })
        .unwrap_or("gpx"),
        Some(b'{') => "geojson",
        _ => "itn",
    }
}

/// Takes the KML out of a KMZ archive. The main document is `doc.kml` by convention; another
/// KML file is taken when there is none. What comes out is bounded like any other file, so an
/// archive cannot expand into more memory than a plain file may use.
fn kml_of_archive(bytes: &[u8]) -> Result<Vec<u8>, RouteError> {
    let archive_error = |error: zip::result::ZipError| RouteError::Archive(Box::new(error));
    let mut archive = ZipArchive::new(Cursor::new(bytes)).map_err(archive_error)?;
    // A name the archive cannot decode is no KML document either. Nor is what macOS adds
    // next to each file of an archive, under the same name.
    let names: Vec<String> = archive
        .file_names()
        .filter_map(Result::ok)
        .filter(|name| {
            !name.starts_with("__MACOSX/")
                && !name
                    .rsplit('/')
                    .next()
                    .is_some_and(|base| base.starts_with("._"))
        })
        .map(Cow::into_owned)
        .collect();
    let is_kml = |name: &&String| {
        name.len()
            .checked_sub(4)
            .and_then(|start| name.get(start..))
            .is_some_and(|end| end.eq_ignore_ascii_case(".kml"))
    };
    let name = names
        .iter()
        .find(|name| name.eq_ignore_ascii_case("doc.kml"))
        .or_else(|| names.iter().find(is_kml))
        .ok_or(RouteError::Compressed)?;
    let entry = archive.by_name(name).map_err(archive_error)?;
    let limit = u64::try_from(MAX_BYTES).unwrap_or(u64::MAX);
    let mut kml = Vec::new();
    entry
        .take(limit.saturating_add(1))
        .read_to_end(&mut kml)
        .map_err(|error| RouteError::Archive(Box::new(error)))?;
    check_size(&kml)?;
    Ok(kml)
}

#[cfg(test)]
mod tests {
    use std::io::Write;

    use proptest::prelude::*;
    use zip::write::SimpleFileOptions;
    use zip::{CompressionMethod, ZipWriter};

    use super::*;

    const KML: &str = "<kml><Placemark><name>Zipped</name><LineString><coordinates>0,0 1,0</coordinates></LineString></Placemark></kml>";

    fn archive(files: &[(&str, &str)], method: CompressionMethod) -> Vec<u8> {
        let mut writer = ZipWriter::new(Cursor::new(Vec::new()));
        let options = SimpleFileOptions::default().compression_method(method);
        for (name, content) in files {
            writer.start_file(*name, options).unwrap();
            writer.write_all(content.as_bytes()).unwrap();
        }
        writer.finish().unwrap().into_inner()
    }

    #[test]
    fn names_the_extension_of_each_format() {
        assert_eq!(file_extension(b"PK\x03\x04rest"), "kmz");
        assert_eq!(
            file_extension(b"\xEF\xBB\xBF<?xml version=\"1.0\"?>\n<gpx></gpx>"),
            "gpx"
        );
        assert_eq!(
            file_extension(b"<?xml version=\"1.0\"?><kml xmlns=\"x\"/>"),
            "kml"
        );
        assert_eq!(file_extension(b"<TrainingCenterDatabase/>"), "tcx");
        assert_eq!(file_extension(b"  {\"type\":\"Feature\"}"), "geojson");
        assert_eq!(file_extension(b"-4665000|-2356000|Start|4|"), "itn");
        assert_eq!(file_extension(b""), "itn");
    }

    #[test]
    fn the_extension_comes_from_the_root_element_and_not_from_text_that_looks_like_one() {
        assert_eq!(
            file_extension(b"<!-- from <kml> --><gpx><desc><![CDATA[<kml]]></desc></gpx>"),
            "gpx"
        );
        assert_eq!(
            file_extension(br#"<k:kml xmlns:k="http://www.opengis.net/kml/2.2"/>"#),
            "kml"
        );
        assert_eq!(
            file_extension(br#"<t:TrainingCenterDatabase xmlns:t="x"/>"#),
            "tcx"
        );
        let late = format!("<!--{}--><kml/>", "x".repeat(8_000));
        assert_eq!(file_extension(late.as_bytes()), "kml");
        let spaced = format!("{}{{}}", " ".repeat(8_000));
        assert_eq!(file_extension(spaced.as_bytes()), "geojson");
        assert_eq!(file_extension(b"<gpx><unclosed>"), "gpx");
    }

    #[test]
    fn tells_the_formats_apart_by_their_content() {
        let gpx = r#"<gpx><trk><trkseg><trkpt lat="0" lon="0"/><trkpt lat="0" lon="1"/></trkseg></trk></gpx>"#;
        let geojson = r#"{"type":"LineString","coordinates":[[0,0],[1,0]]}"#;
        let itn = "0|0|Start|4|\n100000|0|End|2|\n";
        for file in [gpx, KML, geojson, itn] {
            let read = DrawnFile::from_bytes(file.as_bytes()).unwrap();
            assert_eq!(read.lines.len(), 1, "{file}");
        }
        let with_mark = [UTF8_BOM, b"  ", geojson.as_bytes()].concat();
        assert_eq!(DrawnFile::from_bytes(&with_mark).unwrap().lines.len(), 1);
    }

    #[test]
    fn reads_the_main_document_of_a_kmz_stored_or_deflated() {
        let other = KML.replace("Zipped", "Other");
        for method in [CompressionMethod::Stored, CompressionMethod::Deflated] {
            let kmz = archive(
                &[
                    ("files/extra.kml", &other),
                    ("icon.png", "x"),
                    ("doc.kml", KML),
                ],
                method,
            );
            let file = DrawnFile::from_bytes(&kmz).unwrap();
            assert_eq!(file.lines[0].name.as_deref(), Some("Zipped"));
        }
        let from_a_mac = archive(
            &[
                ("__MACOSX/._route.kml", "\u{0}\u{5}"),
                ("._route.kml", "\u{0}"),
                ("route.kml", KML),
            ],
            CompressionMethod::Stored,
        );
        assert_eq!(DrawnFile::from_bytes(&from_a_mac).unwrap().lines.len(), 1);
        let renamed = archive(&[("My Route.KML", KML)], CompressionMethod::Deflated);
        assert_eq!(DrawnFile::from_bytes(&renamed).unwrap().lines.len(), 1);
    }

    #[test]
    fn an_archive_that_expands_past_the_limit_is_refused() {
        let filler = " ".repeat(MAX_BYTES + 1);
        let bomb = archive(&[("doc.kml", &filler)], CompressionMethod::Deflated);
        assert!(bomb.len() < MAX_BYTES / 100);
        assert!(matches!(
            DrawnFile::from_bytes(&bomb),
            Err(RouteError::TooLarge { .. })
        ));
    }

    #[test]
    fn archives_without_a_route_and_unknown_files_get_their_own_errors() {
        let no_kml = archive(&[("readme.txt", "hello")], CompressionMethod::Stored);
        assert!(matches!(
            DrawnFile::from_bytes(&no_kml),
            Err(RouteError::Compressed)
        ));
        // An archive with no files at all starts differently from one with files.
        let empty = b"PK\x05\x06\0\0\0\0\0\0\0\0\0\0\0\0\0\0\0\0\0\0";
        assert!(matches!(
            DrawnFile::from_bytes(empty),
            Err(RouteError::Compressed)
        ));
        assert!(matches!(
            DrawnFile::from_bytes(b"PK\x03\x04 not really an archive"),
            Err(RouteError::Archive(_))
        ));
        for unknown in [
            &b"<html/>"[..],
            b"just some text",
            b"",
            b"{\"type\":\"Topology\"}",
        ] {
            assert!(
                matches!(
                    DrawnFile::from_bytes(unknown),
                    Err(RouteError::UnknownFormat)
                ),
                "{unknown:?}"
            );
        }
        assert!(matches!(
            DrawnFile::from_bytes(b"{ not json"),
            Err(RouteError::Json(_))
        ));
    }

    proptest! {
        #[test]
        fn never_panics_on_arbitrary_bytes(bytes in prop::collection::vec(any::<u8>(), 0..512)) {
            let _ = DrawnFile::from_bytes(&bytes);
        }

        #[test]
        fn never_panics_on_a_damaged_archive(index in 0usize..400, byte in any::<u8>()) {
            let mut kmz = archive(&[("doc.kml", KML)], CompressionMethod::Deflated);
            if let Some(slot) = kmz.get_mut(index) {
                *slot = byte;
            }
            let _ = DrawnFile::from_bytes(&kmz);
        }
    }
}
