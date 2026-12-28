//! Shared Windows and Android Auto driver. Typed search keeps its existing path.
use super::*;
use crate::auto_metadata::{self as v3, Alignment, Hit, Timing};
use std::future::Future;

const PICKER_MIN: f64 = 0.36;
const BODY_LIMIT_PER_TERM: usize = 4;
const MAX_SINGLE_WORD_PROBES: usize = 3;
const PICKER_TARGET: usize = 5;
const V3_WALL_LIMIT: Duration = Duration::from_secs(30);
const STAGE_LIMIT: Duration = Duration::from_secs(8);

fn seconds(s: f64) -> Option<u32> {
    (s.is_finite() && (1.0..=MAX_TIME).contains(&s)).then(|| s.round() as u32)
}

fn cache_key(r: &Request, speed: u32) -> String {
    // Don't accept old ranking decisions or re-use a different speed's result.
    serde_json::json!(["auto-picker-v3.6", r.android, speed, super::cache_key(r)]).to_string()
}

fn hit(r: &Request, speed: u32, c: &Candidate, cues: Option<CueEvidence>) -> Hit {
    let timing = cues.map_or_else(Timing::default, |e| Timing {
        playable_cues: e.valid,
        declared_seconds: seconds(e.length),
        last_cue_seconds: Some(e.last),
    });
    let alignment = (speed != 100).then_some(Alignment {
        speed: f64::from(speed) / 100.0,
        // Saved LRC offset is already reflected by cue_evidence. No UI
        // offset is guessed or baked into a hit; rendering is unchanged.
        offset_seconds: 0.0,
    });
    v3::assess_with_alignment(
        &r.title,
        &r.artist,
        seconds(r.duration),
        &c.title,
        &c.artist,
        seconds(c.duration),
        timing,
        alignment,
    )
}

fn word_picker_score(r: &Request, words: &[String], c: &Candidate) -> f64 {
    // Whole-word matches only, e.g. Baka, not Bakari. Runtime can order weak
    // results, but this score cannot qualify them for automatic syncing.
    if !v3::matches_picker_word(words, &c.title) {
        return 0.0;
    }
    let timing = (1.0 - duration_distance(c, r) / 40.0).max(0.0);
    0.37 + 0.025 * timing
}

fn metadata_score(
    r: &Request,
    speed: u32,
    existing: &[AutoTerm],
    words: &[String],
    c: &Candidate,
) -> f64 {
    let direct = (hit(r, speed, c, None).score / 100.0).max(word_picker_score(r, words, c));
    if cross_script_title(r, existing, c).is_some() {
        direct.max(0.59)
    } else {
        direct
    }
}

fn picker_score(relevance: f64) -> f64 {
    // Keep original ordering in the picker-only score band. Clamping every
    // high but unverified result to 0.53 erased title and artist evidence and
    // let a nearly equal runtime put an unrelated song first.
    PICKER_MIN + 0.18 * ((relevance - PICKER_MIN) / (1.0 - PICKER_MIN)).clamp(0.0, 1.0)
}

fn rank(r: &Request, speed: u32, existing: &[AutoTerm], cands: &mut Vec<Candidate>) {
    let words = v3::picker_words(&r.title, &r.artist);
    cands.retain_mut(|c| {
        if c.title.trim().is_empty() {
            return false;
        }
        if !good_time(c.duration) {
            c.duration = 0.0;
        }
        let evidence = cue_evidence(&c.lrc);
        if !evidence.valid {
            return false;
        }
        let verdict = hit(r, speed, c, Some(evidence));
        // These existing exact adapters can copy request metadata into an
        // incomplete response. Such a response is useful in the picker, but
        // is not independent evidence that the recording matches.
        let independent = matches!(c.source.as_str(), "LRCLIB" | "NetEase" | "KuGou");
        let mut eligible = verdict.auto_eligible && independent;
        let duration = if evidence.length > 0.0 {
            evidence.length
        } else {
            c.duration
        };
        let mut points = (verdict.score / 100.0).max(word_picker_score(r, &words, c));
        // Keep the existing verified/strict native-script linkage, never a
        // song-specific bypass of performer, duration, or timestamp checks.
        if speed == 100 && independent && cross_script_title(r, existing, c).is_some() {
            let scored = expanded_score(r, &lookup_pairs(r), existing, c, Some(evidence));
            eligible |= !v3::has_cover_label(&r.title)
                && scored >= 0.86
                && duration > 0.0
                && (duration - r.duration).abs() <= 2.0
                && evidence.last <= duration + 2.0;
            points = points.max(scored);
        }
        if let Some(choice) = video_picker_score(r, existing, c, duration) {
            points = points.max(choice);
        }
        if points < PICKER_MIN {
            return false;
        }
        c.score = if eligible {
            points.max(AUTO)
        } else {
            picker_score(points)
        };
        true
    });
    sort(cands, r);
    dedup_lyrics(cands);
}

