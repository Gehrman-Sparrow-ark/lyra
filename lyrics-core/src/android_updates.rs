//! Android public GitHub release discovery, without APK auto-download or installation.
use regex::Regex;
use reqwest::{header::ACCEPT, Client};
use serde_json::Value;
use std::{collections::HashSet, sync::LazyLock, time::Duration};
const OWNER: &str = "Gehrman-Sparrow-ark";
const ID: &str = "1466455542";
const SLUGS: [&str; 2] = ["lyrics-widget", "lyra"];
const MAX_BYTES: usize = 2 * 1024 * 1024;
const UPSTREAM: &str = "Couldn’t check GitHub releases.";
const FEED: &str = "GitHub release feed is unavailable.";
static TAG: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"^android-v([0-9]{1,5})\.([0-9]{1,5})\.([0-9]{1,5})$").unwrap());
static ENTRY: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"<id>tag:github\.com,2008:Repository/[0-9]+/(android-v[0-9]{1,5}\.[0-9]{1,5}\.[0-9]{1,5})</id>").unwrap()
});
static CLIENT: LazyLock<Option<Client>> = LazyLock::new(|| {
    Client::builder()
        .user_agent("Lyra-Android")
        .redirect(reqwest::redirect::Policy::none())
        .connect_timeout(Duration::from_secs(9))
        .timeout(Duration::from_secs(12))
        .build()
        .ok()
});

