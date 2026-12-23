//! MusicBrainz and Cover Art Archive policy and transport, shared with the Android OS adapter.
use super::{artwork_title, catalog_key, display_id, track_label, Song};
use regex::Regex;
use reqwest::{
    header::{CONTENT_TYPE, LOCATION},
    Client, Url,
};
use serde_json::Value;
use sha2::{Digest, Sha256};
use std::{collections::HashSet, sync::LazyLock, time::Duration};
use tokio::time::{sleep, Instant};
use unicode_normalization::UnicodeNormalization;

const MAX_BYTES: usize = 2 * 1024 * 1024;
static MBID: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"(?i)^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$").unwrap());
static SPACE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"[ \t\r\n\x0b\x0c]+").unwrap());
static CLIENT: LazyLock<Option<Client>> = LazyLock::new(|| {
    Client::builder()
        .user_agent("Lyra/1.1.3 (https://github.com/Gehrman-Sparrow-ark/lyra)")
        .redirect(reqwest::redirect::Policy::none())
        .connect_timeout(Duration::from_millis(4500))
        .timeout(Duration::from_secs(9))
        .build()
        .ok()
});
static LAST_SEARCH: tokio::sync::Mutex<Option<Instant>> = tokio::sync::Mutex::const_new(None);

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

fn allowed(url: &Url, artwork: bool) -> bool {
    if url.scheme() != "https"
        || !url.username().is_empty()
        || url.password().is_some()
        || url.port().is_some_and(|x| x != 443)
    {
        return false;
    }
    if artwork {
        url.host_str().is_some_and(|host| {
            host == "coverartarchive.org" || host == "archive.org" || host.ends_with(".archive.org")
        })
    } else {
        url.host_str() == Some("musicbrainz.org")
    }
}

pub(super) const NETWORK_ERROR: &str = "Cover response failed.";
pub(super) const RATE_LIMITED: &str = "The artwork metadata provider is unavailable.";
pub(super) const BOUNDED: &str = "Cover response too large.";

async fn request(mut url: Url, artwork: bool) -> Result<Option<Vec<u8>>, &'static str> {
    let client = CLIENT.as_ref().ok_or(NETWORK_ERROR)?;
    for _ in 0..5 {
        if !allowed(&url, artwork) {
            return Ok(None);
        }
        let mut res = client
            .get(url.clone())
            .send()
            .await
            .map_err(|_| NETWORK_ERROR)?;
        match res.status().as_u16() {
            301 | 302 | 303 | 307 | 308 if artwork => {
                let next = res
                    .headers()
                    .get(LOCATION)
                    .and_then(|v| v.to_str().ok())
                    .and_then(|v| url.join(v).ok());
                let Some(mut next) = next else {
                    return Ok(None);
                };
                // Cover Art Archive sometimes links to an HTTPS-capable mirror with an HTTP URL.
                // Never contact it without HTTPS and exact allowlist checks.
                if next.scheme() == "http"
                    && next.port().is_none()
                    && next.set_scheme("https").is_err()
                {
                    return Ok(None);
                }
                url = next;
            }
            200 => {
                if res.content_length().is_some_and(|n| n > MAX_BYTES as u64) {
                    return Err(BOUNDED);
                }
                if artwork
                    && !res
                        .headers()
                        .get(CONTENT_TYPE)
                        .and_then(|v| v.to_str().ok())
                        .is_some_and(|t| t.starts_with("image/"))
                {
                    return Ok(None);
                }
                let mut bytes = Vec::new();
                while let Some(chunk) = res.chunk().await.map_err(|_| NETWORK_ERROR)? {
                    if bytes.len().saturating_add(chunk.len()) > MAX_BYTES {
                        return Err(BOUNDED);
                    }
                    bytes.extend_from_slice(&chunk);
                }
                return Ok(Some(bytes));
            }
            403 | 429 | 503 if !artwork => return Err(RATE_LIMITED),
            403 | 429 | 503 => return Err(NETWORK_ERROR),
            _ => return Ok(None),
        }
    }
    Ok(None)
}

fn query_quote(v: &str) -> String {
    let mut limited = String::new();
    let mut units = 0;
    for ch in v.chars() {
        units += ch.len_utf16();
        if units > 180 {
            break;
        }
        if ch == '\\' || ch == '"' {
            limited.push('\\');
        }
        limited.push(ch);
    }
    format!("\"{limited}\"")
}

