//! The only shared state of the core: the app calls from several threads.
#![expect(
    clippy::disallowed_types,
    reason = "the calls of the app come from several threads, so what they change is locked here"
)]

use std::sync::{Mutex, MutexGuard, PoisonError};

pub(crate) struct Locked<T>(Mutex<T>);

impl<T> Locked<T> {
    pub(crate) const fn new(value: T) -> Self {
        Self(Mutex::new(value))
    }

    /// A panic in another call must not take guidance down with it: the value is still the last
    /// consistent one that was written, so it goes on being used.
    pub(crate) fn lock(&self) -> MutexGuard<'_, T> {
        self.0.lock().unwrap_or_else(PoisonError::into_inner)
    }
}
