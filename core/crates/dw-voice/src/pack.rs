//! A voice pack: a ZIP archive with the clips of one voice and a `voice.json` that says whose it
//! is. It comes from strangers, so nothing it says is believed: sizes are counted as they are
//! read, and names and texts are checked. It holds data only, nothing in it is ever run.

use std::collections::{BTreeMap, HashSet};
use std::io::{Cursor, Read, Write};

use serde_json::{Map, Value, json};
use thiserror::Error;
use zip::write::SimpleFileOptions;
use zip::{CompressionMethod, ZipArchive, ZipWriter};

use crate::{Catalog, Locale, Units};

const MEGABYTE: usize = 1024 * 1024;
const MANIFEST: &str = "voice.json";
const FORMAT: u64 = 1;
/// The most characters of a name, an author or a licence.
pub const PACK_TEXT_CHARS: usize = 60;
const URL_CHARS: usize = 200;
const LANGUAGE_CHARS: usize = 35;
const NAME_CHARS: usize = 64;

/// How large a pack may be.
struct Limits {
    archive: usize,
    entries: usize,
    entry: usize,
    total: usize,
    manifest: usize,
}

const LIMITS: Limits = Limits {
    archive: 30 * MEGABYTE,
    entries: 500,
    entry: 2 * MEGABYTE,
    total: 60 * MEGABYTE,
    manifest: 8 * 1024,
};

/// Why a pack is not taken.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Error)]
pub enum PackProblem {
    #[error("the pack is too large")]
    TooLarge,
    #[error("not a voice pack")]
    NotAPack,
    #[error("the pack holds a file that is not allowed")]
    BadEntry,
    #[error("the pack has no {MANIFEST}")]
    NoManifest,
    #[error("the {MANIFEST} of the pack is not valid")]
    BadManifest,
    #[error("the pack is in a language that is not spoken here")]
    UnsupportedLanguage,
    #[error("the pack has no usable clip")]
    NoClips,
}

/// What a voice pack says of itself. It is shown as plain text, and nothing in it is opened.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PackManifest {
    pub name: String,
    /// A BCP 47 tag, such as `pt-BR`.
    pub language: String,
    pub author: String,
    pub license: String,
    pub url: Option<String>,
}

/// One recording of a pack.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PackClip {
    /// The id of the clip with the ending of its format: `wav` or `ogg`.
    pub file: String,
    pub audio: Vec<u8>,
}

/// A pack whose every part was checked.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct VoicePack {
    pub manifest: PackManifest,
    pub clips: Vec<PackClip>,
}

impl PackManifest {
    /// With the texts as they may be shown.
    ///
    /// # Errors
    /// [`PackProblem::BadManifest`] when one of them is empty or too long,
    /// [`PackProblem::UnsupportedLanguage`] when the app does not speak the language.
    pub fn checked(self) -> Result<Self, PackProblem> {
        let text = |value: &str, limit| shown_text(value, limit).ok_or(PackProblem::BadManifest);
        let checked = Self {
            name: text(&self.name, PACK_TEXT_CHARS)?,
            language: text(&self.language, LANGUAGE_CHARS)?,
            author: text(&self.author, PACK_TEXT_CHARS)?,
            license: text(&self.license, PACK_TEXT_CHARS)?,
            url: self.url.and_then(|url| shown_text(&url, URL_CHARS)),
        };
        checked.locale().ok_or(PackProblem::UnsupportedLanguage)?;
        Ok(checked)
    }

    /// The language of the app the pack speaks, if any.
    fn locale(&self) -> Option<Locale> {
        let primary = |tag: &str| tag.split(['-', '_']).next().map(str::to_ascii_lowercase);
        let wanted = primary(&self.language)?;
        Locale::ALL
            .into_iter()
            .find(|locale| primary(locale.tag()).as_ref() == Some(&wanted))
    }

    fn read(bytes: &[u8]) -> Result<Self, PackProblem> {
        let text = bytes.strip_prefix(b"\xEF\xBB\xBF").unwrap_or(bytes);
        let values: Map<String, Value> =
            serde_json::from_slice(text).map_err(|_| PackProblem::BadManifest)?;
        if values.get("format").and_then(Value::as_u64) != Some(FORMAT) {
            return Err(PackProblem::BadManifest);
        }
        let text = |key: &str| values.get(key).and_then(Value::as_str).map(str::to_owned);
        Self {
            name: text("name").unwrap_or_default(),
            language: text("language").unwrap_or_default(),
            author: text("author").unwrap_or_default(),
            license: text("license").unwrap_or_default(),
            url: text("url"),
        }
        .checked()
    }

