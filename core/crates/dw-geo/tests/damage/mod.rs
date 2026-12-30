//! Good inputs from strangers, damaged in many ways: a reader must give an answer or an error,
//! never a panic and never an endless wait. One test in a test binary calls [`break_nothing`].
//! Other crates include this file by its path, so it uses nothing but the standard library.
//!
//! `DW_DAMAGE_ROUNDS` sets how many rounds, for a long run, and `DW_DAMAGE_SEED` where it
//! starts. An input that breaks a reader is written to the temporary folder: add it to the seeds
//! of the test with the fix, and it is tried from then on.

#![expect(
    clippy::unwrap_used,
    clippy::indexing_slicing,
    clippy::disallowed_methods,
    clippy::disallowed_types,
    clippy::print_stderr,
    reason = "a test stops at the first surprise, and this one is told how long to run and times itself"
)]

use std::panic::{AssertUnwindSafe, catch_unwind};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Mutex, PoisonError};
use std::time::{Duration, Instant};
use std::{env, fs, process, thread};

static KEPT: AtomicUsize = AtomicUsize::new(0);
const ROUNDS: u64 = 300;
/// Far above what a file of this size takes, so a busy machine does not fail the test.
const TOO_LONG: Duration = Duration::from_secs(5);
/// How many seeds are read at a time.
const WORKERS: usize = 4;
/// Since when an input is read, what it is called and the input.
type Reading = (Instant, String, Vec<u8>);
/// What each worker reads and since when, for the one who watches for an endless wait.
static READING: Mutex<[Option<Reading>; WORKERS]> = Mutex::new([const { None }; WORKERS]);
/// Pieces that readers give a meaning to, put where they do not belong.
const PIECES: [&[u8]; 18] = [
    b"<",
    b">",
    b"&#0;",
    b"]]>",
    b"<!DOCTYPE a [<!ENTITY b \"c\">]>",
    b"\"",
    b"{",
    b"[[[[[[[[",
    b"}",
    b"null",
    b"-1",
    b"1e999",
    b"NaN",
    b"99999999999999999999",
    b"\xff\xfe",
    b"\0",
    b"24:60-",
    b";",
];

/// The xorshift generator: small, and the same everywhere for one seed.
struct Dice(u64);

impl Dice {
    fn below(&mut self, limit: usize) -> usize {
        self.0 ^= self.0 << 13;
        self.0 ^= self.0 >> 7;
        self.0 ^= self.0 << 17;
        usize::try_from(self.0 % u64::try_from(limit.max(1)).unwrap()).unwrap()
    }
}

fn damaged(good: &[u8], extra: &[&[u8]], dice: &mut Dice) -> Vec<u8> {
    let pieces = [&PIECES[..], extra].concat();
    let mut bytes = good.to_vec();
    for _ in 0..=dice.below(4) {
        let at = dice.below(bytes.len());
        let end = (at + 1 + dice.below(40)).min(bytes.len());
        match dice.below(6) {
            0 if at < bytes.len() => bytes[at] ^= 1 << dice.below(8),
            1 => bytes.truncate(at),
            2 => drop(bytes.drain(at..end)),
            3 => {
                let again = bytes[at..end].repeat(1 + dice.below(50));
                bytes.splice(at..at, again);
            }
            4 => drop(bytes.splice(at..end, pieces[dice.below(pieces.len())].iter().copied())),
            _ => drop(bytes.splice(at..at, pieces[dice.below(pieces.len())].iter().copied())),
        }
    }
    bytes
}

fn number(name: &str) -> Option<u64> {
    env::var(name).ok().map(|text| text.parse().unwrap())
}

fn keep(bytes: &[u8]) -> PathBuf {
    // More than one worker may fail.
    let nth = KEPT.fetch_add(1, Ordering::Relaxed);
    let kept = env::temp_dir().join(format!("damaged-{}-{nth}", process::id()));
    fs::write(&kept, bytes).unwrap();
    kept
}

/// A reader that never returns is told of too, with what it was reading.
fn watch_for_endless_waits() {
    thread::spawn(|| {
        loop {
            thread::sleep(Duration::from_secs(1));
            let reading = READING.lock().unwrap_or_else(PoisonError::into_inner);
            if let Some((_, what, bytes)) = reading
                .iter()
                .flatten()
                .find(|(since, ..)| since.elapsed() > TOO_LONG * 2)
            {
                eprintln!("{what} is read without end: {}", keep(bytes).display());
                process::exit(1);
            }
        }
    });
}

/// Reads every seed as it is, then damaged. `extra` are pieces that mean something to the
/// readers tried here, put where they do not belong like the common ones.
pub fn break_nothing(seeds: &[(PathBuf, Vec<u8>)], extra: &[&[u8]], read: impl Fn(&[u8]) + Sync) {
    watch_for_endless_waits();
    let read = &read;
    thread::scope(|scope| {
        for worker in 0..WORKERS {
            scope.spawn(move || {
                for (path, good) in seeds.iter().skip(worker).step_by(WORKERS) {
                    break_one(worker, path, good, extra, read);
                }
            });
        }
    });
}

fn break_one(worker: usize, path: &Path, good: &[u8], extra: &[&[u8]], read: impl Fn(&[u8])) {
    let rounds = number("DW_DAMAGE_ROUNDS").unwrap_or(ROUNDS);
    let start = number("DW_DAMAGE_SEED").unwrap_or(1);
    read(good);
    for round in start..start + rounds {
        // Never zero, where the generator would stay.
        let mut dice = Dice(round.wrapping_mul(0x9E37_79B9_7F4A_7C15) | 1);
        let bytes = damaged(good, extra, &mut dice);
        let what = format!("{} damaged in round {round}", path.display());
        let began = Instant::now();
        READING.lock().unwrap()[worker] = Some((began, what.clone(), bytes.clone()));
        let whole = catch_unwind(AssertUnwindSafe(|| read(&bytes))).is_ok();
        READING.lock().unwrap()[worker] = None;
        assert!(
            whole && began.elapsed() <= TOO_LONG,
            "{what}: {}",
            keep(&bytes).display()
        );
    }
}