fn batches(r: &Request, existing: &[AutoTerm]) -> Vec<Vec<String>> {
    let mut plan = v3::automatic_batches(&r.title, &r.artist)
        .map(|x| x.into_iter().map(|q| q.text).collect::<Vec<_>>())
        .to_vec();
    // Reserve fallback space for recording-aware native aliases (including
    // those already available before V3). Add a separate bounded word fallback.
    let mut fallback = existing
        .iter()
        .filter(|t| {
            matches!(
                t.kind,
                TermKind::NativeAlias | TermKind::VideoTitle | TermKind::ArtistIndex
            )
        })
        .map(|t| t.title.clone())
        .collect::<Vec<_>>();
    fallback.append(&mut plan[2]);
    plan[2] = fallback;
    plan.push(v3::picker_words(&r.title, &r.artist));
    let mut seen = HashSet::new();
    for (i, batch) in plan.iter_mut().enumerate() {
        let mut accepted = 0;
        let limit = [1, 2, 3, MAX_SINGLE_WORD_PROBES][i];
        batch.retain(|s| {
            let keep = accepted < limit && !s.trim().is_empty() && seen.insert(norm(s));
            accepted += usize::from(keep);
            keep
        });
    }
    plan
}

fn confident(cands: &[Candidate]) -> bool {
    let hits = cands
        .iter()
        .map(|c| Hit {
            score: c.score,
            auto_eligible: c.score >= AUTO,
        })
        .collect::<Vec<_>>();
    !v3::continue_automatic_search(&hits)
}

async fn staged<F, Fut>(
    r: &Request,
    speed: u32,
    existing: &[AutoTerm],
    mut out: SearchResult,
    fetch: F,
) -> SearchResult
where
    F: Fn(Vec<String>, tokio::time::Instant) -> Fut,
    Fut: Future<Output = SearchResult>,
{
    let deadline = tokio::time::Instant::now() + V3_WALL_LIMIT;
    rank(r, speed, existing, &mut out.candidates);
    for (index, stage) in batches(r, existing).into_iter().enumerate() {
        // Always finish the full-title, credited and phrase/alias searches.
        // Five suggestions are not evidence that the best version was found.
        // Only skip the least precise word probes if the verified result and
        // enough choices are already present.
        if index == 3 && out.candidates.len() >= PICKER_TARGET && confident(&out.candidates) {
            break;
        }
        if stage.is_empty() {
            continue;
        }
        if tokio::time::Instant::now() >= deadline {
            break;
        }
        let stage_end = deadline.min(tokio::time::Instant::now() + STAGE_LIMIT);
        let mut reply = fetch(stage, stage_end).await;
        out.net_errors += reply.net_errors;
        out.candidates.append(&mut reply.candidates);
        rank(r, speed, existing, &mut out.candidates);
    }
    out
}

fn arbitrate(r: &Request, items: &mut [Candidate]) {
    // Recheck ambiguity only after all providers have been combined.
    if !confident(items) {
        for c in items.iter_mut().filter(|c| c.score >= AUTO) {
            c.score = picker_score(c.score);
        }
        sort(items, r);
    }
}

