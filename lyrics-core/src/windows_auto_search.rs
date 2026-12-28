//! Shared metadata parsing, discovery query planning and ranking.
use once_cell::sync::Lazy as LazyLock;
use regex::Regex;
use std::collections::HashSet;
use strsim::{normalized_levenshtein, sorensen_dice};
use unicode_normalization::{char::is_combining_mark, UnicodeNormalization};
use unicode_script::{Script, UnicodeScript};

const MAX_TITLE_CHARS: usize = 300;
const AUTO_MAX_GAP: u32 = 2;
const NOISE: &[&str] = &[
    "official",
    "official audio",
    "official video",
    "official music video",
    "official mv",
    "full video song",
    "full song",
    "8d audio",
    "lyrics",
    "with lyrics",
    "lyrics video",
    "lyric video",
    "official lyric video",
    "official lyrics",
    "audio",
    "music video",
    "visualizer",
    "mv",
    "hd",
    "4k",
];
const EDITIONS: &[&str] = &[
    "live",
    "acoustic",
    "instrumental",
    "remix",
    "remaster",
    "remastered",
    "karaoke",
    "demo",
    "nightcore",
    "sped up",
    "slowed",
    "radio edit",
    "extended",
    "tv size",
    "movie ver",
    "movie version",
    "english version",
    "japanese version",
];

static BRACKETS: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"\(([^()]*)\)|\[([^\[\]]*)\]|【([^】]*)】|「([^」]*)」|『([^』]*)』").unwrap()
});
static SEPARATOR: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"\s+[-–—]\s+|[|/;:、・]").unwrap());
static DASH: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"\s+[-–—]\s+").unwrap());
static PIPE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"\s*\|\s*").unwrap());
static QUOTED_TITLE: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"^(.+?)\s*[「『]([^」』]+)[」』]\s*$").unwrap());
static QUOTE_BOUNDARY: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"([」』】》])([\p{L}\p{N}])").unwrap());
static VIDEO_WRAPPER: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"^(.+?)\s*[•·●・:：]\s*(.+)$").unwrap());

fn strip_video_wrapper(title: &str) -> &str {
    let Some(parts) = VIDEO_WRAPPER.captures(title) else {
        return title;
    };
    let label = words(parts.get(1).unwrap().as_str());
    let suffix = parts.get(2).unwrap().as_str();
    // Only discard a clearly generic description separated from the title.
    // A real title like "Sad Song", or "Japanese Breakfast: ..." is kept.
    let generic = label.len() >= 2
        && matches!(
            label.last().map(String::as_str),
            Some("song" | "music" | "lyrics" | "video")
        )
        && label.iter().all(|w| {
            matches!(
                w.as_str(),
                "japanese"
                    | "korean"
                    | "chinese"
                    | "thai"
                    | "hindi"
                    | "bengali"
                    | "bangla"
                    | "english"
                    | "spanish"
                    | "anime"
                    | "sad"
                    | "beautiful"
                    | "romantic"
                    | "love"
                    | "emotional"
                    | "best"
                    | "popular"
                    | "new"
                    | "song"
                    | "music"
                    | "lyrics"
                    | "video"
            )
        });
    if generic && words(suffix).iter().any(|w| meaningful(w)) {
        suffix.trim()
    } else {
        title
    }
}

static COVER: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"(?i)\b(?:covered|cover)\s+by[\s.:]+").unwrap());
static BY: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?i)\s+by[\s.:]+").unwrap());
static FEATURE: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"(?i)\s*(?:\(|\[)?\s*\b(?:feat(?:uring)?|ft)\.?\s+").unwrap());
static CREDIT_SEP: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"(?i)\s*(?:[,;:&×]|\s+(?:x|and|with|/)\s+)\s*").unwrap());
static DECOR_SUFFIX: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"(?i)\s+(?:with lyrics|lyrics video|lyrics|official (?:music )?video|official mv|official audio|full video song|full song|lyric video|visualizer|8d audio)\s*$").unwrap()
});
static UPLOADER_SUFFIX: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"(?i)(?:\s*[-–—]\s*topic|vevo)$").unwrap());
static ARTIST_TAG: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"\[[^\[\]]{1,32}\]").unwrap());

fn is_remaster_label(s: &str) -> bool {
    let mut words = s
        .split_whitespace()
        .filter(|s| !(s.len() == 4 && s.bytes().all(|b| b.is_ascii_digit())));
    matches!(words.next(), Some("remaster" | "remastered"))
        && words.all(|w| matches!(w, "edition" | "version" | "digital"))
}

fn is_cover_label(s: &str) -> bool {
    matches!(s, "cover" | "cover version")
}

fn recording_label(s: &str) -> Option<&'static str> {
    EDITIONS.iter().copied().find(|label| {
        !matches!(*label, "remaster" | "remastered")
            && (s == *label
                || s.strip_prefix(label).is_some_and(|tail| {
                    [
                        " at ", " from ", " version", " mix", " edit", " edition", " session",
                    ]
                    .iter()
                    .any(|mark| tail.starts_with(mark))
                }))
    })
}

fn bounded(s: &str) -> String {
    s.chars().take(MAX_TITLE_CHARS).nfkc().collect()
}

fn words(s: &str) -> Vec<String> {
    let mut out: Vec<String> = Vec::new();
    let mut token = String::new();
    let mut previous_script = None;
    let mut latin_base = false;
    for ch in bounded(s).nfd().flat_map(char::to_lowercase) {
        if matches!(ch, '\'' | '’') {
            continue;
        }
        if is_combining_mark(ch) && latin_base {
            continue;
        }
        if ch.is_alphanumeric() || is_combining_mark(ch) {
            // Keep Kana/Han together; split Latin from another letter script,
            // even with no visible space. Combining marks stay on their base.
            let script = ch.script();
            if !is_combining_mark(ch) {
                latin_base = script == Script::Latin;
            }
            let script = (!matches!(script, Script::Common | Script::Inherited))
                .then_some(script == Script::Latin);
            if previous_script.zip(script).is_some_and(|(a, b)| a != b) && !token.is_empty() {
                out.push(std::mem::take(&mut token));
            }
            previous_script = script.or(previous_script);
            if !token.is_empty() || !is_combining_mark(ch) {
                token.push(ch);
            }
        } else {
            if !token.is_empty() {
                out.push(std::mem::take(&mut token));
            }
            previous_script = None;
            latin_base = false;
        }
    }
    if !token.is_empty() {
        out.push(token);
    }
    out.into_iter().map(|token| token.nfc().collect()).collect()
}

