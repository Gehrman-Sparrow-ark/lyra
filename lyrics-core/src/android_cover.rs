//! Local Android artwork-cache naming. Remote cover lookup is not supported.
use super::{catalog_key, display_id, track_label, Song};
use regex::Regex;
use sha2::{Digest, Sha256};
use std::sync::LazyLock;
use unicode_normalization::UnicodeNormalization;

static SPACE: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"[ \t\r\n\x0b\x0c]+").unwrap());

fn norm(v: &str) -> String {
    SPACE
        .replace_all(&v.nfkc().collect::<String>().trim().to_lowercase(), " ")
        .into_owned()
}
fn blank(v: &str) -> bool {
    v.trim().is_empty()
}

pub(super) fn cache_name(song: &Song, embedded: bool) -> String {
    let id = if blank(&song.catalog_id) {
        display_id(&catalog_key(song, &track_label(song)))
    } else {
        song.catalog_id.clone()
    };
    format!(
        "{}{:x}.jpg",
        if embedded { "file-" } else { "" },
        Sha256::digest(format!("{id}\0{}", norm(&song.album)).as_bytes())
    )
}
