use thiserror::Error;

/// Errors from loading the prompt catalog or rendering a prompt.
#[derive(Debug, Error)]
pub enum VoiceError {
    #[error("locale tag `{0}` is not valid")]
    BadLocaleTag(&'static str),
    #[error("the prompt file for `{locale}` has {count} syntax errors")]
    BadCatalog { locale: &'static str, count: usize },
    #[error("message `{key}` is missing or cannot be rendered in `{locale}`")]
    Message {
        key: &'static str,
        locale: &'static str,
    },
}