async fn search(entity: &str, query: &str) -> Result<Option<Value>, &'static str> {
    // Serialize request starts, without holding the lock while a server responds.
    {
        let mut last = LAST_SEARCH.lock().await;
        if let Some(last) = *last {
            let delay = Duration::from_millis(1100).saturating_sub(last.elapsed());
            if !delay.is_zero() {
                sleep(delay).await;
            }
        }
        *last = Some(Instant::now());
    }
    let mut url =
        Url::parse(&format!("https://musicbrainz.org/ws/2/{entity}")).map_err(|_| NETWORK_ERROR)?;
    url.query_pairs_mut()
        .append_pair("fmt", "json")
        .append_pair("limit", "12")
        .append_pair("query", query);
    match request(url, false).await? {
        Some(bytes) => Ok(serde_json::from_slice(&bytes).ok()),
        None => Ok(None),
    }
}
fn cred(record: &Value) -> Option<String> {
    Some(
        record["artist-credit"]
            .as_array()?
            .iter()
            .map(|v| {
                format!(
                    "{}{}",
                    v["name"].as_str().unwrap_or(""),
                    v["joinphrase"].as_str().unwrap_or("")
                )
            })
            .collect(),
    )
}
fn candidate_releases(song: &Song, records: &Value) -> Vec<String> {
    let title = norm(&artwork_title(&song.title));
    let artist = norm(&song.artist);
    let album = norm(&song.album);
    let mut seen = HashSet::new();
    let mut albums = HashSet::new();
    let mut out = Vec::new();
    for record in records["recordings"].as_array().into_iter().flatten() {
        if !record["title"].as_str().is_some_and(|v| norm(v) == title)
            || !cred(record).is_some_and(|c| norm(&c) == artist)
        {
            continue;
        }
        for release in record["releases"].as_array().into_iter().flatten() {
            let id = release["id"].as_str().unwrap_or_default();
            let name = norm(release["title"].as_str().unwrap_or_default());
            if name.is_empty() || !MBID.is_match(id) || (!album.is_empty() && name != album) {
                continue;
            }
            albums.insert(name);
            if seen.insert(id) && out.len() < 2 {
                out.push(id.to_owned());
            }
        }
    }
    if album.is_empty() && albums.len() > 1 {
        Vec::new()
    } else {
        out
    }
}
fn matching_group(song: &Song, records: &Value) -> Option<String> {
    let album = norm(&song.album);
    let artist = norm(&song.artist);
    let matches: HashSet<_> = records["release-groups"]
        .as_array()?
        .iter()
        .filter(|r| {
            r["title"].as_str().is_some_and(|v| norm(v) == album)
                && cred(r).is_some_and(|a| norm(&a) == artist)
        })
        .filter_map(|r| r["id"].as_str())
        .filter(|id| MBID.is_match(id))
        .collect();
    if matches.len() != 1 {
        return None;
    }
    matches.into_iter().next().map(str::to_owned)
}

pub(super) async fn releases(song: &Song) -> Result<Vec<String>, &'static str> {
    let query = format!(
        "recording:{} AND artist:{}{}",
        query_quote(&artwork_title(&song.title)),
        query_quote(&song.artist),
        if blank(&song.album) {
            String::new()
        } else {
            format!(" AND release:{}", query_quote(&song.album))
        }
    );
    Ok(search("recording", &query)
        .await?
        .map_or_else(Vec::new, |records| candidate_releases(song, &records)))
}
pub(super) async fn image(id: &str, group: bool) -> Result<Option<Vec<u8>>, &'static str> {
    if !MBID.is_match(id) {
        return Ok(None);
    }
    let kind = if group { "release-group" } else { "release" };
    let url = Url::parse(&format!(
        "https://coverartarchive.org/{kind}/{id}/front-500"
    ))
    .map_err(|_| NETWORK_ERROR)?;
    request(url, true).await
}
pub(super) async fn album_image(song: &Song) -> Result<Option<Vec<u8>>, &'static str> {
    let query = format!(
        "releasegroup:{} AND artist:{}",
        query_quote(&song.album),
        query_quote(&song.artist)
    );
    let Some(id) = search("release-group", &query)
        .await?
        .and_then(|records| matching_group(song, &records))
    else {
        return Ok(None);
    };
    image(&id, true).await
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;
    #[test]
    fn matches_exact_album_artist_and_title_without_guessing_unknown_album() {
        let mut song = Song {
            title: "Song (Official Video)".into(),
            artist: "Artist".into(),
            ..Song::default()
        };
        let one = "01234567-1234-5678-9012-123456789012";
        let two = "abcdef01-1234-5678-9012-123456789012";
        let v = json!({"recordings":[{"title":"Song","artist-credit":[{"name":"Artist"}],
            "releases":[{"id":one,"title":"Album A"},{"id":two,"title":"Album B"}]}]});
        assert!(candidate_releases(&song, &v).is_empty());
        song.album = "Album A".into();
        assert_eq!(candidate_releases(&song, &v), vec![one]);
        song.artist = "Another artist".into();
        assert!(candidate_releases(&song, &v).is_empty());
    }
    #[test]
    fn allowlist_is_https_exact_and_rejects_explicit_nonstandard_ports() {
        assert!(allowed(
            &Url::parse("https://ia123.us.archive.org/a.jpg").unwrap(),
            true
        ));
        assert!(!allowed(
            &Url::parse("https://archive.org.evil.test/a.jpg").unwrap(),
            true
        ));
        assert!(!allowed(
            &Url::parse("https://musicbrainz.org:555/a").unwrap(),
            false
        ));
        assert!(!allowed(
            &Url::parse("https://user@coverartarchive.org/a.jpg").unwrap(),
            true
        ));
        assert!(!allowed(
            &Url::parse("http://archive.org/a.jpg").unwrap(),
            true
        ));
    }
}