async fn index_term(
    client: &Client,
    r: &Request,
    speed: u32,
    existing: &[AutoTerm],
    words: &[String],
    term: &str,
) -> Hits {
    // Do not send browser uploader as a mandatory artist filter. All hits
    // are independently checked against title, artist and timing metadata.
    let args = [("q", term)];
    let rows = match json(client, "https://lrclib.net/api/v2/search", &args, None).await? {
        Some(rows) => Some(rows),
        None => json(client, "https://lrclib.net/api/search", &args, None).await?,
    };
    let mut pending = rows
        .as_ref()
        .and_then(Value::as_array)
        .into_iter()
        .flatten()
        .filter(|row| row["hasSyncedLyrics"].as_bool() != Some(false))
        .filter_map(|row| {
            let mut c = lrclib_candidate(row);
            c.score = metadata_score(r, speed, existing, words, &c);
            (c.score >= PICKER_MIN && !c.title.is_empty()).then(|| (row["id"].as_u64(), c))
        })
        .collect::<Vec<_>>();
    pending.sort_by(|a, b| b.1.score.total_cmp(&a.1.score));
    let mut out = Vec::new();
    let mut checked = HashSet::new();
    let mut failed = false;
    for (id, c) in pending {
        if !c.lrc.is_empty() {
            out.push(c);
            continue;
        }
        if checked.len() >= BODY_LIMIT_PER_TERM {
            continue;
        }
        let Some(id) = id.filter(|id| checked.insert(*id)) else {
            continue;
        };
        match json(
            client,
            &format!("https://lrclib.net/api/get/{id}"),
            &[],
            None,
        )
        .await
        {
            Ok(Some(x)) => out.push(lrclib_candidate(&x)),
            Ok(None) => {}
            Err(_) => failed = true,
        }
    }
    if failed && out.is_empty() {
        Err(ProviderError)
    } else {
        Ok(out)
    }
}

fn merge_replies(all: impl IntoIterator<Item = Hits>) -> SearchResult {
    let mut out = SearchResult::default();
    for hit in all {
        match hit {
            Ok(mut items) => out.candidates.append(&mut items),
            Err(_) => out.net_errors += 1,
        }
    }
    out
}

async fn collect_until(
    mut jobs: FuturesUnordered<BoxFuture<'_, Hits>>,
    deadline: tokio::time::Instant,
) -> SearchResult {
    let mut replies = Vec::new();
    while !jobs.is_empty() {
        match tokio::time::timeout_at(deadline, jobs.next()).await {
            Ok(Some(reply)) => replies.push(reply),
            Ok(None) => break,
            Err(_) => {
                replies.extend((0..jobs.len()).map(|_| Err(ProviderError)));
                break;
            }
        }
    }
    merge_replies(replies)
}

pub(super) async fn online(r: &Request, speed: u32) -> SearchResult {
    let speed = speed.clamp(50, 200);
    let key = cache_key(r, speed);
    let path = cache_path(r, &key);
    if let Some(p) = &path {
        if r.force {
            let _ = fs::remove_file(p);
        } else if let Some(result) = read_cache(p, &key) {
            return result;
        }
    }
    let Some(client) = http_client() else {
        return SearchResult {
            net_errors: 1,
            ..Default::default()
        };
    };
    let pairs = lookup_pairs(r);
    let existing = expanded_auto_plan(r);
    let picker_tokens = v3::picker_words(&r.title, &r.artist);
    let supplementary = async {
        let (a, b) = tokio::join!(
            betterlyrics(client, r, &pairs),
            lyricsplus(client, r, &pairs)
        );
        merge_replies([a, b])
    };
    let indexed = staged(
        r,
        speed,
        &existing,
        SearchResult::default(),
        |terms, deadline| {
            let existing = &existing;
            let words = &picker_tokens;
            async move {
                let jobs = FuturesUnordered::<BoxFuture<'_, Hits>>::new();
                let start = tokio::time::Instant::now();
                for (i, term) in terms.iter().enumerate() {
                    let ready = start + INDEX_SPACING * i as u32;
                    for provider in 0..3 {
                        jobs.push(Box::pin(async move {
                            tokio::time::sleep_until(ready).await;
                            let ranker =
                                |c: &Candidate| metadata_score(r, speed, existing, words, c);
                            match provider {
                                0 => index_term(client, r, speed, existing, words, term).await,
                                1 => netease_ranked(client, term, ranker).await,
                                _ => kugou_ranked(client, term, ranker).await,
                            }
                        }));
                    }
                }
                collect_until(jobs, deadline).await
            }
        },
    );
    let (mut out, extra) = tokio::join!(indexed, supplementary);
    out.net_errors += extra.net_errors;
    out.candidates.extend(extra.candidates);
    rank(r, speed, &existing, &mut out.candidates);
    arbitrate(r, &mut out.candidates);
    finish_picker(r, &mut out.candidates);
    if let Some(p) = &path {
        write_cache(p, key, &out);
    }
    out
}