fn key(s: &str) -> String {
    words(s).join(" ")
}
fn inner(c: &regex::Captures<'_>) -> String {
    (1..=5)
        .find_map(|i| c.get(i))
        .map_or(String::new(), |m| key(m.as_str()))
}
fn without_clutter(s: &str) -> String {
    // SMTC can transmit title text without the visual spacing YouTube shows:
    // Artist『Title』Official Music Video. Make the bracket a token boundary
    // so the normal suffix removal can uncover the quoted title.
    let spaced = QUOTE_BOUNDARY.replace_all(s, "${1} ${2}");
    let s = BRACKETS.replace_all(&spaced, |c: &regex::Captures<'_>| {
        let tag = inner(c);
        if NOISE.contains(&tag.as_str())
            || is_remaster_label(&tag)
            || is_cover_label(&tag)
            || recording_label(&tag).is_some()
        {
            " ".to_owned()
        } else {
            c[0].to_owned()
        }
    });
    let mut head = s.trim();
    while let Some(separator) = SEPARATOR.find_iter(head).last() {
        let tag = key(&head[separator.end()..]);
        if !NOISE.contains(&tag.as_str())
            && !is_remaster_label(&tag)
            && !is_cover_label(&tag)
            && recording_label(&tag).is_none()
        {
            break;
        }
        head = head[..separator.start()].trim_end();
    }
    // Keep the primary provider query clean too. Otherwise the unchanged
    // full-title entry can deduplicate the cleaner explicit-credit query.
    if let Some(suffix) = DECOR_SUFFIX.find(head) {
        let quoted = head[..suffix.start()].trim_end();
        if quoted.ends_with(['」', '』', '】', '》']) {
            return quoted.to_owned();
        }
    }
    head.to_owned()
}