    fn written(&self) -> String {
        let mut values = json!({
            "format": FORMAT,
            "name": self.name,
            "language": self.language,
            "author": self.author,
            "license": self.license,
        });
        if let (Some(url), Some(values)) = (&self.url, values.as_object_mut()) {
            values.insert("url".to_owned(), url.as_str().into());
        }
        values.to_string()
    }
}

/// A text worth showing: none of the invisible characters that reorder or hide what follows.
fn shown_text(value: &str, limit: usize) -> Option<String> {
    let clean: String = value.chars().filter(|&it| !is_invisible(it)).collect();
    let clean = clean.trim();
    (!clean.is_empty() && clean.chars().count() <= limit).then(|| clean.to_owned())
}

/// The control characters, and the format characters of Unicode.
fn is_invisible(letter: char) -> bool {
    letter.is_control()
        || matches!(
            letter,
            '\u{ad}' | '\u{600}'..='\u{605}' | '\u{61c}' | '\u{6dd}' | '\u{70f}' | '\u{8e2}'
                | '\u{180e}' | '\u{200b}'..='\u{200f}' | '\u{202a}'..='\u{202e}'
                | '\u{2060}'..='\u{2064}' | '\u{2066}'..='\u{206f}' | '\u{feff}'
                | '\u{fff9}'..='\u{fffb}' | '\u{1d173}'..='\u{1d17a}' | '\u{e0001}'
                | '\u{e0020}'..='\u{e007f}'
        )
}

/// Reads a voice pack. Clips the app never asks for are left out, and so are those that are not
/// the sound their name says.
///
/// # Errors
/// A [`PackProblem`]. Nothing of a pack is taken unless all of it passed.
pub fn read_pack(archive: &[u8], catalog: &Catalog) -> Result<VoicePack, PackProblem> {
    read_within(archive, catalog, &LIMITS)
}

fn read_within(
    archive: &[u8],
    catalog: &Catalog,
    limits: &Limits,
) -> Result<VoicePack, PackProblem> {
    if archive.len() > limits.archive {
        return Err(PackProblem::TooLarge);
    }
    let mut files = unpacked(archive, limits)?;
    let manifest = files.remove(MANIFEST).ok_or(PackProblem::NoManifest)?;
    if manifest.len() > limits.manifest {
        return Err(PackProblem::BadManifest);
    }
    let manifest = PackManifest::read(&manifest)?;
    let locale = manifest.locale().ok_or(PackProblem::UnsupportedLanguage)?;
    let known: HashSet<String> = [Units::Metric, Units::Imperial]
        .into_iter()
        .flat_map(|units| catalog.clips(locale, units))
        .map(|clip| clip.id)
        .collect();
    let clips: Vec<PackClip> = files
        .into_iter()
        .filter(|(file, audio)| {
            clip_id(file).is_some_and(|(id, kind)| known.contains(id) && kind.is_in(audio))
        })
        .map(|(file, audio)| PackClip { file, audio })
        .collect();
    if clips.is_empty() {
        return Err(PackProblem::NoClips);
    }
    Ok(VoicePack { manifest, clips })
}

fn unpacked(archive: &[u8], limits: &Limits) -> Result<BTreeMap<String, Vec<u8>>, PackProblem> {
    let mut zip = ZipArchive::new(Cursor::new(archive)).map_err(|_| PackProblem::NotAPack)?;
    if zip.is_empty() {
        return Err(PackProblem::NotAPack);
    }
    if zip.len() > limits.entries {
        return Err(PackProblem::TooLarge);
    }
    let mut files = BTreeMap::new();
    let mut stems = HashSet::new();
    let mut total = 0;
    for at in 0..zip.len() {
        let entry = zip.by_index(at).map_err(|_| PackProblem::NotAPack)?;
        let name = entry
            .name()
            .map_err(|_| PackProblem::BadEntry)?
            .into_owned();
        let stem = match clip_id(&name) {
            Some((id, _)) => id.to_owned(),
            None if name == MANIFEST => MANIFEST.to_owned(),
            None => return Err(PackProblem::BadEntry),
        };
        // One clip in two formats would leave which one is heard to chance.
        if !entry.is_file() || !stems.insert(stem) {
            return Err(PackProblem::BadEntry);
        }
        let most = u64::try_from(limits.entry).unwrap_or(u64::MAX);
        let mut content = Vec::new();
        entry
            .take(most.saturating_add(1))
            .read_to_end(&mut content)
            .map_err(|_| PackProblem::NotAPack)?;
        total += content.len();
        if content.len() > limits.entry || total > limits.total {
            return Err(PackProblem::TooLarge);
        }
        files.insert(name, content);
    }
    Ok(files)
}