fn finish_picker(r: &Request, items: &mut Vec<Candidate>) {
    sort(items, r);
    dedup_lyrics(items);
    items.truncate(AUTO_PICKER_LIMIT);
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::Mutex;

    #[tokio::test]
    async fn cover_video_description_is_not_a_title_on_either_platform() {
        for android in [false, true] {
            let r = Request {
                title: "Japanese sad song • Inochi ni Kirawarete iru (Cover by. Kobasolo & Aizawa) Lyrics Video".into(),
                artist: "Artificial Vibes".into(),
                duration: 297.0,
                android,
                ..Request::default()
            };
            let existing = expanded_auto_plan(&r);
            let calls = Mutex::new(Vec::<String>::new());
            let result = staged(&r, 100, &existing, SearchResult::default(), |terms, _| {
                calls.lock().unwrap().extend(terms.clone());
                async move {
                    let mut candidates = vec![
                        sample(
                            "PASSENGER - Japanese Heart Software",
                            "Japanese Heart Software",
                            270.0,
                            "04:14",
                        ),
                        sample("Sad to Breathe", "The Japanese House", 214.0, "03:22"),
                        sample("SAD SONG", "SECHSKIES", 207.0, "03:03"),
                        sample("SAD", "Seth Sad", 201.0, "03:10"),
                    ];
                    if terms
                        .iter()
                        .any(|t| t.starts_with("inochi ni kirawarete iru"))
                    {
                        candidates.extend([
                            sample("Inochi ni Kirawarete Iru.", "Mafumafu", 275.0, "04:06"),
                            sample("Inochi ni Kirawarete Iru.", "ASCA", 274.0, "04:04"),
                            sample("Inochi ni Kirawarete Iru.", "kobasolo", 301.0, "04:39"),
                        ]);
                    }
                    SearchResult {
                        candidates,
                        net_errors: 0,
                    }
                }
            })
            .await;
            let calls = calls.into_inner().unwrap();
            assert_eq!(calls[0], "inochi ni kirawarete iru");
            assert!(calls.iter().any(|q| q.contains("kobasolo")));
            assert!(calls.iter().all(|q| !q.contains("japanese sad song")));
            assert_eq!(result.candidates.len(), 3);
            assert_eq!(result.candidates[0].artist, "kobasolo");
            assert!(result.candidates.iter().all(|c| c.score < AUTO));
        }
    }

    #[test]
    fn exact_cover_title_does_not_confirm_the_wrong_duet() {
        let r = Request {
            title: "Japanese sad song • Inochi ni Kirawarete iru (Cover by. Kobasolo & Aizawa) Lyrics Video".into(),
            artist: "Artificial Vibes".into(),
            duration: 297.0,
            ..Request::default()
        };
        let title = "Inochi ni Kirawarete iru (Cover)";
        let mut candidates = vec![sample(title, "Kobasolo & Another Singer", 297.0, "04:30")];
        rank(&r, 100, &expanded_auto_plan(&r), &mut candidates);
        assert_eq!(candidates.len(), 1);
        assert!(candidates[0].score < AUTO);
    }

    #[tokio::test]
    async fn five_fast_results_cannot_hide_a_conflicting_timing_in_later_stage() {
        let r = Request {
            title: "RADWIMPS - Nandemonaiya (lyrics) - [Kimi No Nawa]".into(),
            artist: "Ren_music".into(),
            duration: 345.0,
            ..Request::default()
        };
        let i = std::cell::Cell::new(0);
        let plan = expanded_auto_plan(&r);
        let mut out = staged(&r, 100, &plan, SearchResult::default(), |_, _| {
            let stage = i.get();
            i.set(stage + 1);
            async move {
                let mut candidates = match stage {
                    0 => vec![sample("Nandemonaiya", "RADWIMPS", 345.0, "05:30")],
                    2 => vec![sample("Nandemonaiya", "RADWIMPS", 345.0, "05:26")],
                    _ => vec![],
                };
                if stage == 0 {
                    for x in 0..4 {
                        let mut c = sample(
                            &format!("Nandemonaiya Alternate {x}"),
                            "Test Act",
                            334.0,
                            "05:05",
                        );
                        c.lrc.push_str(&format!(" fixture {x}"));
                        candidates.push(c);
                    }
                }
                SearchResult {
                    candidates,
                    net_errors: 0,
                }
            }
        })
        .await;
        assert!(i.get() >= 3);
        assert_eq!(out.candidates.iter().filter(|c| c.score >= AUTO).count(), 2);
        arbitrate(&r, &mut out.candidates);
        assert!(out.candidates.iter().all(|c| c.score < AUTO));
    }

    #[tokio::test]
    async fn live_windows_metadata_without_quote_spacing_ranks_true_bilingual_hit_first() {
        // Exact title, artist, durations and result order captured from the
        // user's Windows V3.3 cache. Cue text/times below are synthetic.
        let r = Request {
            title: "tuki.『SAKURA KIMI WATASHI』Official Music Video".into(),
            artist: "tuki.(17)".into(),
            duration: 206.0,
            ..Request::default()
        };
        let title = "サクラキミワタシ - SAKURA KIMI WATASHI";
        let offered = vec![
            sample("KiMi", "Nebi, Gettomasa", 200.0, "03:09"),
            sample("Kimi wa Sakura", "9mm Parabellum Bullet", 205.0, "03:11"),
            sample(title, "tuki.", 205.0, "03:15"),
            sample(title, "tuki.", 203.0, "03:13"),
            sample(title, "tuki.", 203.0, "03:14"),
        ];
        for android in [false, true] {
            let request = Request {
                android,
                ..r.clone()
            };
            let lookup = batches(&request, &expanded_auto_plan(&request));
            assert!(lookup
                .iter()
                .flatten()
                .any(|q| q == "tuki sakura kimi watashi"));
            let ranked = staged(
                &request,
                100,
                &expanded_auto_plan(&request),
                SearchResult::default(),
                |_, _| {
                    let candidates = offered.clone();
                    async move {
                        SearchResult {
                            candidates,
                            net_errors: 0,
                        }
                    }
                },
            )
            .await;
            assert_eq!(
                (
                    ranked.candidates[0].artist.as_str(),
                    ranked.candidates[0].title.as_str(),
                    ranked.candidates[0].duration
                ),
                ("tuki.", title, 205.0)
            );
            assert!(ranked.candidates[0].score > ranked.candidates[1].score);
        }
    }

    #[tokio::test]
    async fn sakura_exact_bilingual_artist_and_recording_outrank_the_screenshot_namesakes() {
        let r = Request {
            title: "tuki. 『SAKURA KIMI WATASHI』 Official Music Video".into(),
            artist: "tuki.(17)".into(),
            duration: 205.0,
            ..Request::default()
        };
        let bilingual = "サクラキミワタシ - SAKURA KIMI WATASHI";
        let offered = vec![
            sample("KiMi", "Nebi, Gettomasa", 200.0, "03:09"),
            sample("Kimi wa Sakura", "9mm Parabellum Bullet", 205.0, "03:11"),
            sample(bilingual, "tuki.", 205.0, "03:15"),
            sample(bilingual, "tuki.", 203.0, "03:13"),
        ];
        for android in [false, true] {
            let request = Request {
                android,
                ..r.clone()
            };
            let out = staged(
                &request,
                100,
                &expanded_auto_plan(&request),
                SearchResult::default(),
                |_, _| {
                    let candidates = offered.clone();
                    async move {
                        SearchResult {
                            candidates,
                            net_errors: 0,
                        }
                    }
                },
            )
            .await;
            assert_eq!(out.candidates.len(), 4);
            assert_eq!(
                (
                    out.candidates[0].title.as_str(),
                    out.candidates[0].artist.as_str(),
                    out.candidates[0].duration
                ),
                (bilingual, "tuki.", 205.0)
            );
            assert_eq!(out.candidates[1].artist, "tuki.");
            assert!(out.candidates[0].score >= AUTO);
            assert!(out.candidates[1..].iter().all(|c| c.score < AUTO));
        }
    }

    #[test]
    fn picker_only_candidates_keep_artist_and_title_priority_without_auto_applying() {
        let r = Request {
            title: "tuki. 『SAKURA KIMI WATASHI』 Official Music Video".into(),
            artist: "tuki.(17)".into(),
            duration: 205.0,
            ..Request::default()
        };
        let mut candidates = vec![
            sample("Kimi wa Sakura", "9mm Parabellum Bullet", 205.0, "03:11"),
            sample(
                "サクラキミワタシ - SAKURA KIMI WATASHI",
                "tuki.",
                210.0,
                "03:15",
            ),
        ];
        rank(&r, 100, &expanded_auto_plan(&r), &mut candidates);
        assert_eq!(candidates[0].artist, "tuki.");
        assert!(candidates[0].score > candidates[1].score);
        assert!(candidates.iter().all(|c| c.score < AUTO));
    }

    #[tokio::test]
    async fn a_single_title_word_can_discover_a_picker_only_result() {
        let r = Request {
            title: "Aurora Midnight Cathedral".into(),
            artist: "Test Band".into(),
            duration: 190.0,
            ..Request::default()
        };
        let calls = Mutex::new(Vec::<String>::new());
        let result = staged(
            &r,
            100,
            &expanded_auto_plan(&r),
            SearchResult::default(),
            |terms, _| {
                calls.lock().unwrap().extend(terms.clone());
                async move {
                    let mut out = SearchResult::default();
                    if terms.iter().any(|q| q == "aurora") {
                        out.candidates = vec![
                            sample("Northern Aurora", "Other Artist", 190.0, "02:55"),
                            sample("Auroras", "Other Artist", 190.0, "02:53"),
                        ];
                    }
                    out
                }
            },
        )
        .await;
        let calls = calls.into_inner().unwrap();
        assert!(calls.iter().any(|q| q == "aurora"));
        assert!(calls.len() <= 8);
        assert_eq!(result.candidates.len(), 1);
        assert_eq!(result.candidates[0].title, "Northern Aurora");
        assert!(result.candidates[0].score < AUTO);
    }

    #[test]
    fn twenty_unique_items_max_and_exact_recording_stays_first() {
        let r = Request {
            title: "Aurora Midnight".into(),
            artist: "Test Band".into(),
            duration: 190.0,
            ..Request::default()
        };
        let mut hits: Vec<_> = (0..30)
            .map(|i| {
                let mut c = sample(&format!("Aurora Mix {i}"), "Other Artist", 190.0, "02:55");
                c.lrc.push_str(&format!(" fixture {i}"));
                c
            })
            .collect();
        hits.push(sample("Aurora Midnight", "Test Band", 190.0, "02:54"));
        rank(&r, 100, &expanded_auto_plan(&r), &mut hits);
        assert_eq!(hits.len(), 31);
        finish_picker(&r, &mut hits);
        assert_eq!(hits.len(), 20);
        assert_eq!(hits[0].title, "Aurora Midnight");
        assert!(hits[0].score >= AUTO && hits[1..].iter().all(|c| c.score < AUTO));
    }

    #[tokio::test]
    async fn a_stalled_provider_does_not_discard_another_providers_result() {
        let jobs = FuturesUnordered::<BoxFuture<'_, Hits>>::new();
        jobs.push(Box::pin(std::future::pending()));
        jobs.push(Box::pin(async {
            Ok(vec![sample("Baka", "Alekun", 324.0, "05:11")])
        }));
        let out = collect_until(
            jobs,
            tokio::time::Instant::now() + Duration::from_millis(75),
        )
        .await;
        assert_eq!(out.net_errors, 1);
        assert_eq!(out.candidates[0].title, "Baka");
    }

    fn sample(title: &str, artist: &str, duration: f64, last: &str) -> Candidate {
        Candidate {
            title: title.into(),
            artist: artist.into(),
            source: "LRCLIB".into(),
            duration,
            lrc: format!("[00:05]test cue one\n[{last}]test cue two"),
            ..Candidate::default()
        }
    }

    #[tokio::test]
    async fn staged_stops_before_fragments_when_confident_and_picker_target_is_met() {
        let r = Request {
            title: "RADWIMPS - Nandemonaiya (lyrics) - [Kimi No Nawa]".into(),
            artist: "Ren_music".into(),
            duration: 345.0,
            ..Request::default()
        };
        let calls = Mutex::new(Vec::<String>::new());
        let result = staged(
            &r,
            100,
            &expanded_auto_plan(&r),
            SearchResult::default(),
            |terms, _| {
                calls.lock().unwrap().extend(terms.clone());
                async move {
                    let mut candidates = Vec::new();
                    if terms.iter().any(|t| t == "radwimps nandemonaiya") {
                        candidates.push(sample("Nandemonaiya", "RADWIMPS", 345.0, "05:30"));
                        for i in 0..4 {
                            let mut alternate = sample(
                                &format!("Nandemonaiya Alternate {i}"),
                                "Test Act",
                                334.0,
                                "05:05",
                            );
                            alternate.lrc.push_str(&format!(" fixture {i}"));
                            candidates.push(alternate);
                        }
                    }
                    SearchResult {
                        candidates,
                        net_errors: 0,
                    }
                }
            },
        )
        .await;
        let calls = calls.into_inner().unwrap();
        let batches = batches(&r, &expanded_auto_plan(&r));
        assert_eq!(calls, batches[..3].concat());
        assert_eq!(result.candidates.len(), PICKER_TARGET);
        assert!(result.candidates[0].score >= AUTO);
    }

    #[tokio::test]
    async fn a_confident_pair_still_searches_for_five_without_padding() {
        let r = Request {
            title: "tuki.『SAKURA KIMI WATASHI』Official Music Video".into(),
            artist: "tuki.(17)".into(),
            duration: 206.0,
            ..Request::default()
        };
        let all_stages = batches(&r, &expanded_auto_plan(&r));
        let first_query = all_stages[0][0].clone();
        let had_fallback = std::cell::Cell::new(false);
        for extra_available in [false, true] {
            had_fallback.set(false);
            let out = staged(
                &r,
                100,
                &expanded_auto_plan(&r),
                SearchResult::default(),
                |terms, _| {
                    let first = terms.contains(&first_query);
                    if !first {
                        had_fallback.set(true);
                    }
                    async move {
                        let mut candidates = Vec::new();
                        if first {
                            let title = "サクラキミワタシ - SAKURA KIMI WATASHI";
                            candidates.push(sample(title, "tuki.", 205.0, "03:14"));
                            candidates.push(sample(title, "tuki.", 203.0, "03:12"));
                        } else if extra_available {
                            for (title, cue) in [
                                ("Kimi in Spring", "03:05"),
                                ("Sakura Piano", "03:06"),
                                ("Watashi Moon", "03:07"),
                            ] {
                                candidates.push(sample(title, "Other Artist", 200.0, cue));
                            }
                        }
                        SearchResult {
                            candidates,
                            net_errors: 0,
                        }
                    }
                },
            )
            .await;
            assert!(had_fallback.get());
            assert_eq!(out.candidates.len(), if extra_available { 5 } else { 2 });
            assert_eq!(out.candidates[0].artist, "tuki.");
            assert_eq!(out.candidates[0].duration, 205.0);
            assert!(out.candidates[0].score >= AUTO);
            assert!(out.candidates[1..].iter().all(|c| c.score < AUTO));
        }
    }

    #[tokio::test]
    async fn baka_keeps_the_credited_near_match_in_picker_above_namesake() {
        let r = Request {
            title: "ばーか Baka - Covered by. Riria りりあ (ft. Alekun あれくん) Lyrics".into(),
            artist: "Uploader".into(),
            duration: 330.0,
            ..Request::default()
        };
        let calls = Mutex::new(Vec::<String>::new());
        let result = staged(
            &r,
            100,
            &expanded_auto_plan(&r),
            SearchResult::default(),
            |terms, _| {
                calls.lock().unwrap().extend(terms.clone());
                async move {
                    let candidates = if terms.iter().any(|t| t == "baka") {
                        vec![
                            sample("Baka", "VMZ", 230.0, "03:35"),
                            sample("Baka", "Alekun", 324.0, "05:11"),
                        ]
                    } else {
                        vec![]
                    };
                    SearchResult {
                        candidates,
                        net_errors: 0,
                    }
                }
            },
        )
        .await;
        let calls = calls.into_inner().unwrap();
        assert!(
            calls.len() <= 9 && calls.contains(&"baka".into()) && calls.contains(&"ばーか".into())
        );
        assert_eq!(result.candidates[0].artist, "Alekun");
        assert!(result.candidates.iter().all(|c| c.score < AUTO));
    }

    #[test]
    fn cache_and_native_auto_gate_follow_the_saved_speed() {
        let r = Request {
            title: "Faded (Nightcore)".into(),
            artist: "Alan Walker".into(),
            duration: 200.0,
            ..Request::default()
        };
        let original = sample("Faded", "Alan Walker", 240.0, "03:48");
        assert_ne!(cache_key(&r, 100), cache_key(&r, 120));
        for (speed, eligible) in [(100, false), (120, true)] {
            let mut candidates = vec![original.clone()];
            rank(&r, speed, &expanded_auto_plan(&r), &mut candidates);
            assert_eq!(candidates[0].score >= AUTO, eligible);
        }
    }
}