pub(super) fn version(tag: &str) -> Option<u64> {
    let m = TAG.captures(tag)?;
    (1..=3).try_fold(0, |v, i| m[i].parse::<u64>().ok().map(|n| v * 100_000 + n))
}
pub(super) fn feed_tags(xml: &str) -> Result<Vec<&str>, &'static str> {
    if !xml.contains("<feed") || !xml.contains("</feed>") {
        return Err(FEED);
    }
    let mut seen = HashSet::new();
    Ok(ENTRY
        .captures_iter(xml)
        .filter_map(|m| m.get(1).map(|m| m.as_str()))
        .filter(|tag| seen.insert(*tag))
        .collect())
}
pub(super) fn newer<'a>(
    tags: impl IntoIterator<Item = &'a str>,
    current: &str,
) -> Result<Vec<&'a str>, &'static str> {
    let installed = version(&format!(
        "android-v{}",
        current.split('-').next().unwrap_or("")
    ))
    .ok_or("Unknown app version.")?;
    let mut usable: Vec<_> = tags
        .into_iter()
        .filter_map(|t| version(t).filter(|&v| v > installed).map(|v| (v, t)))
        .collect();
    usable.sort_by_key(|&(v, _)| std::cmp::Reverse(v));
    let mut seen = HashSet::new();
    Ok(usable
        .into_iter()
        .filter_map(|(_, t)| seen.insert(t).then_some(t))
        .collect())
}
fn release_index(slug: &str) -> String {
    format!("https://github.com/{OWNER}/{slug}/releases")
}
fn approved_url(tag: &str, url: &str) -> bool {
    version(tag).is_some()
        && SLUGS
            .into_iter()
            .any(|slug| url == format!("{}/tag/{tag}", release_index(slug)))
}
fn api_pick<'a>(
    json: &'a Value,
    current: &str,
) -> Result<Option<(&'a str, &'a str)>, &'static str> {
    let rows = json.as_array().ok_or(UPSTREAM)?;
    let eligible: Vec<_> = rows
        .iter()
        .filter(|r| r["draft"] != true && r["prerelease"] != true)
        .filter(|r| {
            r["assets"].as_array().is_some_and(|a| {
                a.iter().any(|row| {
                    row["name"]
                        .as_str()
                        .is_some_and(|s| s.to_ascii_lowercase().ends_with(".apk"))
                })
            })
        })
        .filter_map(|r| {
            let tag = r["tag_name"].as_str()?;
            let url = r["html_url"].as_str()?;
            approved_url(tag, url).then_some((tag, url))
        })
        .collect();
    let Some(tag) = newer(eligible.iter().map(|(tag, _)| *tag), current)?
        .into_iter()
        .next()
    else {
        return Ok(None);
    };
    Ok(eligible.into_iter().rev().find(|(t, _)| *t == tag))
}
async fn fetch(url: &str, accept: &str) -> Result<Vec<u8>, &'static str> {
    let mut res = CLIENT
        .as_ref()
        .ok_or(UPSTREAM)?
        .get(url)
        .header(ACCEPT, accept)
        .send()
        .await
        .map_err(|_| UPSTREAM)?;
    if res.status().as_u16() != 200 || res.content_length().is_some_and(|n| n > MAX_BYTES as u64) {
        return Err(UPSTREAM);
    }
    let mut out = Vec::new();
    while let Some(bytes) = res.chunk().await.map_err(|_| UPSTREAM)? {
        if out.len().saturating_add(bytes.len()) > MAX_BYTES {
            return Err(UPSTREAM);
        }
        out.extend_from_slice(&bytes);
    }
    Ok(out)
}
fn has_apk(html: &str, slug: &str, tag: &str) -> bool {
    let prefix = regex::escape(&format!("/{OWNER}/{slug}/releases/download/{tag}/"));
    Regex::new(&format!(r#"(?i)href=["']{prefix}[^"']+\.apk["']"#)).is_ok_and(|r| r.is_match(html))
}
async fn feed_release(current: &str, slug: &str) -> Result<Option<(String, String)>, &'static str> {
    let index = release_index(slug);
    let feed = fetch(&format!("{index}.atom"), "application/atom+xml").await?;
    let feed = String::from_utf8_lossy(&feed);
    for tag in newer(feed_tags(&feed)?, current)?.into_iter().take(4) {
        let html = fetch(&format!("{index}/expanded_assets/{tag}"), "text/html").await?;
        if has_apk(&String::from_utf8_lossy(&html), slug, tag) {
            return Ok(Some((tag.to_owned(), format!("{index}/tag/{tag}"))));
        }
    }
    Ok(None)
}
pub(super) async fn check(current: &str) -> Result<Option<(String, String)>, &'static str> {
    let strip =
        |(tag, url): (String, String)| (tag.trim_start_matches("android-v").to_owned(), url);
    let api = format!("https://api.github.com/repositories/{ID}/releases?per_page=30");
    if let Ok(document) = fetch(&api, "application/vnd.github+json").await {
        if let Ok(json) = serde_json::from_slice::<Value>(&document) {
            if let Ok(pick) = api_pick(&json, current) {
                return Ok(pick.map(|(t, u)| strip((t.to_owned(), u.to_owned()))));
            }
        }
    }
    let mut last = UPSTREAM;
    for slug in SLUGS {
        match feed_release(current, slug).await {
            Ok(release) => return Ok(release.map(strip)),
            Err(reason) => last = reason,
        }
    }
    Err(last)
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;
    #[test]
    fn picks_only_signed_off_repository_releases_with_apk() {
        let t = "android-v1.2.0";
        let link = format!("{}/tag/{t}", release_index("lyra"));
        let rows = json!([
            {"tag_name":"android-v9.9.9","html_url":"https://fake.example","assets":[{"name":"bad.apk"}]},
            {"tag_name":"android-v3.0.0","html_url":format!("{}/tag/android-v3.0.0",release_index("lyra")),
                "prerelease":true,"assets":[{"name":"test.apk"}]},
            {"tag_name":t,"html_url":link,"assets":[{"name":"test.APK"}]}
        ]);
        assert_eq!(
            api_pick(&rows, "1.1.3-qa").unwrap(),
            Some((t, link.as_str()))
        );
        assert_eq!(api_pick(&rows, "1.2.0").unwrap(), None);
        assert!(api_pick(&rows, "v1.2.0").is_err());
    }
    #[test]
    fn feed_discards_non_android_and_validates_asset_path() {
        assert_eq!(
            feed_tags("<feed><id>tag:github.com,2008:Repository/12/android-v1.2.0</id></feed>")
                .unwrap(),
            vec!["android-v1.2.0"]
        );
        assert!(has_apk(
            &format!("<a href='/{OWNER}/lyra/releases/download/android-v1.2.0/Lyra.apk'>"),
            "lyra",
            "android-v1.2.0"
        ));
        assert!(!has_apk(
            "<a href='/evil/lyra/releases/download/android-v1.2.0/Lyra.apk'>",
            "lyra",
            "android-v1.2.0"
        ));
    }
}
