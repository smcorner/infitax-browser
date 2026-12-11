use jni::objects::{JClass, JString};
use jni::sys::{jboolean, jint, jstring, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;
use std::collections::{HashMap, HashSet};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::OnceLock;

static BLOCKED_COUNT: AtomicU64 = AtomicU64::new(0);
static STRIPPED_COUNT: AtomicU64 = AtomicU64::new(0);
static BLOCKLIST: OnceLock<HashSet<&'static str>> = OnceLock::new();

fn get_blocklist() -> &'static HashSet<&'static str> {
    BLOCKLIST.get_or_init(|| {
        [
            "doubleclick.net",
            "googlesyndication.com",
            "googleadservices.com",
            "google-analytics.com",
            "googletagmanager.com",
            "googletagservices.com",
            "adservice.google.com",
            "pagead2.googlesyndication.com",
            "connect.facebook.net",
            "pixel.facebook.com",
            "an.facebook.com",
            "ads.twitter.com",
            "analytics.twitter.com",
            "ads-api.twitter.com",
            "analytics.tiktok.com",
            "ads.tiktok.com",
            "bat.bing.com",
            "ads.linkedin.com",
            "px.ads.linkedin.com",
            "scorecardresearch.com",
            "quantserve.com",
            "outbrain.com",
            "taboola.com",
            "criteo.com",
            "criteo.net",
            "pubmatic.com",
            "rubiconproject.com",
            "openx.net",
            "adnxs.com",
            "casalemedia.com",
            "advertising.com",
            "amazon-adsystem.com",
            "moatads.com",
            "chartbeat.com",
            "hotjar.com",
            "mixpanel.com",
            "segment.io",
            "segment.com",
            "amplitude.com",
            "branch.io",
            "app.link",
            "adjust.com",
            "appsflyer.com",
            "kochava.com",
            "bugsnag.com",
            "sentry.io",
            "newrelic.com",
            "nr-data.net",
            "omtrdc.net",
            "demdex.net",
            "2o7.net",
            "krxd.net",
            "bluekai.com",
            "exelator.com",
            "eyeota.net",
            "rlcdn.com",
            "tapad.com",
            "sharethis.com",
            "addthis.com",
            "zedo.com",
            "popads.net",
            "popcash.net",
            "propellerads.com",
            "adsterra.com",
            "mgid.com",
            "revcontent.com",
            "smartadserver.com",
            "mediavine.com",
            "adthrive.com",
            "yandex.ru",
            "mc.yandex.ru",
        ]
        .into_iter()
        .collect()
    })
}

fn extract_host(url: &str) -> Option<&str> {
    let without_scheme = url
        .split_once("://")
        .map(|(_, rest)| rest)
        .unwrap_or(url);
    let authority = without_scheme.split(['/', '?', '#']).next()?;
    let host_port = authority.rsplit('@').next().unwrap_or(authority);
    let host = host_port.split(':').next().unwrap_or(host_port);
    if host.is_empty() {
        None
    } else {
        Some(host)
    }
}

fn host_matches_blocklist(host: &str) -> bool {
    let list = get_blocklist();
    let lower = host.to_ascii_lowercase();
    let mut current: &str = lower.as_str();
    loop {
        if list.contains(current) {
            return true;
        }
        match current.split_once('.') {
            Some((_, rest)) if rest.contains('.') => current = rest,
            _ => break,
        }
    }
    false
}

#[no_mangle]
pub extern "system" fn Java_com_infitax_browser_rust_RustCore_shouldBlockUrl(
    mut env: JNIEnv,
    _class: JClass,
    j_url: JString,
    j_page_host: JString,
) -> jboolean {
    let url: String = match env.get_string(&j_url) {
        Ok(s) => s.into(),
        Err(_) => return JNI_FALSE,
    };
    let page_host: String = env
        .get_string(&j_page_host)
        .map(|s| s.into())
        .unwrap_or_default();

    let Some(req_host) = extract_host(&url) else {
        return JNI_FALSE;
    };

    if !page_host.is_empty() && req_host.eq_ignore_ascii_case(&page_host) {
        return JNI_FALSE;
    }

    if host_matches_blocklist(req_host) {
        BLOCKED_COUNT.fetch_add(1, Ordering::Relaxed);
        return JNI_TRUE;
    }

    let lower_url = url.to_ascii_lowercase();
    if (lower_url.contains("/ads/") || lower_url.contains("/adserver") || lower_url.contains("pagead"))
        && !req_host.eq_ignore_ascii_case(&page_host)
    {
        BLOCKED_COUNT.fetch_add(1, Ordering::Relaxed);
        return JNI_TRUE;
    }

    JNI_FALSE
}

#[no_mangle]
pub extern "system" fn Java_com_infitax_browser_rust_RustCore_stripTrackingParams(
    mut env: JNIEnv,
    _class: JClass,
    j_url: JString,
) -> jstring {
    let url: String = match env.get_string(&j_url) {
        Ok(s) => s.into(),
        Err(_) => return env.new_string("").unwrap().into_raw(),
    };

    let Some((base, query_and_frag)) = url.split_once('?') else {
        return env.new_string(&url).unwrap().into_raw();
    };

    let (query, frag) = match query_and_frag.split_once('#') {
        Some((q, f)) => (q, Some(f)),
        None => (query_and_frag, None),
    };

    const TRACKING_KEYS: &[&str] = &[
        "fbclid", "gclid", "dclid", "gbraid", "wbraid", "msclkid", "yclid",
        "mc_cid", "mc_eid", "igshid", "ref_src", "ref_url", "_hsenc", "_hsmi",
        "spm", "si", "oly_anon_id", "oly_enc_id", "vero_id",
    ];

    let mut kept = Vec::new();
    let mut stripped = false;

    for pair in query.split('&') {
        if pair.is_empty() {
            continue;
        }
        let key = pair.split('=').next().unwrap_or("").to_ascii_lowercase();
        if key.starts_with("utm_") || TRACKING_KEYS.contains(&key.as_str()) {
            stripped = true;
        } else {
            kept.push(pair);
        }
    }

    if stripped {
        STRIPPED_COUNT.fetch_add(1, Ordering::Relaxed);
    }

    let mut out = String::from(base);
    if !kept.is_empty() {
        out.push('?');
        out.push_str(&kept.join("&"));
    }
    if let Some(f) = frag {
        out.push('#');
        out.push_str(f);
    }

    env.new_string(&out).unwrap().into_raw()
}

#[no_mangle]
pub extern "system" fn Java_com_infitax_browser_rust_RustCore_resolveInputUrl(
    mut env: JNIEnv,
    _class: JClass,
    j_input: JString,
    j_engine: JString,
    https_only: jboolean,
) -> jstring {
    let raw: String = env.get_string(&j_input).map(|s| s.into()).unwrap_or_default();
    let engine: String = env.get_string(&j_engine).map(|s| s.into()).unwrap_or_else(|_| "duckduckgo".into());
    let trimmed = raw.trim();

    if trimmed.is_empty() {
        return env.new_string("about:blank").unwrap().into_raw();
    }

    let lower = trimmed.to_ascii_lowercase();
    if lower.starts_with("http://") || lower.starts_with("https://") || lower.starts_with("about:") {
        let resolved = if https_only == JNI_TRUE && lower.starts_with("http://") && !lower.starts_with("http://localhost") && !lower.starts_with("http://127.0.0.1") {
            format!("https://{}", &trimmed[7..])
        } else {
            trimmed.to_string()
        };
        return env.new_string(&resolved).unwrap().into_raw();
    }

    let looks_like_host = !trimmed.contains(' ')
        && (trimmed.contains('.') || lower.starts_with("localhost"));

    if looks_like_host {
        let scheme = if lower.starts_with("localhost") || trimmed.starts_with("127.0.0.1") || trimmed.starts_with("192.168.") {
            "http://"
        } else {
            "https://"
        };
        let url = format!("{scheme}{trimmed}");
        return env.new_string(&url).unwrap().into_raw();
    }

    let encoded: String = trimmed
        .bytes()
        .map(|b| match b {
            b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'-' | b'_' | b'.' | b'~' => {
                (b as char).to_string()
            }
            b' ' => "+".to_string(),
            _ => format!("%{:02X}", b),
        })
        .collect();

    let search_url = match engine.as_str() {
        "google" => format!("https://www.google.com/search?q={encoded}"),
        "brave" => format!("https://search.brave.com/search?q={encoded}"),
        "startpage" => format!("https://www.startpage.com/do/search?q={encoded}"),
        _ => format!("https://duckduckgo.com/?q={encoded}"),
    };

    env.new_string(&search_url).unwrap().into_raw()
}

#[no_mangle]
pub extern "system" fn Java_com_infitax_browser_rust_RustCore_scoreMatch(
    mut env: JNIEnv,
    _class: JClass,
    j_query: JString,
    j_title: JString,
    j_url: JString,
) -> jint {
    let query: String = env.get_string(&j_query).map(|s| s.into()).unwrap_or_default().to_ascii_lowercase();
    if query.is_empty() {
        return 0;
    }
    let title: String = env.get_string(&j_title).map(|s| s.into()).unwrap_or_default().to_ascii_lowercase();
    let url: String = env.get_string(&j_url).map(|s| s.into()).unwrap_or_default().to_ascii_lowercase();

    let mut score = 0;
    if url.starts_with(&query) {
        score += 100;
    } else if url.contains(&query) {
        score += 50;
    }
    if title.starts_with(&query) {
        score += 80;
    } else if title.contains(&query) {
        score += 40;
    }
    score
}

#[no_mangle]
pub extern "system" fn Java_com_infitax_browser_rust_RustCore_getStatsJson(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    let blocked = BLOCKED_COUNT.load(Ordering::Relaxed);
    let stripped = STRIPPED_COUNT.load(Ordering::Relaxed);
    let json = format!(
        "{{\"engine\":\"infitax_core (Rust)\",\"blocked\":{},\"stripped\":{},\"arch\":\"{}\"}}",
        blocked,
        stripped,
        std::env::consts::ARCH
    );
    env.new_string(&json).unwrap().into_raw()
}

// --- Local Rust Page AI Engine (Zero-network, <5ms) ---

fn is_stopword(w: &str) -> bool {
    matches!(
        w,
        "the" | "and" | "for" | "that" | "with" | "this" | "from" | "are" | "was" | "were"
            | "have" | "has" | "had" | "not" | "but" | "you" | "your" | "can" | "will" | "all"
            | "one" | "about" | "more" | "when" | "which" | "their" | "they" | "them" | "been"
            | "into" | "also" | "than" | "then" | "what" | "how" | "who" | "why" | "where"
            | "its" | "our" | "out" | "use" | "using" | "may" | "any" | "some" | "such"
    )
}

fn tokenize_words(s: &str) -> Vec<String> {
    s.split(|c: char| !c.is_alphanumeric())
        .filter(|w| w.len() >= 3)
        .map(|w| w.to_ascii_lowercase())
        .filter(|w| !is_stopword(w))
        .collect()
}

fn split_sentences(text: &str) -> Vec<String> {
    let mut out = Vec::new();
    for line in text.lines() {
        let trimmed = line.trim();
        if trimmed.len() < 25 {
            continue;
        }
        let mut start = 0;
        let bytes = trimmed.as_bytes();
        for (i, ch) in trimmed.char_indices() {
            if matches!(ch, '.' | '!' | '?') {
                let next_is_space = bytes.get(i + 1).map(|b| b.is_ascii_whitespace()).unwrap_or(true);
                if next_is_space {
                    let seg = trimmed[start..=i].trim();
                    if seg.len() >= 25 && seg.split_whitespace().count() >= 5 {
                        out.push(seg.to_string());
                    }
                    start = i + 1;
                }
            }
        }
        if start < trimmed.len() {
            let tail = trimmed[start..].trim();
            if tail.len() >= 35 && tail.split_whitespace().count() >= 6 {
                out.push(tail.to_string());
            }
        }
        if out.len() >= 250 {
            break;
        }
    }
    out
}

fn json_escape(s: &str) -> String {
    let mut out = String::with_capacity(s.len() + 16);
    for ch in s.chars() {
        match ch {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            c if (c as u32) < 0x20 => {}
            c => out.push(c),
        }
    }
    out
}

fn rank_sentences(title: &str, text: &str, max_n: usize) -> Vec<String> {
    let sentences = split_sentences(text);
    if sentences.is_empty() {
        return Vec::new();
    }

    let mut freq: HashMap<String, f32> = HashMap::new();
    for s in &sentences {
        for w in tokenize_words(s) {
            *freq.entry(w).or_insert(0.0) += 1.0;
        }
    }
    let title_words: HashSet<String> = tokenize_words(title).into_iter().collect();

    let total = sentences.len() as f32;
    let mut scored: Vec<(usize, f32)> = sentences
        .iter()
        .enumerate()
        .map(|(idx, s)| {
            let words = tokenize_words(s);
            if words.is_empty() {
                return (idx, 0.0);
            }
            let tf_sum: f32 = words.iter().map(|w| freq.get(w).copied().unwrap_or(0.0)).sum();
            let title_hits = words.iter().filter(|w| title_words.contains(*w)).count() as f32;
            let pos_bonus = 1.0 + (1.0 - (idx as f32 / total)) * 0.35;
            let len_norm = (words.len() as f32).sqrt().max(1.0);
            let score = ((tf_sum / len_norm) + title_hits * 2.5) * pos_bonus;
            (idx, score)
        })
        .collect();

    scored.sort_by(|a, b| b.1.partial_cmp(&a.1).unwrap_or(std::cmp::Ordering::Equal));
    let mut top_indices: Vec<usize> = scored.into_iter().take(max_n).map(|(i, _)| i).collect();
    top_indices.sort_unstable();
    top_indices.into_iter().map(|i| sentences[i].clone()).collect()
}

#[no_mangle]
pub extern "system" fn Java_com_infitax_browser_rust_RustCore_summarizePage(
    mut env: JNIEnv,
    _class: JClass,
    j_title: JString,
    j_text: JString,
    max_sentences: jint,
) -> jstring {
    let title: String = env.get_string(&j_title).map(|s| s.into()).unwrap_or_default();
    let text: String = env.get_string(&j_text).map(|s| s.into()).unwrap_or_default();

    let word_count = text.split_whitespace().count();
    let read_min = ((word_count as f32) / 200.0).ceil().max(1.0) as usize;
    let count = (max_sentences.max(2) as usize).min(10);
    let top = rank_sentences(&title, &text, count);

    let summary = if top.is_empty() {
        "Not enough readable text on this page to summarize.".to_string()
    } else {
        top.iter().take(3).cloned().collect::<Vec<_>>().join(" ")
    };

    let bullets_json = top
        .iter()
        .map(|b| format!("\"{}\"", json_escape(b)))
        .collect::<Vec<_>>()
        .join(",");

    let json = format!(
        "{{\"summary\":\"{}\",\"bullets\":[{}],\"wordCount\":{},\"readTimeMin\":{}}}",
        json_escape(&summary),
        bullets_json,
        word_count,
        read_min
    );
    env.new_string(&json).unwrap().into_raw()
}

#[no_mangle]
pub extern "system" fn Java_com_infitax_browser_rust_RustCore_answerFromPage(
    mut env: JNIEnv,
    _class: JClass,
    j_title: JString,
    j_text: JString,
    j_question: JString,
    j_mode: JString,
) -> jstring {
    let title: String = env.get_string(&j_title).map(|s| s.into()).unwrap_or_default();
    let text: String = env.get_string(&j_text).map(|s| s.into()).unwrap_or_default();
    let question: String = env.get_string(&j_question).map(|s| s.into()).unwrap_or_default();
    let mode: String = env.get_string(&j_mode).map(|s| s.into()).unwrap_or_else(|_| "qa".into());

    let out = match mode.as_str() {
        "email" => {
            let points = rank_sentences(&title, &text, 4);
            let body = if points.is_empty() {
                "Here are the details from the page.".to_string()
            } else {
                points.iter().map(|p| format!("- {p}")).collect::<Vec<_>>().join("\n")
            };
            format!("Subject: {title}\n\nHi,\n\nHere is a quick summary of \"{title}\":\n\n{body}\n\nBest regards,")
        }
        "post" => {
            let points = rank_sentences(&title, &text, 2);
            let snippet = points.join(" ");
            format!("Key takeaway from {title}:\n\n{snippet}")
        }
        "notes" => {
            let points = rank_sentences(&title, &text, 6);
            let list = points
                .iter()
                .enumerate()
                .map(|(i, p)| format!("{}. {p}", i + 1))
                .collect::<Vec<_>>()
                .join("\n");
            format!("# {title}\n\n{list}")
        }
        _ => {
            let q_words: HashSet<String> = tokenize_words(&question).into_iter().collect();
            let sentences = split_sentences(&text);
            if q_words.is_empty() || sentences.is_empty() {
                let top = rank_sentences(&title, &text, 3);
                top.join(" ")
            } else {
                let mut scored: Vec<(usize, usize)> = sentences
                    .iter()
                    .enumerate()
                    .map(|(idx, s)| {
                        let hits = tokenize_words(s)
                            .into_iter()
                            .filter(|w| q_words.contains(w))
                            .count();
                        (idx, hits)
                    })
                    .filter(|(_, hits)| *hits > 0)
                    .collect();
                scored.sort_by(|a, b| b.1.cmp(&a.1));
                if scored.is_empty() {
                    "No direct match found for that question on this page. Try rephrasing with keywords from the page.".to_string()
                } else {
                    scored
                        .into_iter()
                        .take(3)
                        .map(|(i, _)| sentences[i].clone())
                        .collect::<Vec<_>>()
                        .join("\n\n")
                }
            }
        }
    };

    env.new_string(&out).unwrap().into_raw()
}