fn meaningful(s: &str) -> bool {
    // Short native words/titles still get a query. Common Latin function words
    // do not get their own speculative query, but remain inside phrases.
    let count = s.chars().filter(|ch| ch.is_alphanumeric()).count();
    count > 0
        && (count >= 2 || !s.is_ascii())
        && !s.chars().all(|ch| ch.is_numeric())
        && !matches!(
            s,
            "a" | "an"
                | "and"
                | "the"
                | "at"
                | "for"
                | "in"
                | "on"
                | "of"
                | "by"
                | "to"
                | "ft"
                | "feat"
        )
        && !NOISE.contains(&s)
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum QueryKind {
    FullTitle,
    ExplicitCredit,
    InferredCredit,
    TitleAlias,
    Segment,
    AdjacentPair,
    Word,
}
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Query {
    pub text: String,
    pub kind: QueryKind,
}
#[derive(Default)]
struct Metadata {
    title: String,
    title_aliases: Vec<String>,
    lead: Vec<String>,
    collaborators: Vec<String>,
    cover: bool,
    cover_groups: Vec<Vec<String>>,
    bare_by: bool,
}

fn script_forms(s: &str) -> Vec<String> {
    let ts = words(s);
    let mut out = vec![ts.join(" ")];
    let classify = |w: &str| {
        w.chars()
            .find(|c| c.is_alphabetic())
            .map(|c| c.script() == Script::Latin)
    };
    let (mut run, mut prev) = (Vec::new(), None);
    for t in &ts {
        let script = classify(t).or(prev);
        if prev.zip(script).is_some_and(|(a, b)| a != b) && !run.is_empty() {
            out.push(run.join(" "));
            run.clear();
        }
        run.push(t.as_str());
        prev = script;
    }
    if !run.is_empty() {
        out.push(run.join(" "));
    }
    let mut seen = HashSet::new();
    out.retain(|s| !s.is_empty() && seen.insert(s.clone()));
    out
}

fn bilingual_aliases(s: &str) -> Vec<String> {
    let mut sides = DASH.split(s).map(str::trim);
    let (Some(left), Some(right), None) = (sides.next(), sides.next(), sides.next()) else {
        return Vec::new();
    };
    let script = |side: &str| {
        let mut scripts = side
            .chars()
            .filter(|c| c.is_alphabetic())
            .map(|c| c.script())
            .filter(|s| !matches!(s, Script::Common | Script::Inherited))
            .map(|s| s == Script::Latin);
        let first = scripts.next()?;
        scripts.all(|s| s == first).then_some(first)
    };
    if script(left).zip(script(right)).is_some_and(|(a, b)| a != b) {
        vec![key(left), key(right)]
    } else {
        Vec::new()
    }
}

fn credit_forms(s: &str) -> Vec<String> {
    let s = DECOR_SUFFIX.replace_all(s.trim(), "");
    CREDIT_SEP
        .split(&s)
        .flat_map(|credit| {
            let mut names = script_forms(credit);
            let untagged = ARTIST_TAG.replace_all(credit, "");
            if untagged != credit {
                names.extend(script_forms(&untagged));
            }
            names
        })
        .collect()
}

fn parse_with_by(s: &str, supplied_artist: &str, allow_by: bool) -> Metadata {
    let s = bounded(s);
    let cleaned = without_clutter(strip_video_wrapper(&s));
    let last_arrow = cleaned
        .rsplit(['→', '➜', '⇒'])
        .next()
        .unwrap_or(&cleaned)
        .trim();
    let mut m = Metadata {
        cover: BRACKETS
            .captures_iter(&s)
            .any(|c| is_cover_label(&inner(&c)))
            || DASH.split(&s).skip(1).any(|p| is_cover_label(&key(p))),
        ..Metadata::default()
    };
    let (mut head, credits) = if let Some(mark) = COVER.find(last_arrow) {
        m.cover = true;
        (&last_arrow[..mark.start()], Some(&last_arrow[mark.end()..]))
    } else if let Some(mark) = allow_by.then(|| BY.find(last_arrow)).flatten() {
        (&last_arrow[..mark.start()], Some(&last_arrow[mark.end()..]))
    } else {
        (last_arrow, None)
    };
    if let Some(credits) = credits {
        let credits = credits.split('|').next().unwrap_or("");
        let primary = FEATURE
            .find(credits)
            .map_or(credits, |ft| &credits[..ft.start()]);
        if m.cover {
            m.cover_groups = CREDIT_SEP
                .split(primary)
                .map(credit_forms)
                .filter(|aliases| !aliases.is_empty())
                .collect();
        }
        if let Some(ft) = FEATURE.find(credits) {
            m.lead = credit_forms(&credits[..ft.start()]);
            m.collaborators = credit_forms(&credits[ft.end()..]);
        } else {
            m.lead = credit_forms(credits);
        }
    } else if let Some(ft) = FEATURE.find(head) {
        m.collaborators = credit_forms(&head[ft.end()..]);
        head = &head[..ft.start()];
    }
    let supplied = UPLOADER_SUFFIX.replace_all(supplied_artist.trim(), "");
    // A dash does not tell us which side is the artist. Strip a side only when
    // it agrees with independent player artist metadata.
    if let Some((l, r)) = head.split_once(" | ") {
        if key(l) == key(&supplied) && !key(l).is_empty() {
            head = r;
        } else if key(r) == key(&supplied) && !key(r).is_empty() {
            head = l;
        }
    }
    if let Some((l, r)) = head.split_once(" - ") {
        if key(l) == key(&supplied) && !key(l).is_empty() {
            head = r;
        } else if key(r) == key(&supplied) && !key(r).is_empty() {
            head = l;
        }
    }
    if m.lead.is_empty() && !m.cover {
        m.lead = credit_forms(&supplied);
    }
    let head = head.trim_matches(|c: char| c.is_whitespace() || "|-–—:".contains(c));
    let head = DECOR_SUFFIX.replace_all(head, "");
    m.title = key(&head);
    // Avoid treating words on either side of a separator as bilingual aliases
    // for the entire title (they could be a medley or subtitle).
    m.title_aliases = if SEPARATOR.is_match(&head) {
        vec![m.title.clone()]
    } else {
        script_forms(&head)
    };
    // Providers sometimes name the same recording in two scripts separated
    // by a dash. Do not grant aliases for same-script subtitles or medleys.
    m.title_aliases.extend(bilingual_aliases(&head));
    m.title_aliases.retain(|s| !s.is_empty());
    m
}

pub(crate) fn has_cover_label(s: &str) -> bool {
    parse(s, "").cover
}

fn parse(s: &str, supplied_artist: &str) -> Metadata {
    parse_with_by(s, supplied_artist, false)
}

/// These are hypotheses, not overwrites of the player title or its artist.
/// An indexed candidate has to corroborate both fields to get credit.
fn hypotheses(raw: &str) -> Vec<Metadata> {
    if COVER.is_match(raw) {
        return Vec::new();
    }
    let cleaned = without_clutter(&bounded(raw));
    let head = cleaned.rsplit(['→', '➜', '⇒']).next().unwrap_or(&cleaned);
    let mut guesses = Vec::new();
    let mut push = |artist: &str, title: &str| {
        let mut hypothesis = parse(title, "");
        hypothesis.lead = credit_forms(artist);
        if !hypothesis.title.is_empty()
            && !hypothesis.lead.is_empty()
            && hypothesis.title != key(artist)
        {
            guesses.push(hypothesis);
        }
    };
    let pipe: Vec<_> = PIPE
        .split(head)
        .map(str::trim)
        .filter(|s| !key(s).is_empty())
        .take(8)
        .collect();
    if pipe.len() >= 2 {
        // For title | translation/album | artist, try the likely final credit
        // with the first two parts early. Also preserve the reverse and other
        // pairings in the full plan; the network budget still applies.
        let last = pipe[pipe.len() - 1];
        for &title in &pipe[..pipe.len() - 1] {
            push(last, title);
        }
        for &artist in &pipe[..pipe.len() - 1] {
            push(artist, last);
        }
        for (i, &artist) in pipe.iter().enumerate() {
            for (j, &title) in pipe.iter().enumerate() {
                if i != j && i + 1 != pipe.len() && j + 1 != pipe.len() {
                    push(artist, title);
                }
            }
        }
    }
    let head = pipe.first().copied().unwrap_or(head);
    let head = DECOR_SUFFIX.replace_all(head, "");
    if let Some(quoted) = QUOTED_TITLE.captures(&head) {
        push(&quoted[1], &quoted[2]);
    }
    let mut pieces = DASH.split(&head).map(str::trim);
    if let (Some(l), Some(r)) = (pieces.next(), pieces.next()) {
        for (artist, title) in [(l, r), (r, l)] {
            push(artist, title);
        }
    }
    if BY.is_match(&head) {
        let mut hypothesis = parse_with_by(&head, "", true);
        hypothesis.bare_by = !cleaned.contains(['→', '➜', '⇒']);
        if !hypothesis.title.is_empty() && !hypothesis.lead.is_empty() {
            guesses.push(hypothesis);
        }
    }
    let mut seen = HashSet::new();
    guesses.retain(|g| seen.insert((g.title.clone(), g.lead.clone())));
    guesses
}

/// Full title, parsed title, useful script aliases and explicit artist queries,
/// then each meaningful segment, adjacent pair, and individual token.
/// Nearby words remain in order. Queries never cross a separator or credit.
pub fn plan(player_title: &str, player_artist: &str) -> Vec<Query> {
    let m = parse(player_title, player_artist);
    let mut out = Vec::new();
    let mut seen = HashSet::new();
    let mut add = |s: &str, kind| {
        let s = key(s);
        if !s.is_empty() && seen.insert(s.clone()) {
            out.push(Query { text: s, kind });
        }
    };
    // Covers with explicit credits and recognized wrappers have authoritative
    // title boundaries. Don't send the video description as the main query.
    let raw = bounded(player_title);
    let unwrapped = strip_video_wrapper(&raw);
    if COVER.is_match(unwrapped) || unwrapped != raw {
        add(&m.title, QueryKind::FullTitle);
    } else {
        add(&without_clutter(unwrapped), QueryKind::FullTitle);
        add(&m.title, QueryKind::FullTitle);
    }
    for alias in &m.title_aliases {
        for name in m.lead.iter().chain(&m.collaborators) {
            add(&format!("{alias} {name}"), QueryKind::ExplicitCredit);
        }
    }
    for alias in &m.title_aliases {
        add(alias, QueryKind::TitleAlias);
    }
    for guess in hypotheses(player_title) {
        let latin_only = |s: &str| {
            s.chars().any(|c| c.script() == Script::Latin)
                && s.chars()
                    .filter(|c| c.is_alphabetic())
                    .all(|c| c.script() == Script::Latin)
        };
        // Prefer a clean romanized pair over both printed artist and title
        // spellings concatenated. Reserve bare fallback slots for both scripts.
        let latin_title = guess.title_aliases.iter().find(|s| latin_only(s));
        let latin_name = guess.lead.iter().find(|s| latin_only(s));
        let preferred = latin_title
            .zip(latin_name)
            .or_else(|| guess.title_aliases.first().zip(guess.lead.first()));
        if let Some((title, name)) = preferred {
            add(&format!("{name} {title}"), QueryKind::InferredCredit);
        }
        for alias in &guess.title_aliases {
            add(
                alias,
                if alias == &guess.title {
                    QueryKind::Segment
                } else {
                    QueryKind::TitleAlias
                },
            );
        }
    }
    // Recover each raw title segment without treating the uploader or credits
    // as song-title words. Parsed title offers preserved word order too.
    let cleaned = without_clutter(unwrapped);
    let tail = cleaned.rsplit(['→', '➜', '⇒']).next().unwrap_or(&cleaned);
    let tail = COVER
        .find(tail)
        .or_else(|| FEATURE.find(tail))
        .map_or(tail, |mark| &tail[..mark.start()]);
    for piece in SEPARATOR.split(tail) {
        let cleaned_piece = DECOR_SUFFIX.replace_all(piece.trim(), "");
        let terms = words(&cleaned_piece);
        let fragment = terms.join(" ");
        if m.lead.contains(&fragment) || !terms.iter().any(|w| meaningful(w)) {
            continue;
        }
        add(&fragment, QueryKind::Segment);
        for pair in terms.windows(2).filter(|p| p.iter().any(|w| meaningful(w))) {
            add(&pair.join(" "), QueryKind::AdjacentPair);
        }
        for word in terms.iter().filter(|w| meaningful(w)) {
            add(word, QueryKind::Word);
        }
    }
    out
}

/// Convenience wrapper matching the supplied snippet's signature.
pub fn queries(player_title: &str) -> Vec<String> {
    plan(player_title, "").into_iter().map(|q| q.text).collect()
}

/// Broader discovery for the Windows picker, never independent evidence for
/// auto-sync. Prefer tokens from a plausible song title over upload clutter.
pub(crate) fn picker_words(title: &str, artist: &str) -> Vec<String> {
    let main = parse(title, artist);
    let mut seen = HashSet::new();
    let possible_titles = hypotheses(title);
    let mut out = Vec::new();
    for source in possible_titles
        .iter()
        .take(1)
        .map(|m| m.title.as_str())
        .chain(std::iter::once(main.title.as_str()))
    {
        for word in words(source) {
            if meaningful(&word)
                && !matches!(
                    word.as_str(),
                    "video"
                        | "song"
                        | "music"
                        | "lyrics"
                        | "lyric"
                        | "full"
                        | "official"
                        | "audio"
                        | "mv"
                        | "remaster"
                        | "remastered"
                )
                && !main
                    .lead
                    .iter()
                    .chain(&main.collaborators)
                    .any(|s| words(s).contains(&word))
                && seen.insert(word.clone())
            {
                out.push(word);
            }
        }
    }
    out
}

pub(crate) fn matches_picker_word(tokens: &[String], candidate_title: &str) -> bool {
    let candidate_tokens = words(&parse(candidate_title, "").title);
    tokens.iter().any(|word| candidate_tokens.contains(word))
}

/// Per-provider budget: run the exact/credited stage first. Only spend the
/// next stage after scoring results; standalone fragment words never trigger
/// automatic network requests. A real one-word title/alias still does.
pub fn automatic_batches(player_title: &str, player_artist: &str) -> [Vec<Query>; 3] {
    let all = plan(player_title, player_artist);
    let primary: Vec<Query> = all
        .iter()
        .filter(|q| matches!(q.kind, QueryKind::FullTitle))
        .take(1)
        .cloned()
        .collect();
    let primary_text = primary.first().map(|q| q.text.as_str());
    let mut explicit: Vec<_> = all
        .iter()
        .filter(|q| q.kind == QueryKind::ExplicitCredit)
        .collect();
    // Mixed-script combinations with multiple forms of the same name
    // should not crowd out simple title-plus-artist searches.
    explicit.sort_by_key(|q| q.text.split_whitespace().count());
    let credits = all
        .iter()
        .filter(|q| q.kind == QueryKind::InferredCredit)
        .chain(explicit)
        .take(2)
        .cloned()
        .collect();
    let rest = all
        .iter()
        .filter(|q| q.kind == QueryKind::TitleAlias)
        .chain(
            all.iter()
                .filter(|q| matches!(q.kind, QueryKind::Segment | QueryKind::AdjacentPair)),
        )
        .filter(|q| Some(q.text.as_str()) != primary_text)
        .take(3)
        .cloned()
        .collect();
    [primary, credits, rest]
}

/// Do not stop at a high score alone. Only stop when exactly one timed result
/// meets the independent title, artist, edition, and duration gate.
pub fn continue_automatic_search(ranked: &[Hit]) -> bool {
    ranked
        .iter()
        .filter(|hit| hit.auto_eligible)
        .take(2)
        .count()
        != 1
}

fn token_match(x: &str, y: &str) -> f64 {
    if x == y {
        1.0
    } else if x.chars().count().min(y.chars().count()) >= 5 {
        let score = normalized_levenshtein(x, y);
        if score >= 0.8 {
            score
        } else {
            0.0
        }
    } else {
        0.0
    }
}

fn coverage(a: &[String], b: &[String]) -> f64 {
    let weight: usize = a.iter().map(|w| w.chars().count()).sum();
    if weight == 0 {
        return 0.0;
    }
    a.iter()
        .map(|x| b.iter().map(|y| token_match(x, y)).fold(0.0, f64::max) * x.chars().count() as f64)
        .sum::<f64>()
        / weight as f64
}

/// Review/manual helper from the supplied snippet: 0–100; order-independent.
pub fn score(q: &str, c: &str) -> f64 {
    let mut q = words(&without_clutter(q));
    let mut c = words(&without_clutter(c));
    if q.is_empty() || c.is_empty() {
        return 0.0;
    }
    let (f, r) = (coverage(&q, &c), coverage(&c, &q));
    let f1 = if f + r == 0.0 {
        0.0
    } else {
        2.0 * f * r / (f + r)
    };
    q.sort_unstable();
    c.sort_unstable();
    let (q, c) = (q.join(" "), c.join(" "));
    let chars = if q == c { 1.0 } else { sorensen_dice(&q, &c) };
    100.0 * (0.60 * f1 + 0.40 * chars)
}

#[derive(Debug, Clone)]
pub struct Song {
    pub title: String,
    pub artist: String,
    pub source: String,
}
pub fn rank(query: &str, songs: Vec<Song>, min: f64) -> Vec<(f64, Song)> {
    let mut out: Vec<_> = songs
        .into_iter()
        .map(|s| {
            let n = score(query, &s.title).max(score(query, &format!("{} {}", s.artist, s.title)));
            (n, s)
        })
        .filter(|(n, _)| *n >= min)
        .collect();
    out.sort_by(|a, b| b.0.total_cmp(&a.0));
    out
}

fn editions(raw: &str) -> HashSet<String> {
    let raw = bounded(raw);
    BRACKETS
        .captures_iter(&raw)
        .map(|c| inner(&c))
        .chain(SEPARATOR.split(&raw).skip(1).map(key))
        .filter_map(|s| recording_label(&s).map(str::to_owned))
        .collect()
}

#[derive(Debug, Clone, Copy)]
pub struct Hit {
    pub score: f64,
    pub auto_eligible: bool,
}
#[derive(Debug, Clone, Copy, Default)]
pub struct Timing {
    // Supply only after parsing the timed result. False by default. The app's
    // existing cue parser should check monotonic, playable timestamps.
    pub playable_cues: bool,
    pub declared_seconds: Option<u32>,
    pub last_cue_seconds: Option<f64>,
}

/// Pass the existing player control or a saved per-video setting, never a
/// ratio guessed from durations. Positive offset delays the cue (video intro).
#[derive(Debug, Clone, Copy)]
pub struct Alignment {
    pub speed: f64,
    pub offset_seconds: f64,
}

impl Alignment {
    pub fn cue_in_player(self, lyric_seconds: f64) -> Option<f64> {
        ((0.25..=4.0).contains(&self.speed)
            && self.offset_seconds.is_finite()
            && self.offset_seconds.abs() <= 120.0
            && lyric_seconds.is_finite())
        .then(|| lyric_seconds / self.speed + self.offset_seconds)
    }
}

/// Title > artist > timing (40/30/30). Fragments can discover candidates but
/// never authorize automatic sync by themselves. Unknown length does not
/// masquerade as a zero gap; collaborators never replace a known lead credit.
pub fn assess(
    player_title: &str,
    player_artist: &str,
    player_secs: Option<u32>,
    title: &str,
    artist: &str,
    candidate_secs: Option<u32>,
    timing: Timing,
) -> Hit {
    assess_with_alignment(
        player_title,
        player_artist,
        player_secs,
        title,
        artist,
        candidate_secs,
        timing,
        None,
    )
}

pub fn assess_with_alignment(
    player_title: &str,
    player_artist: &str,
    player_secs: Option<u32>,
    title: &str,
    artist: &str,
    candidate_secs: Option<u32>,
    timing: Timing,
    alignment: Option<Alignment>,
) -> Hit {
    let m = parse(player_title, player_artist);
    let c = parse(title, "");
    let intersects = |a: &[String], b: &[String]| a.iter().any(|x| b.contains(x));
    // Compare the candidate title as a whole to a player alias. Intersecting
    // arbitrary words or alias subsets from two mixed titles is not enough.
    let title_matches = |p: &Metadata| {
        (!c.title.is_empty() && p.title_aliases.contains(&c.title))
            || (!p.title.is_empty() && c.title_aliases.contains(&p.title))
    };
    let same_title = title_matches(&m);
    let credits = credit_forms(artist);
    let guesses = hypotheses(player_title);
    let inferred_match = !same_title
        && guesses
            .iter()
            .any(|guess| title_matches(guess) && intersects(&guess.lead, &credits));
    let inferred_safe = !same_title
        && guesses.iter().any(|guess| {
            title_matches(guess)
                && intersects(&guess.lead, &credits)
                && (!guess.bare_by || intersects(&guess.lead, &m.lead))
        });
    let fragment_exact = !c.title.is_empty()
        && (guesses.iter().any(title_matches)
            || plan(player_title, player_artist).iter().any(|q| {
                matches!(
                    q.kind,
                    QueryKind::Segment | QueryKind::AdjacentPair | QueryKind::Word
                ) && q.text == c.title
            }));
    let title_score = if m.title == c.title && same_title {
        1.0
    } else if same_title {
        0.96
    } else if inferred_match {
        0.94
    } else if fragment_exact {
        0.76
    } else {
        score(&m.title, &c.title) / 100.0
    };
    let lead = intersects(&m.lead, &credits) || inferred_match;
    let collaborator = intersects(&m.collaborators, &credits);
    let artist_score = if lead {
        1.0
    } else if collaborator {
        0.68
    } else {
        0.0
    };
    let player_secs = player_secs.filter(|&n| n > 0);
    let candidate_secs = candidate_secs.filter(|&n| n > 0);
    let declared = timing.declared_seconds.filter(|&n| n > 0);
    let raw_duration = declared.or(candidate_secs);
    let to_player = |t: f64| alignment.map_or(Some(t), |a| a.cue_in_player(t));
    let effective = raw_duration
        .and_then(|v| to_player(f64::from(v)))
        .filter(|v| *v > 0.0);
    let gap = player_secs
        .zip(effective)
        .map(|(a, b)| (f64::from(a) - b).abs());
    let time = gap.map_or(0.0, |n| (1.0 - n / 15.0).max(0.0));
    let contradictory = declared
        .zip(candidate_secs)
        .is_some_and(|(a, b)| a.abs_diff(b) > 3);
    let cues_fit = timing
        .last_cue_seconds
        .filter(|&s| {
            s.is_finite() && s > 0.0 && raw_duration.is_some_and(|len| s <= f64::from(len) + 2.0)
        })
        .and_then(to_player)
        .is_some_and(|s| {
            s > 0.0
                && player_secs
                    .zip(effective)
                    .is_some_and(|(a, b)| s <= f64::from(a).min(b) + 2.0)
        });
    let mut player_edits = editions(player_title);
    let candidate_edits = editions(title);
    // Only remove a declared speed label with an actual configured adjustment
    // in the correct direction. A cut, live recording, or language change is
    // never explained away by a speed or offset setting.
    if let Some(a) = alignment.filter(|a| a.cue_in_player(0.0).is_some()) {
        let speed_up = player_edits.contains("sped up") || player_edits.contains("nightcore");
        let slowed = player_edits.contains("slowed");
        if speed_up && !slowed && a.speed > 1.0 {
            player_edits.remove("sped up");
            player_edits.remove("nightcore");
        } else if slowed && !speed_up && a.speed < 1.0 {
            player_edits.remove("slowed");
        }
    }
    let compatible = player_edits == candidate_edits && c.cover == m.cover;
    // A cover credited to multiple performers may share a title and one
    // performer with a different recording. Keep those in the picker only.
    let cover_credits_match = !m.cover
        || m.cover_groups
            .iter()
            .all(|aliases| intersects(aliases, &credits));
    let auto_eligible = (same_title || inferred_safe)
        && lead
        && cover_credits_match
        && compatible
        && !contradictory
        && gap.is_some_and(|n| {
            n <= if inferred_match {
                1.0
            } else {
                f64::from(AUTO_MAX_GAP)
            }
        })
        && timing.playable_cues
        && cues_fit;
    let score = if !same_title && !inferred_match && !fragment_exact && title_score < 0.70 {
        0.0
    } else {
        100.0 * (0.40 * title_score + 0.30 * artist_score + 0.30 * time)
    };
    Hit {
        score,
        auto_eligible,
    }
}

pub fn score_song(
    player_title: &str,
    player_secs: u32,
    title: &str,
    artist: &str,
    secs: u32,
) -> f64 {
    assess(
        player_title,
        "",
        Some(player_secs),
        title,
        artist,
        Some(secs),
        Timing::default(),
    )
    .score
}

#[cfg(test)]
mod tests {
    use super::*;
    const BAKA: &str = "ばーか Baka - Covered by. Riria りりあ (ft. Alekun あれくん) Lyrics";
    const LILAS: &str =
        "「86 EIGHTY SIX」Part 2 Ending 2 → LilaS By SawanoHiroyuki[nZk]:Honoka Takahashi | Lyrics";
    fn timed(last: f64) -> Timing {
        Timing {
            playable_cues: true,
            last_cue_seconds: Some(last),
            ..Timing::default()
        }
    }

    #[test]
    fn artist_first_bilingual_title_gets_clean_queries_without_trusting_uploader() {
        let title = "あれくん Alekun - Baka ばーか | Lyrics";
        let batches = automatic_batches(title, "Artificial Vibes");
        assert!(batches[1].iter().any(|q| q.text == "alekun baka"));
        for alias in ["baka", "ばーか"] {
            assert!(batches[2].iter().any(|q| q.text == alias));
        }
        assert!(batches.iter().flatten().count() <= 6);
        let close = assess(
            title,
            "Artificial Vibes",
            Some(326),
            "Baka",
            "Alekun",
            Some(324),
            timed(315.0),
        );
        let exact = assess(
            title,
            "Artificial Vibes",
            Some(324),
            "ばーか",
            "あれくん",
            Some(324),
            timed(315.0),
        );
        let wrong = assess(
            title,
            "Artificial Vibes",
            Some(324),
            "Baka",
            "VMZ",
            Some(324),
            timed(315.0),
        );
        assert!(exact.auto_eligible && exact.score > wrong.score);
        assert!(close.score > wrong.score && !close.auto_eligible && !wrong.auto_eligible);
    }

    #[test]
    fn expanded_screenshot_titles_find_the_recording_without_trusting_the_uploader() {
        let cases = [
            (
                "অপরাধী | Oporadhi | Arman Alif | Official Music Video",
                "Uploader",
                "Oporadhi",
                "Arman Alif",
            ),
            (
                "অপরাধী | Oporadhi | Arman Alif | Official Music Video",
                "Uploader",
                "অপরাধী",
                "Arman Alif",
            ),
            (
                "Tum Hi Ho Full Video Song | Aashiqui 2 | Arijit Singh",
                "Uploader",
                "Tum Hi Ho",
                "Arijit Singh",
            ),
            (
                "Artist | Harbor Lights",
                "Uploader",
                "Harbor Lights",
                "Artist",
            ),
            (
                "Harbor Lights | Artist",
                "Uploader",
                "Harbor Lights",
                "Artist",
            ),
            (
                "YOASOBI 「アイドル」 Official Music Video",
                "Ayase / YOASOBI",
                "アイドル",
                "YOASOBI",
            ),
            ("Beyoncé - Halo", "Beyonce", "Halo", "Beyoncé"),
            (
                "Lemon 🍋 (Official MV)",
                "Kenshi Yonezu",
                "Lemon",
                "Kenshi Yonezu",
            ),
            (
                "Believer (8D Audio)",
                "Imagine Dragons",
                "Believer",
                "Imagine Dragons",
            ),
            ("AC/DC - Thunderstruck", "AC/DC", "Thunderstruck", "AC/DC"),
        ];
        for (video, player_artist, title, artist) in cases {
            let hit = assess(
                video,
                player_artist,
                Some(240),
                title,
                artist,
                Some(240),
                timed(224.0),
            );
            assert!(
                hit.score >= 90.0 && hit.auto_eligible,
                "{video} {title} {hit:?}"
            );
        }
        let batch = automatic_batches(cases[0].0, "Uploader");
        assert!(batch
            .iter()
            .flatten()
            .any(|q| q.text == "arman alif oporadhi"));
        let batch = automatic_batches(cases[2].0, "Uploader");
        assert!(batch
            .iter()
            .flatten()
            .any(|q| q.text == "arijit singh tum hi ho"));
        assert_ne!(key("গান"), key("গন"));
        assert_ne!(key("धुन"), key("धन"));
        assert_ne!(key("が"), key("か"));
    }

    #[test]
    fn live_cut_and_language_variants_stay_visible_without_auto_sync() {
        for (video, title) in [
            (
                "Someone Like You (Live at the Royal Albert Hall)",
                "Someone Like You",
            ),
            ("Unravel (TV Size)", "Unravel"),
            (
                "Nandemonaiya - movie ver.",
                "Nandemonaiya (English Version)",
            ),
        ] {
            let hit = assess(
                video,
                "Artist",
                Some(240),
                title,
                "Artist",
                Some(240),
                timed(230.0),
            );
            assert!(hit.score >= 70.0 && !hit.auto_eligible, "{video} {hit:?}");
        }
    }

    #[test]
    fn speed_and_intro_are_explicit_controls_not_a_guessed_ratio() {
        let a = Alignment {
            speed: 1.2,
            offset_seconds: 15.0,
        };
        assert_eq!(a.cue_in_player(60.0), Some(65.0));
        let without = assess(
            "Artist - Faded (Nightcore)",
            "Artist",
            Some(215),
            "Faded",
            "Artist",
            Some(240),
            timed(228.0),
        );
        let with = assess_with_alignment(
            "Artist - Faded (Nightcore)",
            "Artist",
            Some(215),
            "Faded",
            "Artist",
            Some(240),
            timed(228.0),
            Some(a),
        );
        let cut = assess_with_alignment(
            "Faded (TV Size)",
            "Artist",
            Some(215),
            "Faded",
            "Artist",
            Some(240),
            timed(228.0),
            Some(a),
        );
        assert!(!without.auto_eligible && without.score >= 70.0);
        assert!(with.auto_eligible);
        assert!(!cut.auto_eligible);
    }

    #[test]
    fn nandemonaiya_tries_both_dash_hypotheses_and_beats_uploader() {
        let video = "RADWIMPS - Nandemonaiya (lyrics) - [Kimi No Nawa]";
        let stages = automatic_batches(video, "Ren_music");
        let credits: Vec<_> = stages[1].iter().map(|q| q.text.as_str()).collect();
        assert_eq!(credits, ["radwimps nandemonaiya", "nandemonaiya radwimps"]);
        let right = assess(
            video,
            "Ren_music",
            Some(345),
            "Nandemonaiya",
            "RADWIMPS",
            Some(345),
            timed(335.0),
        );
        let uploader = assess(
            video,
            "Ren_music",
            Some(345),
            "Nandemonaiya",
            "Ren_music",
            Some(345),
            timed(335.0),
        );
        let wrong_runtime = assess(
            video,
            "Ren_music",
            Some(345),
            "Nandemonaiya",
            "RADWIMPS",
            Some(342),
            timed(335.0),
        );
        assert!(right.score > 90.0 && right.score > uploader.score && right.auto_eligible);
        assert!(!uploader.auto_eligible && !wrong_runtime.auto_eligible);
        assert!(continue_automatic_search(&[wrong_runtime]));
        assert!(!continue_automatic_search(&[right]));
    }

    #[test]
    fn stand_by_me_preserves_the_whole_title_and_rejects_an_uncorroborated_by_guess() {
        let batches = automatic_batches("Stand By Me", "Ben E. King");
        assert_eq!(batches[0][0].text, "stand by me");
        let whole = assess(
            "Stand By Me",
            "Ben E. King",
            Some(180),
            "Stand By Me",
            "Ben E. King",
            Some(180),
            timed(167.0),
        );
        let wrong = assess(
            "Stand By Me",
            "Ben E. King",
            Some(180),
            "Stand",
            "Me",
            Some(180),
            timed(167.0),
        );
        assert!(whole.auto_eligible && whole.score > wrong.score && !wrong.auto_eligible);
    }

    #[test]
    fn dated_remaster_is_same_base_title_but_still_checks_timing_and_edits() {
        for title in [
            "Yellow (2011 Remaster)",
            "Yellow [Remastered 2011]",
            "Yellow - 2011 Remaster",
        ] {
            assert_eq!(automatic_batches(title, "Coldplay")[0][0].text, "yellow");
            assert!(
                assess(
                    title,
                    "Coldplay",
                    Some(269),
                    "Yellow",
                    "Coldplay",
                    Some(269),
                    timed(259.0)
                )
                .auto_eligible
            );
            assert!(
                !assess(
                    title,
                    "Coldplay",
                    Some(269),
                    "Yellow",
                    "Coldplay",
                    Some(260),
                    timed(245.0)
                )
                .auto_eligible
            );
            assert!(
                !assess(
                    title,
                    "Coldplay",
                    Some(269),
                    "Yellow (Live)",
                    "Coldplay",
                    Some(269),
                    timed(259.0)
                )
                .auto_eligible
            );
        }
        assert_eq!(parse("1989", "Artist").title, "1989");
    }

    #[test]
    fn batches_are_bounded_and_preserve_bare_bilingual_titles() {
        let p = automatic_batches(BAKA, "Uploader");
        assert!(p.iter().flatten().count() <= 6);
        assert!(p.iter().flatten().all(|q| q.kind != QueryKind::Word));
        for item in ["ばーか", "baka"] {
            assert!(p.iter().flatten().any(|q| q.text == item), "{p:?}");
        }
        let title = "First Wave / Second Blue Moon / Three Other Things";
        let p = automatic_batches(title, "Artist");
        assert!(p.iter().flatten().count() <= 6);
        assert!(p.iter().flatten().all(|q| q.kind != QueryKind::Word));
        assert!(queries(title).contains(&"wave".to_string()));
    }
    #[test]
    fn baka_keeps_scripts_and_searches_explicit_credits_not_uploader() {
        let p = plan(BAKA, "Example Uploader");
        for q in ["baka", "ばーか", "baka riria", "baka alekun"] {
            assert!(p.iter().any(|x| x.text == q), "{q}: {p:?}");
        }
        assert!(!p.iter().any(|x| x.text == "baka example uploader"));
    }
    #[test]
    fn baka_collaborator_and_duration_prioritize_candidate_without_auto_attaching_it() {
        let collab = assess(
            BAKA,
            "Uploader",
            Some(330),
            "Baka",
            "Alekun",
            Some(324),
            timed(315.0),
        );
        let namesake = assess(
            BAKA,
            "Uploader",
            Some(330),
            "Baka",
            "VMZ",
            Some(230),
            timed(219.0),
        );
        let misleading = assess(
            BAKA,
            "Uploader",
            Some(330),
            "Baka",
            "VMZ",
            Some(330),
            timed(315.0),
        );
        let lead = assess(
            BAKA,
            "Uploader",
            Some(330),
            "ばーか (Cover)",
            "りりあ",
            Some(329),
            timed(315.0),
        );
        assert!(
            lead.score > collab.score
                && collab.score > namesake.score
                && collab.score > misleading.score
        );
        assert!(lead.auto_eligible);
        assert!(!collab.auto_eligible && !misleading.auto_eligible);
        let unmarked = assess(
            BAKA,
            "Uploader",
            Some(330),
            "ばーか",
            "りりあ",
            Some(330),
            timed(315.0),
        );
        assert!(!unmarked.auto_eligible);
    }
    #[test]
    fn lilas_still_works_without_a_title_override() {
        let p = queries(LILAS);
        assert!(p.contains(&"lilas".into()));
        let hit = assess(
            LILAS,
            "Unrelated Uploader",
            Some(263),
            "LiLaS",
            "SawanoHiroyuki",
            Some(263),
            timed(255.0),
        );
        assert!(hit.auto_eligible && hit.score > 90.0);
    }
    #[test]
    fn preserves_marks_and_tries_pairs_in_every_segment() {
        assert_eq!(key("  বাংলা\u{a0}গান । नई धुन  "), "বাংলা গান नई धुन");
        let p = queries("নীল আকাশ / River Runs Deep | (Official Video)");
        for q in [
            "নীল আকাশ",
            "river runs",
            "runs deep",
            "river",
            "runs",
            "deep",
        ] {
            assert!(p.contains(&q.into()), "{q}: {p:?}");
        }
        assert!(!p.contains(&"আকাশ river".into()));
    }
    #[test]
    fn no_automatic_match_for_length_conflict_bad_cues_or_unrelated_title() {
        for timing in [
            Timing::default(),
            timed(400.0),
            Timing {
                declared_seconds: Some(290),
                ..timed(280.0)
            },
        ] {
            assert!(
                !assess(
                    BAKA,
                    "Uploader",
                    Some(330),
                    "Baka",
                    "Riria",
                    Some(330),
                    timing
                )
                .auto_eligible
            );
        }
        assert!(!assess(BAKA, "Uploader", None, "Baka", "Riria", None, timed(310.0)).auto_eligible);
        assert!(
            !assess(
                BAKA,
                "Uploader",
                Some(330),
                "Baka (Live)",
                "Riria",
                Some(330),
                timed(320.0)
            )
            .auto_eligible
        );
        assert!(
            !assess(
                "A Deep Blue River",
                "Band",
                Some(150),
                "River",
                "Band",
                Some(150),
                timed(140.0)
            )
            .auto_eligible
        );
        assert_eq!(score("", ""), 0.0);
    }
}