/// Writes a pack as the archive that [`read_pack`] reads. Sound is stored as it is.
///
/// # Errors
/// Those of [`PackManifest::checked`], [`PackProblem::BadEntry`] for a clip with a name that is
/// not one of a clip, [`PackProblem::NoClips`] with none, [`PackProblem::TooLarge`].
pub fn write_pack(pack: VoicePack) -> Result<Vec<u8>, PackProblem> {
    let manifest = pack.manifest.checked()?;
    if pack.clips.is_empty() {
        return Err(PackProblem::NoClips);
    }
    let mut zip = ZipWriter::new(Cursor::new(Vec::new()));
    let stored = SimpleFileOptions::default().compression_method(CompressionMethod::Stored);
    let mut add = |name: &str, content: &[u8]| -> Result<(), PackProblem> {
        zip.start_file(name, stored)
            .map_err(|_| PackProblem::BadEntry)?;
        zip.write_all(content).map_err(|_| PackProblem::TooLarge)
    };
    add(MANIFEST, manifest.written().as_bytes())?;
    for clip in &pack.clips {
        clip_id(&clip.file).ok_or(PackProblem::BadEntry)?;
        add(&clip.file, &clip.audio)?;
    }
    let archive = zip.finish().map_err(|_| PackProblem::TooLarge)?;
    Ok(archive.into_inner())
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Sound {
    Wave,
    Vorbis,
}

impl Sound {
    /// By how the file starts. A broken body is left to the player to refuse.
    fn is_in(self, audio: &[u8]) -> bool {
        let says = |at: usize, mark: &[u8]| audio.get(at..at + mark.len()) == Some(mark);
        match self {
            Self::Wave => says(0, b"RIFF") && says(8, b"WAVE"),
            Self::Vorbis => says(0, b"OggS") && says(29, b"vorbis"),
        }
    }
}

/// The id in the name of a clip. A name with no folder in it, which is what keeps an archive from
/// writing outside its own place.
fn clip_id(file: &str) -> Option<(&str, Sound)> {
    let (id, ending) = file.rsplit_once('.')?;
    let kind = match ending {
        "wav" => Sound::Wave,
        "ogg" => Sound::Vorbis,
        _ => return None,
    };
    let fits = (1..=NAME_CHARS).contains(&id.len())
        && id
            .bytes()
            .all(|it| matches!(it, b'a'..=b'z' | b'0'..=b'9' | b'-'));
    fits.then_some((id, kind))
}

#[cfg(test)]
mod tests {
    use super::*;

    const WAVE: &[u8] = b"RIFF\x24\0\0\0WAVEfmt ";

    fn manifest() -> PackManifest {
        PackManifest {
            name: "Ana \"Rua\"".to_owned(),
            language: "pt-BR".to_owned(),
            author: "Ana".to_owned(),
            license: "CC0".to_owned(),
            url: Some("https://example.org".to_owned()),
        }
    }

    fn known() -> String {
        let clips = Catalog::new().unwrap().clips(Locale::PtBr, Units::Metric);
        clips.into_iter().next().unwrap().id
    }

    fn clip(file: &str, audio: &[u8]) -> PackClip {
        PackClip {
            file: file.to_owned(),
            audio: audio.to_vec(),
        }
    }

    fn zipped(files: &[(&str, &[u8])]) -> Vec<u8> {
        let mut zip = ZipWriter::new(Cursor::new(Vec::new()));
        for (name, content) in files {
            zip.start_file(*name, SimpleFileOptions::default()).unwrap();
            zip.write_all(content).unwrap();
        }
        zip.finish().unwrap().into_inner()
    }

    fn read(files: &[(&str, &[u8])]) -> Result<VoicePack, PackProblem> {
        read_pack(&zipped(files), &Catalog::new().unwrap())
    }

    #[test]
    fn a_pack_written_is_read_back_whole() {
        let pack = VoicePack {
            manifest: manifest(),
            clips: vec![clip(&format!("{}.wav", known()), WAVE)],
        };
        let archive = write_pack(pack.clone()).unwrap();
        assert_eq!(read_pack(&archive, &Catalog::new().unwrap()), Ok(pack));
    }

    #[test]
    fn what_the_app_never_asks_for_or_is_no_sound_is_left_out() {
        let json = manifest().written();
        let good = format!("{}.wav", known());
        let ogg = [&b"OggS"[..], &[0; 25], b"vorbis"].concat();
        let last = Catalog::new().unwrap().clips(Locale::PtBr, Units::Imperial);
        let other = format!("{}.ogg", last.last().unwrap().id);
        let files: [(&str, &[u8]); 4] = [
            (MANIFEST, json.as_bytes()),
            (&good, WAVE),
            (&other, &ogg),
            ("not-a-clip.wav", WAVE),
        ];
        let kept: HashSet<_> = read(&files)
            .unwrap()
            .clips
            .into_iter()
            .map(|it| it.file)
            .collect();
        assert_eq!(kept, HashSet::from([good.clone(), other]));
        let silent: [(&str, &[u8]); 2] = [(MANIFEST, json.as_bytes()), (&good, b"no sound")];
        assert_eq!(read(&silent), Err(PackProblem::NoClips));
    }

    #[test]
    fn a_pack_that_is_not_one_says_why() {
        let json = manifest().written();
        let good = format!("{}.wav", known());
        let with = |name: &str| read(&[(MANIFEST, json.as_bytes()), (name, WAVE)]);
        for name in ["../a.wav", "a/b.wav", "A.wav", "run.sh", ".wav", "dir/"] {
            assert_eq!(with(name), Err(PackProblem::BadEntry), "{name}");
        }
        let twice = format!("{}.ogg", known());
        let both: [(&str, &[u8]); 3] = [(MANIFEST, json.as_bytes()), (&good, WAVE), (&twice, WAVE)];
        assert_eq!(read(&both), Err(PackProblem::BadEntry));
        assert_eq!(read(&[(&good, WAVE)]), Err(PackProblem::NoManifest));
        assert_eq!(read(&[]), Err(PackProblem::NotAPack));
        let catalog = Catalog::new().unwrap();
        assert_eq!(
            read_pack(b"no archive", &catalog),
            Err(PackProblem::NotAPack)
        );
    }

    #[test]
    fn the_sizes_are_counted_and_not_believed() {
        let json = manifest().written();
        let good = format!("{}.wav", known());
        let long = [WAVE, &[0; 5_000]].concat();
        let archive = zipped(&[(MANIFEST, json.as_bytes()), (&good, &long)]);
        let catalog = Catalog::new().unwrap();
        let within = |limits: Limits| read_within(&archive, &catalog, &limits).map(|_| ());
        let usual = || Limits { ..LIMITS };
        assert_eq!(within(usual()), Ok(()));
        let small = [
            Limits {
                archive: archive.len() - 1,
                ..usual()
            },
            Limits {
                entries: 1,
                ..usual()
            },
            Limits {
                entry: long.len() - 1,
                ..usual()
            },
            Limits {
                total: long.len(),
                ..usual()
            },
        ];
        for limits in small {
            assert_eq!(within(limits), Err(PackProblem::TooLarge));
        }
        let exact = Limits {
            entry: long.len(),
            entries: 2,
            archive: archive.len(),
            ..usual()
        };
        assert_eq!(within(exact), Ok(()));
        let manifest = Limits {
            manifest: json.len() - 1,
            ..usual()
        };
        assert_eq!(within(manifest), Err(PackProblem::BadManifest));
    }

    #[test]
    fn what_a_pack_says_of_itself_is_checked() {
        let bad = |change: &dyn Fn(&mut PackManifest)| {
            let mut one = manifest();
            change(&mut one);
            one.checked()
        };
        assert_eq!(
            bad(&|it| it.name = " \u{202e} ".to_owned()),
            Err(PackProblem::BadManifest)
        );
        assert_eq!(
            bad(&|it| it.author = "a".repeat(61)),
            Err(PackProblem::BadManifest)
        );
        assert_eq!(
            bad(&|it| it.language = "fr".to_owned()),
            Err(PackProblem::UnsupportedLanguage)
        );
        let hidden = bad(&|it| it.name = "A\u{200b}na\n".to_owned()).unwrap();
        assert_eq!(hidden.name, "Ana");
        assert_eq!(
            bad(&|it| it.language = "zh-Hans-CN".to_owned())
                .unwrap()
                .locale(),
            Some(Locale::ZhCn)
        );
        for text in [
            "",
            "[]",
            r#"{"format":2,"name":"a","language":"pt","author":"a","license":"a"}"#,
        ] {
            assert_eq!(
                PackManifest::read(text.as_bytes()),
                Err(PackProblem::BadManifest),
                "{text}"
            );
        }
        assert_eq!(
            write_pack(VoicePack {
                manifest: manifest(),
                clips: Vec::new()
            }),
            Err(PackProblem::NoClips)
        );
    }
}
