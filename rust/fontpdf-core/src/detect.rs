//! All-language script/language detection + exact font identification.
//!
//! Honesty rules:
//! - A font name read from the PDF (BaseFont) is reported as exact.
//! - Alias canonicalisation (ArialMT -> Arial) is labelled "alias".
//! - Metric fingerprinting is only a fallback for generic/obfuscated
//!   names and is always labelled "fingerprint" with a confidence %,
//!   never presented as exact.
//! - Language guesses carry high/medium/low confidence; short text
//!   never gets high confidence.

use std::collections::HashMap;

// ---------------------------------------------------------------------
// Script classification (Unicode ranges)
// ---------------------------------------------------------------------

pub fn script_of_char(c: char) -> Option<&'static str> {
    let cp = c as u32;
    let s = match cp {
        0x0980..=0x09FF => "Bengali",
        0x0900..=0x097F | 0xA8E0..=0xA8FF => "Devanagari",
        0x0600..=0x06FF | 0x0750..=0x077F | 0x08A0..=0x08FF
        | 0xFB50..=0xFDFF | 0xFE70..=0xFEFF => "Arabic",
        0x0B80..=0x0BFF => "Tamil",
        0x0C00..=0x0C7F => "Telugu",
        0x0C80..=0x0CFF => "Kannada",
        0x0D00..=0x0D7F => "Malayalam",
        0x0A80..=0x0AFF => "Gujarati",
        0x0A00..=0x0A7F => "Gurmukhi",
        0x0B00..=0x0B7F => "Odia",
        0x0D80..=0x0DFF => "Sinhala",
        0x0E00..=0x0E7F => "Thai",
        0x0E80..=0x0EFF => "Lao",
        0x1780..=0x17FF => "Khmer",
        0x1000..=0x109F => "Myanmar",
        0x0590..=0x05FF => "Hebrew",
        0x0370..=0x03FF | 0x1F00..=0x1FFF => "Greek",
        0x0400..=0x04FF | 0x0500..=0x052F => "Cyrillic",
        0x0530..=0x058F => "Armenian",
        0x10A0..=0x10FF | 0x2D00..=0x2D2F => "Georgian",
        0x1200..=0x137F | 0x1380..=0x139F | 0x2D80..=0x2DDF => "Ethiopic",
        0xAC00..=0xD7AF | 0x1100..=0x11FF | 0x3130..=0x318F => "Hangul",
        0x3040..=0x309F => "Hiragana",
        0x30A0..=0x30FF | 0x31F0..=0x31FF => "Katakana",
        0x4E00..=0x9FFF | 0x3400..=0x4DBF | 0xF900..=0xFAFF => "Han",
        0x0F00..=0x0FFF => "Tibetan",
        0x1800..=0x18AF => "Mongolian",
        0x0700..=0x074F => "Syriac",
        0x0780..=0x07BF => "Thaana",
        0x0041..=0x005A | 0x0061..=0x007A | 0x00C0..=0x024F
        | 0x1E00..=0x1EFF => "Latin",
        _ => return None, // digits, punctuation, spaces, symbols: common
    };
    Some(s)
}

#[derive(Clone, Debug)]
pub struct ScriptShare {
    pub script: &'static str,
    pub count: usize,
    pub percent: f32,
}

/// Script shares of a text, strongest first. Common characters
/// (ASCII digits/punctuation/spaces) are ignored.
pub fn script_profile(text: &str) -> Vec<ScriptShare> {
    let mut counts: HashMap<&'static str, usize> = HashMap::new();
    let mut total = 0usize;
    for c in text.chars() {
        if let Some(s) = script_of_char(c) {
            *counts.entry(s).or_insert(0) += 1;
            total += 1;
        }
    }
    let mut out: Vec<ScriptShare> = counts
        .into_iter()
        .map(|(script, count)| ScriptShare {
            script,
            count,
            percent: if total > 0 { count as f32 * 100.0 / total as f32 } else { 0.0 },
        })
        .collect();
    out.sort_by(|a, b| b.count.cmp(&a.count).then(a.script.cmp(b.script)));
    out
}

pub fn primary_script(text: &str) -> &'static str {
    script_profile(text).first().map(|s| s.script).unwrap_or("Common")
}

// ---------------------------------------------------------------------
// Language guessing
// ---------------------------------------------------------------------

#[derive(Clone, Debug)]
pub struct LangGuess {
    pub language: String,
    pub native_name: String,
    pub confidence: &'static str, // high | medium | low
}

pub fn native_name(language: &str) -> &'static str {
    match language {
        "Bengali" => "বাংলা",
        "Assamese" => "অসমীয়া",
        "Hindi" => "हिन्दी",
        "Marathi" => "मराठी",
        "Nepali" => "नेपाली",
        "Sanskrit" => "संस्कृतम्",
        "Arabic" => "العربية",
        "Urdu" => "اردو",
        "Persian" => "فارسی",
        "Tamil" => "தமிழ்",
        "Telugu" => "తెలుగు",
        "Kannada" => "ಕನ್ನಡ",
        "Malayalam" => "മലയാളം",
        "Gujarati" => "ગુજરાતી",
        "Punjabi" => "ਪੰਜਾਬੀ",
        "Odia" => "ଓଡ଼ିଆ",
        "Sinhala" => "සිංහල",
        "Thai" => "ไทย",
        "Lao" => "ລາວ",
        "Khmer" => "ខ្មែរ",
        "Burmese" => "မြန်မာ",
        "Hebrew" => "עברית",
        "Greek" => "Ελληνικά",
        "Russian" => "Русский",
        "Ukrainian" => "Українська",
        "Bulgarian" => "Български",
        "Armenian" => "Հայերեն",
        "Georgian" => "ქართული",
        "Amharic" => "አማርኛ",
        "Korean" => "한국어",
        "Japanese" => "日本語",
        "Chinese" => "中文",
        "Tibetan" => "བོད་སྐད",
        "Mongolian" => "Монгол",
        "Syriac" => "ܣܘܪܝܝܐ",
        "Dhivehi" => "ދިވެހި",
        "Spanish" => "Español",
        "French" => "Français",
        "German" => "Deutsch",
        "Portuguese" => "Português",
        "Italian" => "Italiano",
        "Dutch" => "Nederlands",
        "Indonesian" => "Bahasa Indonesia",
        "Turkish" => "Türkçe",
        "Vietnamese" => "Tiếng Việt",
        "Swedish" => "Svenska",
        "Polish" => "Polski",
        _ => "English",
    }
}

fn guess(language: &str, confidence: &'static str) -> LangGuess {
    LangGuess {
        language: language.to_string(),
        native_name: native_name(language).to_string(),
        confidence,
    }
}

fn length_confidence(letter_count: usize, strong: bool) -> &'static str {
    if strong && letter_count >= 24 {
        "high"
    } else if letter_count >= 8 {
        "medium"
    } else {
        "low"
    }
}

/// Count whole-word stopword hits (words split on non-letters).
fn stopword_score(text_lower: &str, words: &[&str]) -> usize {
    let tokens: Vec<&str> = text_lower
        .split(|c: char| !c.is_alphabetic())
        .filter(|t| !t.is_empty())
        .collect();
    tokens.iter().filter(|t| words.contains(t)).count()
}

fn best_of<'a>(scores: &[(&'a str, usize)]) -> Option<(&'a str, usize, usize)> {
    let mut sorted: Vec<(&str, usize)> = scores.iter().cloned().filter(|(_, s)| *s > 0).collect();
    sorted.sort_by(|a, b| b.1.cmp(&a.1));
    sorted.first().map(|(name, score)| {
        let second = sorted.get(1).map(|s| s.1).unwrap_or(0);
        (*name, *score, second)
    })
}

pub fn guess_language(text: &str) -> LangGuess {
    let profile = script_profile(text);
    let letters: usize = profile.iter().map(|s| s.count).sum();
    let primary = profile.first().map(|s| s.script).unwrap_or("Common");
    let lower = text.to_lowercase();
    let has = |chars: &str| text.chars().any(|c| chars.contains(c));

    match primary {
        "Bengali" => {
            // Assamese-specific letters ৰ (U+09F0) / ৱ (U+09F1).
            if has("\u{09F0}\u{09F1}") {
                guess("Assamese", length_confidence(letters, true))
            } else {
                guess("Bengali", length_confidence(letters, letters >= 12))
            }
        }
        "Devanagari" => {
            let scores = [
                ("Hindi", stopword_score(&lower, &["है", "हैं", "और", "का", "की", "में", "नहीं", "यह", "था", "हो"])),
                ("Marathi", stopword_score(&lower, &["आहे", "आणि", "नाही", "माझा", "तुम्ही", "होता", "केले"])),
                ("Nepali", stopword_score(&lower, &["छ", "हो", "र", "मा", "छैन", "गर्नु", "भएको"])),
                ("Sanskrit", stopword_score(&lower, &["च", "एव", "तथा", "अस्ति", "भवति", "यथा"])),
            ];
            match best_of(&scores) {
                Some((lang, score, second)) => {
                    guess(lang, length_confidence(letters, score > second && score >= 2))
                }
                None => guess("Hindi", if letters >= 8 { "medium" } else { "low" }),
            }
        }
        "Arabic" => {
            // Urdu-only letters ٹ ڈ ڑ ے ھ; Persian پ چ گ ژ.
            let urdu_chars = text.chars().filter(|c| "ٹڈڑےھ".contains(*c)).count();
            let persian_chars = text.chars().filter(|c| "پچگژ".contains(*c)).count();
            let scores = [
                ("Urdu", urdu_chars * 2 + stopword_score(&lower, &["ہے", "اور", "کا", "کی", "میں", "نہیں", "یہ"])),
                ("Persian", persian_chars * 2 + stopword_score(&lower, &["است", "و", "در", "به", "از", "که", "این"])),
                ("Arabic", stopword_score(&lower, &["في", "من", "إلى", "على", "أن", "هذا", "التي", "كان"])),
            ];
            match best_of(&scores) {
                Some((lang, score, second)) => {
                    guess(lang, length_confidence(letters, score > second && score >= 2))
                }
                None => guess("Arabic", if letters >= 8 { "medium" } else { "low" }),
            }
        }
        "Cyrillic" => {
            if has("іїєґІЇЄҐ") {
                return guess("Ukrainian", length_confidence(letters, true));
            }
            let scores = [
                ("Russian", stopword_score(&lower, &["и", "в", "не", "на", "что", "это", "с", "по", "для"])
                    + if has("ыэёЫЭЁ") { 3 } else { 0 }),
                ("Bulgarian", stopword_score(&lower, &["и", "в", "на", "за", "е", "от", "се", "че"])
                    + if has("ъЪ") { 3 } else { 0 }),
                ("Ukrainian", stopword_score(&lower, &["і", "в", "на", "що", "це", "з", "до", "для"])),
            ];
            match best_of(&scores) {
                Some((lang, score, second)) => {
                    guess(lang, length_confidence(letters, score > second && score >= 2))
                }
                None => guess("Russian", "low"),
            }
        }
        "Han" => {
            let kana = profile.iter()
                .any(|s| s.script == "Hiragana" || s.script == "Katakana");
            if kana {
                guess("Japanese", length_confidence(letters, true))
            } else {
                guess("Chinese", length_confidence(letters, letters >= 12))
            }
        }
        "Hiragana" | "Katakana" => guess("Japanese", length_confidence(letters, true)),
        "Hangul" => guess("Korean", length_confidence(letters, true)),
        "Latin" => guess_latin_language(&lower, letters),
        "Tamil" => guess("Tamil", length_confidence(letters, true)),
        "Telugu" => guess("Telugu", length_confidence(letters, true)),
        "Kannada" => guess("Kannada", length_confidence(letters, true)),
        "Malayalam" => guess("Malayalam", length_confidence(letters, true)),
        "Gujarati" => guess("Gujarati", length_confidence(letters, true)),
        "Gurmukhi" => guess("Punjabi", length_confidence(letters, true)),
        "Odia" => guess("Odia", length_confidence(letters, true)),
        "Sinhala" => guess("Sinhala", length_confidence(letters, true)),
        "Thai" => guess("Thai", length_confidence(letters, true)),
        "Lao" => guess("Lao", length_confidence(letters, true)),
        "Khmer" => guess("Khmer", length_confidence(letters, true)),
        "Myanmar" => guess("Burmese", length_confidence(letters, true)),
        "Hebrew" => guess("Hebrew", length_confidence(letters, true)),
        "Greek" => guess("Greek", length_confidence(letters, true)),
        "Armenian" => guess("Armenian", length_confidence(letters, true)),
        "Georgian" => guess("Georgian", length_confidence(letters, true)),
        "Ethiopic" => guess("Amharic", length_confidence(letters, true)),
        "Tibetan" => guess("Tibetan", length_confidence(letters, true)),
        "Mongolian" => guess("Mongolian", length_confidence(letters, true)),
        "Syriac" => guess("Syriac", length_confidence(letters, true)),
        "Thaana" => guess("Dhivehi", length_confidence(letters, true)),
        _ => guess("English", "low"),
    }
}

fn guess_latin_language(lower: &str, letters: usize) -> LangGuess {
    let has = |chars: &str| lower.chars().any(|c| chars.contains(c));
    let scores: Vec<(&str, usize)> = vec![
        ("English", stopword_score(lower, &["the", "and", "of", "to", "in", "is", "for", "with", "this", "that", "are", "from"])),
        ("Spanish", stopword_score(lower, &["el", "la", "de", "que", "y", "en", "los", "del", "una", "por", "con"])
            + if has("ñ¡¿") { 3 } else { 0 }),
        ("French", stopword_score(lower, &["le", "la", "de", "des", "et", "est", "dans", "que", "pour", "une", "sur"])
            + if has("àâçèêëîïôù") { 1 } else { 0 }),
        ("German", stopword_score(lower, &["der", "die", "das", "und", "ist", "in", "den", "von", "mit", "für", "nicht"])
            + if has("äöüß") { 2 } else { 0 }),
        ("Portuguese", stopword_score(lower, &["o", "a", "de", "que", "e", "do", "da", "em", "para", "com", "não"])
            + if has("ãõç") { 2 } else { 0 }),
        ("Italian", stopword_score(lower, &["il", "di", "che", "e", "la", "per", "un", "in", "con", "del", "sono"])),
        ("Dutch", stopword_score(lower, &["de", "het", "een", "van", "ik", "te", "dat", "die", "in", "is", "op"])),
        ("Indonesian", stopword_score(lower, &["yang", "dan", "di", "untuk", "dengan", "ini", "dari", "tidak", "adalah", "pada"])),
        ("Turkish", stopword_score(lower, &["bir", "ve", "bu", "da", "de", "için", "çok", "ile", "ne", "olarak"])
            + if has("ğış") { 3 } else { 0 }),
        ("Vietnamese", stopword_score(lower, &["và", "của", "là", "trong", "cho", "không", "được", "người"])
            + if has("ăâđêôơư") && has("áàảãạấầẩẫậéèẻẽẹíìỉĩịóòỏõọúùủũụýỳỷỹỵ") { 4 } else { 0 }),
        ("Swedish", stopword_score(lower, &["och", "det", "att", "i", "en", "jag", "hon", "som", "på", "är"])
            + if has("å") { 2 } else { 0 }),
        ("Polish", stopword_score(lower, &["i", "w", "nie", "to", "się", "na", "jest", "z", "do", "jak"])
            + if has("łżźąę") { 3 } else { 0 }),
    ];
    match best_of(&scores) {
        Some((lang, score, second)) => {
            guess(lang, length_confidence(letters, score > second && score >= 2))
        }
        None => guess("English", "low"),
    }
}

#[derive(Clone, Debug)]
pub struct TextAnalysis {
    pub script: String,
    pub secondary_script: String,
    pub script_percent: f32,
    pub language: String,
    pub native_name: String,
    pub language_confidence: &'static str,
}

pub fn analyze_text(text: &str) -> TextAnalysis {
    let profile = script_profile(text);
    let lang = guess_language(text);
    TextAnalysis {
        script: profile.first().map(|s| s.script.to_string())
            .unwrap_or_else(|| "Common".into()),
        secondary_script: profile.get(1).map(|s| s.script.to_string())
            .unwrap_or_default(),
        script_percent: profile.first().map(|s| s.percent).unwrap_or(0.0),
        language: lang.language,
        native_name: lang.native_name,
        language_confidence: lang.confidence,
    }
}

/// Scripts covered by a set of characters (for font coverage report).
pub fn coverage_scripts(chars: &[char]) -> Vec<String> {
    let mut seen: Vec<&'static str> = Vec::new();
    for &c in chars {
        if let Some(s) = script_of_char(c) {
            if !seen.contains(&s) {
                seen.push(s);
            }
        }
    }
    seen.iter().map(|s| s.to_string()).collect()
}

// ---------------------------------------------------------------------
// BaseFont parsing
// ---------------------------------------------------------------------

#[derive(Clone, Debug)]
pub struct ParsedFontName {
    pub raw: String,
    pub stripped: String, // subset tag removed
    pub family: String,
    pub style: String,    // e.g. "Bold Italic", "Regular"
    pub weight: u32,      // 100..900 estimate
    pub bold: bool,
    pub italic: bool,
    pub condensed: bool,
    pub subset: bool,
}

fn split_camel(s: &str) -> String {
    let mut out = String::new();
    let chars: Vec<char> = s.chars().collect();
    for i in 0..chars.len() {
        let c = chars[i];
        if i > 0 && c.is_uppercase() {
            let prev = chars[i - 1];
            let next_lower = chars.get(i + 1).map(|n| n.is_lowercase()).unwrap_or(false);
            if prev.is_lowercase() || prev.is_ascii_digit() || (prev.is_uppercase() && next_lower) {
                out.push(' ');
            }
        }
        out.push(c);
    }
    out
}

pub fn parse_base_font(raw: &str) -> ParsedFontName {
    let bytes = raw.as_bytes();
    let subset = bytes.len() >= 8 && bytes[6] == b'+'
        && bytes[..6].iter().all(|c| c.is_ascii_uppercase());
    let stripped = if subset { raw[7..].to_string() } else { raw.to_string() };

    // Normalise separators, then camel-split each token. Compound
    // style words are protected first so SemiBold stays one token.
    let protected = stripped
        .replace("SemiBold", "Semibold")
        .replace("DemiBold", "Demibold")
        .replace("ExtraBold", "Extrabold")
        .replace("UltraBold", "Ultrabold")
        .replace("ExtraLight", "Extralight")
        .replace("UltraLight", "Ultralight");
    let cleaned = protected.replace([',', '-', '_'], " ");
    let mut tokens: Vec<String> = Vec::new();
    for tok in cleaned.split_whitespace() {
        for part in split_camel(tok).split_whitespace() {
            tokens.push(part.to_string());
        }
    }

    let mut family_tokens: Vec<String> = Vec::new();
    let mut style_tokens: Vec<String> = Vec::new();
    let mut weight: u32 = 400;
    let mut bold = false;
    let mut italic = false;
    let mut condensed = false;

    for tok in &tokens {
        let t = tok.to_lowercase();
        let (w, is_style): (Option<u32>, bool) = match t.as_str() {
            "thin" => (Some(100), true),
            "extralight" | "ultralight" => (Some(200), true),
            "light" => (Some(300), true),
            "regular" | "normal" => (Some(400), true),
            "medium" => (Some(500), true),
            "semibold" | "demibold" | "demi" => (Some(600), true),
            "bold" => (Some(700), true),
            "extrabold" | "ultrabold" => (Some(800), true),
            "black" | "heavy" => (Some(900), true),
            "italic" | "oblique" | "it" => (None, true),
            "condensed" | "narrow" | "compressed" => (None, true),
            // Foundry/format suffixes, not part of the family name.
            "mt" | "ps" | "std" | "pro" | "lt" | "com" | "ttf" | "otf" => (None, true),
            _ => (None, false),
        };
        if is_style {
            if let Some(w) = w {
                if w != 400 || weight == 400 {
                    weight = w;
                }
                if w >= 600 {
                    bold = true;
                }
            }
            match t.as_str() {
                "italic" | "oblique" | "it" => {
                    italic = true;
                    style_tokens.push("Italic".into());
                }
                "condensed" | "narrow" | "compressed" => {
                    condensed = true;
                    style_tokens.push("Condensed".into());
                }
                "mt" | "ps" | "std" | "pro" | "lt" | "com" | "ttf" | "otf" => {}
                "regular" | "normal" => {}
                _ => {
                    let mut label = tok.clone();
                    if let Some(first) = label.get_mut(0..1) {
                        first.make_ascii_uppercase();
                    }
                    style_tokens.push(label);
                }
            }
        } else {
            family_tokens.push(tok.clone());
        }
    }

    let family = if family_tokens.is_empty() {
        stripped.clone()
    } else {
        family_tokens.join(" ")
    };
    let style = if style_tokens.is_empty() {
        "Regular".to_string()
    } else {
        style_tokens.join(" ")
    };
    ParsedFontName {
        raw: raw.to_string(),
        stripped,
        family,
        style,
        weight,
        bold,
        italic,
        condensed,
        subset,
    }
}

fn normalize_key(s: &str) -> String {
    s.chars().filter(|c| c.is_ascii_alphanumeric())
        .collect::<String>().to_lowercase()
}

/// Generic/obfuscated names where only fingerprinting can help.
pub fn is_generic_name(family: &str) -> bool {
    let n = normalize_key(family);
    if n.is_empty() || n == "unknown" || n == "font" || n == "custom"
        || n == "untitled" || n == "default" || n == "subset"
    {
        return true;
    }
    // F1, TT2, CIDFont+F1 style resource-ish names.
    if n.len() <= 4 && n.chars().next().map(|c| c.is_ascii_alphabetic()).unwrap_or(false)
        && n.chars().skip(1).all(|c| c.is_ascii_digit())
    {
        return true;
    }
    // Pure hex / no vowels and long: likely obfuscated.
    if n.len() >= 8 && n.chars().all(|c| c.is_ascii_hexdigit()) {
        return true;
    }
    if n.len() >= 7 && !n.chars().any(|c| "aeiou".contains(c)) {
        return true;
    }
    false
}

// ---------------------------------------------------------------------
// Legacy encoding fonts (Bijoy etc.)
// ---------------------------------------------------------------------

/// Returns (script, user-facing label) for legacy-encoded fonts whose
/// text bytes are NOT Unicode (they look like garbled Latin).
pub fn legacy_info(raw_base_font: &str) -> Option<(&'static str, &'static str)> {
    let n = normalize_key(&parse_base_font(raw_base_font).stripped);
    let bangla_legacy = ["sutonnymj", "bijoy", "sutonny", "banglabijoy", "bng"];
    let hindi_legacy = ["krutidev", "chanakya", "devlys", "shreedev", "walkmanchanakya",
                        "ismdev", "taunagari", "agra", "dvtt"];
    let tamil_legacy = ["taml", "bamini", "tam"];
    if bangla_legacy.iter().any(|k| n.contains(k)) {
        return Some(("Bengali", "Bangla (Bijoy legacy encoding)"));
    }
    if hindi_legacy.iter().any(|k| n.contains(k)) {
        return Some(("Devanagari", "Hindi (legacy encoding)"));
    }
    if tamil_legacy.iter().any(|k| n == *k) {
        return Some(("Tamil", "Tamil (legacy encoding)"));
    }
    None
}

/// Heuristic: Latin-codepoint text full of Bijoy mapping characters.
pub fn looks_like_bijoy_text(text: &str) -> bool {
    if text.chars().any(|c| script_of_char(c) == Some("Bengali")) {
        return false;
    }
    let markers = text.chars()
        .filter(|c| "‡ˆ˜¸µ¶·†‡".contains(*c))
        .count();
    markers >= 2
}

// ---------------------------------------------------------------------
// Known-font database
// ---------------------------------------------------------------------

struct KnownFont {
    keys: &'static [&'static str],
    canonical: &'static str,
    category: &'static str, // Serif | Sans | Mono | Display
    scripts: &'static [&'static str],
    languages: &'static [&'static str],
}

const KNOWN_FONTS: &[KnownFont] = &[
    // Bangla
    KnownFont { keys: &["kalpurush"], canonical: "Kalpurush", category: "Serif", scripts: &["Bengali", "Latin"], languages: &["Bengali"] },
    KnownFont { keys: &["sutonnymj"], canonical: "SutonnyMJ", category: "Serif", scripts: &["Bengali"], languages: &["Bengali"] },
    KnownFont { keys: &["hindsiliguri"], canonical: "Hind Siliguri", category: "Sans", scripts: &["Bengali", "Latin"], languages: &["Bengali"] },
    KnownFont { keys: &["solaimanlipi"], canonical: "SolaimanLipi", category: "Sans", scripts: &["Bengali", "Latin"], languages: &["Bengali"] },
    KnownFont { keys: &["nikosh"], canonical: "Nikosh", category: "Sans", scripts: &["Bengali", "Latin"], languages: &["Bengali"] },
    KnownFont { keys: &["vrinda"], canonical: "Vrinda", category: "Sans", scripts: &["Bengali"], languages: &["Bengali"] },
    KnownFont { keys: &["shonarbangla"], canonical: "Shonar Bangla", category: "Sans", scripts: &["Bengali"], languages: &["Bengali"] },
    KnownFont { keys: &["siyamrupali"], canonical: "Siyam Rupali", category: "Sans", scripts: &["Bengali", "Latin"], languages: &["Bengali"] },
    KnownFont { keys: &["adorsholipi"], canonical: "AdorshoLipi", category: "Sans", scripts: &["Bengali", "Latin"], languages: &["Bengali"] },
    KnownFont { keys: &["banglamn"], canonical: "Bangla MN", category: "Sans", scripts: &["Bengali"], languages: &["Bengali"] },
    KnownFont { keys: &["balooda"], canonical: "Baloo Da 2", category: "Display", scripts: &["Bengali", "Latin"], languages: &["Bengali"] },
    KnownFont { keys: &["tirobangla"], canonical: "Tiro Bangla", category: "Serif", scripts: &["Bengali", "Latin"], languages: &["Bengali"] },
    // Hindi / Devanagari
    KnownFont { keys: &["mangal"], canonical: "Mangal", category: "Sans", scripts: &["Devanagari"], languages: &["Hindi", "Marathi", "Nepali"] },
    KnownFont { keys: &["nirmalaui", "nirmala"], canonical: "Nirmala UI", category: "Sans", scripts: &["Devanagari", "Bengali", "Tamil", "Telugu", "Kannada", "Malayalam", "Gujarati", "Gurmukhi", "Odia", "Sinhala", "Latin"], languages: &["Hindi", "Bengali"] },
    KnownFont { keys: &["krutidev"], canonical: "Kruti Dev", category: "Sans", scripts: &["Devanagari"], languages: &["Hindi"] },
    KnownFont { keys: &["chanakya"], canonical: "Chanakya", category: "Serif", scripts: &["Devanagari"], languages: &["Hindi"] },
    KnownFont { keys: &["tirodevanagari"], canonical: "Tiro Devanagari", category: "Serif", scripts: &["Devanagari", "Latin"], languages: &["Hindi", "Marathi", "Nepali", "Sanskrit"] },
    KnownFont { keys: &["hindvadodara"], canonical: "Hind Vadodara", category: "Sans", scripts: &["Gujarati", "Latin"], languages: &["Gujarati"] },
    KnownFont { keys: &["hindmadurai"], canonical: "Hind Madurai", category: "Sans", scripts: &["Tamil", "Latin"], languages: &["Tamil"] },
    KnownFont { keys: &["hindguntur"], canonical: "Hind Guntur", category: "Sans", scripts: &["Telugu", "Latin"], languages: &["Telugu"] },
    KnownFont { keys: &["hindmysuru"], canonical: "Hind Mysuru", category: "Sans", scripts: &["Kannada", "Latin"], languages: &["Kannada"] },
    KnownFont { keys: &["hindjalandhar"], canonical: "Hind Jalandhar", category: "Sans", scripts: &["Gurmukhi", "Latin"], languages: &["Punjabi"] },
    KnownFont { keys: &["hind"], canonical: "Hind", category: "Sans", scripts: &["Devanagari", "Latin"], languages: &["Hindi", "Marathi", "Nepali"] },
    // Arabic / Urdu
    KnownFont { keys: &["amiri"], canonical: "Amiri", category: "Serif", scripts: &["Arabic"], languages: &["Arabic", "Urdu", "Persian"] },
    KnownFont { keys: &["scheherazade"], canonical: "Scheherazade New", category: "Serif", scripts: &["Arabic"], languages: &["Arabic", "Urdu"] },
    KnownFont { keys: &["traditionalarabic"], canonical: "Traditional Arabic", category: "Serif", scripts: &["Arabic"], languages: &["Arabic"] },
    KnownFont { keys: &["jameelnoorinastaleeq", "jameel"], canonical: "Jameel Noori Nastaleeq", category: "Serif", scripts: &["Arabic"], languages: &["Urdu"] },
    KnownFont { keys: &["notonastaliqurdu", "notonastaliq"], canonical: "Noto Nastaliq Urdu", category: "Serif", scripts: &["Arabic"], languages: &["Urdu"] },
    KnownFont { keys: &["notonaskharabic", "notonaskh"], canonical: "Noto Naskh Arabic", category: "Serif", scripts: &["Arabic"], languages: &["Arabic", "Urdu", "Persian"] },
    // Latin staples
    KnownFont { keys: &["timesnewroman"], canonical: "Times New Roman", category: "Serif", scripts: &["Latin", "Greek", "Cyrillic"], languages: &["English"] },
    KnownFont { keys: &["times"], canonical: "Times", category: "Serif", scripts: &["Latin"], languages: &["English"] },
    KnownFont { keys: &["arial"], canonical: "Arial", category: "Sans", scripts: &["Latin", "Greek", "Cyrillic", "Hebrew", "Arabic"], languages: &["English"] },
    KnownFont { keys: &["helvetica"], canonical: "Helvetica", category: "Sans", scripts: &["Latin", "Greek", "Cyrillic"], languages: &["English"] },
    KnownFont { keys: &["couriernew"], canonical: "Courier New", category: "Mono", scripts: &["Latin", "Greek", "Cyrillic"], languages: &["English"] },
    KnownFont { keys: &["courier"], canonical: "Courier", category: "Mono", scripts: &["Latin"], languages: &["English"] },
    KnownFont { keys: &["roboto"], canonical: "Roboto", category: "Sans", scripts: &["Latin", "Greek", "Cyrillic"], languages: &["English"] },
    KnownFont { keys: &["inter"], canonical: "Inter", category: "Sans", scripts: &["Latin", "Greek", "Cyrillic"], languages: &["English"] },
    KnownFont { keys: &["poppins"], canonical: "Poppins", category: "Sans", scripts: &["Latin", "Devanagari"], languages: &["English", "Hindi"] },
    KnownFont { keys: &["montserrat"], canonical: "Montserrat", category: "Sans", scripts: &["Latin", "Cyrillic"], languages: &["English"] },
    KnownFont { keys: &["opensans"], canonical: "Open Sans", category: "Sans", scripts: &["Latin", "Greek", "Cyrillic"], languages: &["English"] },
    KnownFont { keys: &["lato"], canonical: "Lato", category: "Sans", scripts: &["Latin"], languages: &["English"] },
    KnownFont { keys: &["georgia"], canonical: "Georgia", category: "Serif", scripts: &["Latin", "Greek", "Cyrillic"], languages: &["English"] },
    KnownFont { keys: &["verdana"], canonical: "Verdana", category: "Sans", scripts: &["Latin", "Greek", "Cyrillic"], languages: &["English"] },
    KnownFont { keys: &["calibri"], canonical: "Calibri", category: "Sans", scripts: &["Latin", "Greek", "Cyrillic"], languages: &["English"] },
    KnownFont { keys: &["cambria"], canonical: "Cambria", category: "Serif", scripts: &["Latin", "Greek", "Cyrillic"], languages: &["English"] },
    KnownFont { keys: &["garamond"], canonical: "Garamond", category: "Serif", scripts: &["Latin"], languages: &["English"] },
    KnownFont { keys: &["playfairdisplay"], canonical: "Playfair Display", category: "Display", scripts: &["Latin", "Cyrillic"], languages: &["English"] },
    KnownFont { keys: &["oswald"], canonical: "Oswald", category: "Sans", scripts: &["Latin", "Cyrillic"], languages: &["English"] },
    KnownFont { keys: &["bebasneue"], canonical: "Bebas Neue", category: "Display", scripts: &["Latin"], languages: &["English"] },
    KnownFont { keys: &["symbol"], canonical: "Symbol", category: "Display", scripts: &["Greek"], languages: &["Greek"] },
    KnownFont { keys: &["zapfdingbats"], canonical: "ZapfDingbats", category: "Display", scripts: &["Common"], languages: &["English"] },
    // Other scripts, named families
    KnownFont { keys: &["latha"], canonical: "Latha", category: "Sans", scripts: &["Tamil"], languages: &["Tamil"] },
    KnownFont { keys: &["gautami"], canonical: "Gautami", category: "Sans", scripts: &["Telugu"], languages: &["Telugu"] },
    KnownFont { keys: &["tunga"], canonical: "Tunga", category: "Sans", scripts: &["Kannada"], languages: &["Kannada"] },
    KnownFont { keys: &["kartika"], canonical: "Kartika", category: "Sans", scripts: &["Malayalam"], languages: &["Malayalam"] },
    KnownFont { keys: &["shruti"], canonical: "Shruti", category: "Sans", scripts: &["Gujarati"], languages: &["Gujarati"] },
    KnownFont { keys: &["raavi"], canonical: "Raavi", category: "Sans", scripts: &["Gurmukhi"], languages: &["Punjabi"] },
    KnownFont { keys: &["kalinga"], canonical: "Kalinga", category: "Sans", scripts: &["Odia"], languages: &["Odia"] },
    KnownFont { keys: &["iskoola"], canonical: "Iskoola Pota", category: "Sans", scripts: &["Sinhala"], languages: &["Sinhala"] },
    KnownFont { keys: &["leelawadee"], canonical: "Leelawadee UI", category: "Sans", scripts: &["Thai", "Lao", "Khmer"], languages: &["Thai"] },
    KnownFont { keys: &["myanmartext"], canonical: "Myanmar Text", category: "Sans", scripts: &["Myanmar"], languages: &["Burmese"] },
    KnownFont { keys: &["david"], canonical: "David", category: "Serif", scripts: &["Hebrew"], languages: &["Hebrew"] },
    KnownFont { keys: &["simsun"], canonical: "SimSun", category: "Serif", scripts: &["Han", "Latin"], languages: &["Chinese"] },
    KnownFont { keys: &["microsoftyahei"], canonical: "Microsoft YaHei", category: "Sans", scripts: &["Han", "Latin"], languages: &["Chinese"] },
    KnownFont { keys: &["malgungothic"], canonical: "Malgun Gothic", category: "Sans", scripts: &["Hangul", "Latin"], languages: &["Korean"] },
    KnownFont { keys: &["msgothic"], canonical: "MS Gothic", category: "Sans", scripts: &["Han", "Hiragana", "Katakana"], languages: &["Japanese"] },
    KnownFont { keys: &["yugothic"], canonical: "Yu Gothic", category: "Sans", scripts: &["Han", "Hiragana", "Katakana"], languages: &["Japanese"] },
];

/// Script suffixes used by Noto/Hind/Tiro pattern names:
/// normalized suffix -> (display, script, language)
const SCRIPT_SUFFIXES: &[(&str, &str, &str, &str)] = &[
    ("bengali", "Bengali", "Bengali", "Bengali"),
    ("devanagari", "Devanagari", "Devanagari", "Hindi"),
    ("tamil", "Tamil", "Tamil", "Tamil"),
    ("telugu", "Telugu", "Telugu", "Telugu"),
    ("kannada", "Kannada", "Kannada", "Kannada"),
    ("malayalam", "Malayalam", "Malayalam", "Malayalam"),
    ("gujarati", "Gujarati", "Gujarati", "Gujarati"),
    ("gurmukhi", "Gurmukhi", "Gurmukhi", "Punjabi"),
    ("oriya", "Oriya", "Odia", "Odia"),
    ("odia", "Odia", "Odia", "Odia"),
    ("sinhala", "Sinhala", "Sinhala", "Sinhala"),
    ("thai", "Thai", "Thai", "Thai"),
    ("lao", "Lao", "Lao", "Lao"),
    ("khmer", "Khmer", "Khmer", "Khmer"),
    ("myanmar", "Myanmar", "Myanmar", "Burmese"),
    ("hebrew", "Hebrew", "Hebrew", "Hebrew"),
    ("arabic", "Arabic", "Arabic", "Arabic"),
    ("armenian", "Armenian", "Armenian", "Armenian"),
    ("georgian", "Georgian", "Georgian", "Georgian"),
    ("ethiopic", "Ethiopic", "Ethiopic", "Amharic"),
    ("tibetan", "Tibetan", "Tibetan", "Tibetan"),
    ("mongolian", "Mongolian", "Mongolian", "Mongolian"),
    ("syriac", "Syriac", "Syriac", "Syriac"),
    ("thaana", "Thaana", "Thaana", "Dhivehi"),
    ("cjk", "CJK", "Han", "Chinese"),
    ("sc", "SC", "Han", "Chinese"),
    ("tc", "TC", "Han", "Chinese"),
    ("jp", "JP", "Han", "Japanese"),
    ("kr", "KR", "Hangul", "Korean"),
];

fn pattern_match(norm_family: &str) -> Option<(String, &'static str, Vec<String>, Vec<String>)> {
    // Returns (canonical, category, scripts, languages)
    for (prefix, display_prefix, category) in [
        ("notosans", "Noto Sans", "Sans"),
        ("notoserif", "Noto Serif", "Serif"),
        ("noto", "Noto", "Sans"),
        ("tiro", "Tiro", "Serif"),
    ] {
        if let Some(rest) = norm_family.strip_prefix(prefix) {
            if rest.is_empty() {
                return Some((display_prefix.to_string(), category,
                             vec!["Latin".into()], vec!["English".into()]));
            }
            for (suffix, display, script, language) in SCRIPT_SUFFIXES {
                if rest == *suffix || rest.starts_with(suffix) {
                    return Some((
                        format!("{} {}", display_prefix, display),
                        category,
                        vec![script.to_string(), "Latin".into()],
                        vec![language.to_string()],
                    ));
                }
            }
        }
    }
    None
}

fn known_match(norm_family: &str) -> Option<&'static KnownFont> {
    let mut best: Option<(&KnownFont, usize)> = None;
    for font in KNOWN_FONTS {
        for key in font.keys {
            let hit = norm_family == *key
                || norm_family.starts_with(key)
                || (key.len() >= 5 && norm_family.contains(key));
            if hit && best.map(|(_, l)| key.len() > l).unwrap_or(true) {
                best = Some((font, key.len()));
            }
        }
    }
    best.map(|(f, _)| f)
}

/// Foundry/format suffixes (ArialMT, TimesNewRomanPS) mark an alias name.
fn has_foundry_suffix(stripped: &str) -> bool {
    let cleaned = stripped.replace([',', '-', '_'], " ");
    cleaned.split_whitespace().any(|tok| {
        split_camel(tok).split_whitespace().any(|part| {
            matches!(part.to_lowercase().as_str(),
                     "mt" | "ps" | "std" | "pro" | "lt" | "com")
        })
    })
}

fn category_hint(family: &str, serif_flag: bool) -> &'static str {
    let n = normalize_key(family);
    if ["mono", "courier", "consolas", "menlo", "typewriter"].iter().any(|k| n.contains(k)) {
        "Mono"
    } else if ["serif", "times", "georgia", "garamond", "book", "roman", "cambria",
               "palatino", "playfair"].iter().any(|k| n.contains(k)) || serif_flag {
        "Serif"
    } else if ["display", "bebas", "poster"].iter().any(|k| n.contains(k)) {
        "Display"
    } else {
        "Sans"
    }
}

// ---------------------------------------------------------------------
// Metric fingerprint fallback
// ---------------------------------------------------------------------

#[derive(Clone, Debug, Default)]
pub struct MetricProfile {
    pub avg_width: f32,               // 1000-em units, 0 = unknown
    pub probe: HashMap<char, f32>,    // char -> width (1000 em)
    pub cap_height: f32,
    pub x_height: f32,
    pub stem_v: f32,
    pub italic_angle: f32,
    pub serif: bool,
    pub bbox_height: f32,             // y_max - y_min, 1000 em
}

struct RefProfile {
    name: &'static str,
    category: &'static str,
    scripts: &'static [&'static str],
    languages: &'static [&'static str],
    avg_width: f32,
    // space, i, m, W, H, 0, a, e
    probe: [f32; 8],
    cap_height: f32,
    x_height: f32,
    stem_v: f32,
    serif: bool,
}

const PROBE_CHARS: [char; 8] = [' ', 'i', 'm', 'W', 'H', '0', 'a', 'e'];

const REF_PROFILES: &[RefProfile] = &[
    RefProfile { name: "Helvetica / Arial", category: "Sans", scripts: &["Latin"], languages: &["English"],
        avg_width: 550.0, probe: [278.0, 278.0, 833.0, 944.0, 722.0, 556.0, 556.0, 556.0],
        cap_height: 718.0, x_height: 523.0, stem_v: 80.0, serif: false },
    RefProfile { name: "Times / Times New Roman", category: "Serif", scripts: &["Latin"], languages: &["English"],
        avg_width: 500.0, probe: [250.0, 333.0, 778.0, 944.0, 722.0, 500.0, 444.0, 444.0],
        cap_height: 662.0, x_height: 450.0, stem_v: 70.0, serif: true },
    RefProfile { name: "Courier", category: "Mono", scripts: &["Latin"], languages: &["English"],
        avg_width: 600.0, probe: [600.0, 600.0, 600.0, 600.0, 600.0, 600.0, 600.0, 600.0],
        cap_height: 562.0, x_height: 426.0, stem_v: 90.0, serif: true },
    RefProfile { name: "Roboto", category: "Sans", scripts: &["Latin"], languages: &["English"],
        avg_width: 530.0, probe: [249.0, 227.0, 864.0, 944.0, 710.0, 556.0, 534.0, 534.0],
        cap_height: 710.0, x_height: 528.0, stem_v: 82.0, serif: false },
    RefProfile { name: "Georgia", category: "Serif", scripts: &["Latin"], languages: &["English"],
        avg_width: 540.0, probe: [250.0, 278.0, 889.0, 1000.0, 722.0, 556.0, 500.0, 500.0],
        cap_height: 692.0, x_height: 481.0, stem_v: 78.0, serif: true },
    RefProfile { name: "Verdana", category: "Sans", scripts: &["Latin"], languages: &["English"],
        avg_width: 600.0, probe: [318.0, 273.0, 909.0, 1000.0, 727.0, 636.0, 591.0, 591.0],
        cap_height: 727.0, x_height: 545.0, stem_v: 95.0, serif: false },
    RefProfile { name: "Calibri", category: "Sans", scripts: &["Latin"], languages: &["English"],
        avg_width: 480.0, probe: [226.0, 226.0, 773.0, 905.0, 603.0, 500.0, 479.0, 479.0],
        cap_height: 640.0, x_height: 460.0, stem_v: 65.0, serif: false },
    RefProfile { name: "Inter", category: "Sans", scripts: &["Latin"], languages: &["English"],
        avg_width: 560.0, probe: [260.0, 260.0, 880.0, 960.0, 720.0, 600.0, 560.0, 560.0],
        cap_height: 720.0, x_height: 540.0, stem_v: 85.0, serif: false },
    RefProfile { name: "Poppins", category: "Sans", scripts: &["Latin", "Devanagari"], languages: &["English", "Hindi"],
        avg_width: 580.0, probe: [260.0, 260.0, 920.0, 980.0, 720.0, 620.0, 620.0, 580.0],
        cap_height: 700.0, x_height: 540.0, stem_v: 90.0, serif: false },
    RefProfile { name: "Open Sans", category: "Sans", scripts: &["Latin"], languages: &["English"],
        avg_width: 550.0, probe: [278.0, 278.0, 889.0, 944.0, 729.0, 556.0, 549.0, 549.0],
        cap_height: 729.0, x_height: 536.0, stem_v: 80.0, serif: false },
    RefProfile { name: "Noto Sans Bengali", category: "Sans", scripts: &["Bengali"], languages: &["Bengali"],
        avg_width: 620.0, probe: [260.0, 260.0, 880.0, 960.0, 700.0, 600.0, 560.0, 560.0],
        cap_height: 700.0, x_height: 520.0, stem_v: 85.0, serif: false },
    RefProfile { name: "Hind Siliguri", category: "Sans", scripts: &["Bengali"], languages: &["Bengali"],
        avg_width: 600.0, probe: [250.0, 250.0, 860.0, 940.0, 690.0, 580.0, 540.0, 540.0],
        cap_height: 690.0, x_height: 510.0, stem_v: 80.0, serif: false },
    RefProfile { name: "Noto Sans Devanagari", category: "Sans", scripts: &["Devanagari"], languages: &["Hindi"],
        avg_width: 620.0, probe: [260.0, 260.0, 880.0, 960.0, 700.0, 600.0, 560.0, 560.0],
        cap_height: 700.0, x_height: 520.0, stem_v: 85.0, serif: false },
    RefProfile { name: "Mangal", category: "Sans", scripts: &["Devanagari"], languages: &["Hindi"],
        avg_width: 600.0, probe: [250.0, 250.0, 850.0, 930.0, 680.0, 570.0, 530.0, 530.0],
        cap_height: 680.0, x_height: 500.0, stem_v: 78.0, serif: false },
    RefProfile { name: "Noto Naskh Arabic", category: "Serif", scripts: &["Arabic"], languages: &["Arabic"],
        avg_width: 560.0, probe: [250.0, 250.0, 840.0, 920.0, 680.0, 560.0, 520.0, 520.0],
        cap_height: 680.0, x_height: 480.0, stem_v: 70.0, serif: true },
    RefProfile { name: "Noto Sans Tamil", category: "Sans", scripts: &["Tamil"], languages: &["Tamil"],
        avg_width: 640.0, probe: [260.0, 260.0, 900.0, 970.0, 700.0, 600.0, 570.0, 570.0],
        cap_height: 700.0, x_height: 520.0, stem_v: 88.0, serif: false },
];

/// Best fingerprint match: (reference, confidence percent 0..100).
pub fn fingerprint(m: &MetricProfile) -> Option<(&'static RefProfile, u32)> {
    let mut best: Option<(&RefProfile, f32)> = None; // (ref, distance 0..~1)
    for r in REF_PROFILES {
        let mut dist = 0f32;
        let mut weight = 0f32;
        let mut add = |value: f32, reference: f32, scale: f32, w: f32| {
            if value > 0.0 && reference > 0.0 {
                dist += ((value - reference).abs() / scale).min(1.5) * w;
                weight += w;
            }
        };
        add(m.avg_width, r.avg_width, 300.0, 2.0);
        for (i, c) in PROBE_CHARS.iter().enumerate() {
            if let Some(w) = m.probe.get(c) {
                add(*w, r.probe[i], 300.0, 1.0);
            }
        }
        add(m.cap_height, r.cap_height, 300.0, 1.0);
        add(m.x_height, r.x_height, 300.0, 1.0);
        add(m.stem_v, r.stem_v, 120.0, 0.5);
        if m.serif != r.serif {
            dist += 0.35;
        }
        weight += 0.35;
        if weight < 2.0 {
            continue; // not enough signal
        }
        let d = dist / weight;
        if best.map(|(_, bd)| d < bd).unwrap_or(true) {
            best = Some((r, d));
        }
    }
    best.map(|(r, d)| {
        let conf = (100.0 - d * 160.0).clamp(5.0, 97.0) as u32;
        (r, conf)
    })
}

// ---------------------------------------------------------------------
// Font identification (exact name / alias / fingerprint / unknown)
// ---------------------------------------------------------------------

#[derive(Clone, Debug)]
pub struct FontIdentity {
    pub exact_name: String,
    pub family: String,
    pub style: String,
    pub weight: u32,
    pub category: String,
    pub scripts: Vec<String>,
    pub languages: Vec<String>,
    /// exact-name | alias | fingerprint | unknown
    pub confidence_kind: String,
    pub confidence_percent: u32,
    pub legacy_label: String, // "" when not legacy
}

pub fn identify_font(
    raw_base_font: &str,
    metrics: Option<&MetricProfile>,
    sample_text: &str,
) -> FontIdentity {
    let parsed = parse_base_font(raw_base_font);
    let norm = normalize_key(&parsed.family);
    let legacy = legacy_info(raw_base_font);
    let legacy_label = legacy.map(|(_, l)| l.to_string()).unwrap_or_default();
    let text_analysis = if sample_text.trim().is_empty() {
        None
    } else {
        Some(analyze_text(sample_text))
    };

    let mut identity = FontIdentity {
        exact_name: parsed.family.clone(),
        family: parsed.family.clone(),
        style: parsed.style.clone(),
        weight: parsed.weight,
        category: category_hint(&parsed.family,
                                metrics.map(|m| m.serif).unwrap_or(false)).to_string(),
        scripts: vec![],
        languages: vec![],
        confidence_kind: "exact-name".into(),
        confidence_percent: 100,
        legacy_label,
    };

    if is_generic_name(&parsed.family) {
        // Name tells us nothing: fingerprint fallback, honestly labelled.
        if let Some((r, conf)) = metrics.and_then(fingerprint) {
            identity.exact_name = r.name.to_string();
            identity.family = r.name.to_string();
            identity.category = r.category.to_string();
            identity.scripts = r.scripts.iter().map(|s| s.to_string()).collect();
            identity.languages = r.languages.iter().map(|s| s.to_string()).collect();
            identity.confidence_kind = "fingerprint".into();
            identity.confidence_percent = conf;
        } else {
            identity.exact_name = if parsed.family.is_empty() {
                "Unknown font".into()
            } else {
                parsed.family.clone()
            };
            identity.confidence_kind = "unknown".into();
            identity.confidence_percent = 0;
        }
    } else if let Some((canonical, category, scripts, languages)) = pattern_match(&norm) {
        identity.confidence_kind =
            if normalize_key(&canonical) == norm && !has_foundry_suffix(&parsed.stripped) { "exact-name" } else { "alias" }.into();
        identity.exact_name = canonical.clone();
        identity.family = canonical;
        identity.category = category.to_string();
        identity.scripts = scripts;
        identity.languages = languages;
    } else if let Some(known) = known_match(&norm) {
        identity.confidence_kind =
            if normalize_key(known.canonical) == norm && !has_foundry_suffix(&parsed.stripped) { "exact-name" } else { "alias" }.into();
        identity.exact_name = known.canonical.to_string();
        identity.family = known.canonical.to_string();
        identity.category = known.category.to_string();
        identity.scripts = known.scripts.iter().map(|s| s.to_string()).collect();
        identity.languages = known.languages.iter().map(|s| s.to_string()).collect();
    }

    // Legacy fonts: script/language come from the legacy mapping.
    if let Some((script, _)) = legacy {
        if !identity.scripts.iter().any(|s| s == script) {
            identity.scripts.insert(0, script.to_string());
        }
        let lang = match script {
            "Bengali" => "Bengali",
            "Devanagari" => "Hindi",
            "Tamil" => "Tamil",
            _ => "English",
        };
        if !identity.languages.iter().any(|l| l == lang) {
            identity.languages.insert(0, lang.to_string());
        }
    }

    // Fill scripts/languages from the actual text this font renders.
    if let Some(a) = text_analysis {
        if a.script != "Common" && !identity.scripts.contains(&a.script) {
            identity.scripts.push(a.script.clone());
        }
        if !identity.languages.contains(&a.language) {
            identity.languages.push(a.language.clone());
        }
    }
    if identity.scripts.is_empty() {
        identity.scripts.push("Latin".into());
    }
    if identity.languages.is_empty() {
        identity.languages.push("English".into());
    }
    identity
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn script_classifier_many_scripts() {
        let cases: &[(&str, &str)] = &[
            ("আমার নাম নায়েম", "Bengali"),
            ("मेरा नाम नायम है", "Devanagari"),
            ("Hello world", "Latin"),
            ("مرحبا بالعالم", "Arabic"),
            ("வணக்கம் உலகம்", "Tamil"),
            ("నమస్కారం ప్రపంచం", "Telugu"),
            ("ಹಲೋ ವಿಶ್ವ", "Kannada"),
            ("ഹലോ ലോകം", "Malayalam"),
            ("હેલો વિશ્વ", "Gujarati"),
            ("ਸਤਿ ਸ੍ਰੀ ਅਕਾਲ", "Gurmukhi"),
            ("ନମସ୍କାର", "Odia"),
            ("ආයුබෝවන්", "Sinhala"),
            ("สวัสดีชาวโลก", "Thai"),
            ("ສະບາຍດີ", "Lao"),
            ("សួស្តីពិភពលោក", "Khmer"),
            ("မင်္ဂလာပါ", "Myanmar"),
            ("שלום עולם", "Hebrew"),
            ("Γειά σου κόσμε", "Greek"),
            ("Привет мир", "Cyrillic"),
            ("Բարև աշխարհ", "Armenian"),
            ("გამარჯობა", "Georgian"),
            ("ሰላም ዓለም", "Ethiopic"),
            ("안녕하세요", "Hangul"),
            ("こんにちは", "Hiragana"),
            ("カタカナ", "Katakana"),
            ("你好世界", "Han"),
            ("བཀྲ་ཤིས་", "Tibetan"),
            ("ᠰᠠᠶᠨ ᠪᠠᠶᠨᠠ", "Mongolian"),
            ("ܫܠܡܐ", "Syriac"),
            ("އަދި", "Thaana"),
        ];
        assert!(cases.len() >= 15);
        for (text, expected) in cases {
            assert_eq!(primary_script(text), *expected, "text: {}", text);
        }
        // Mixed script: primary + secondary with percentages.
        let profile = script_profile("আমার নাম নায়েম হোসেন Nayem আমার বাড়ি বাংলাদেশ");
        assert_eq!(profile[0].script, "Bengali");
        assert_eq!(profile[1].script, "Latin");
        assert!(profile[0].percent > 50.0);
    }

    #[test]
    fn language_guesser() {
        assert_eq!(guess_language("আমি বাংলাদেশ থেকে এসেছি এবং আমি একজন ছাত্র").language, "Bengali");
        assert_eq!(guess_language("मेरा नाम नायम है और मैं भारत से हूँ").language, "Hindi");
        assert_eq!(guess_language("माझे नाव नायम आहे आणि मी विद्यार्थी आहे").language, "Marathi");
        assert_eq!(guess_language("میرا نام نعیم ہے اور میں طالب علم ہوں").language, "Urdu");
        assert_eq!(guess_language("هذا هو النص العربي الذي كتب في المدينة").language, "Arabic");
        assert_eq!(guess_language("the quick brown fox and the dog are in the house").language, "English");
        assert_eq!(guess_language("el zorro y el perro están en la casa de la ciudad").language, "Spanish");
        assert_eq!(guess_language("это текст на русском языке и он в городе").language, "Russian");
        assert_eq!(guess_language("це текст українською мовою і він у місті їжак").language, "Ukrainian");
        assert_eq!(guess_language("আমাৰ নাম আৰু মই ছাত্ৰ").language, "Assamese");
        // Short text must not claim high confidence.
        assert_ne!(guess_language("Hi").confidence, "high");
        assert_ne!(guess_language("নাম").confidence, "high");
    }

    #[test]
    fn base_font_parsing() {
        let p = parse_base_font("ABCDEF+Kalpurush-Bold");
        assert!(p.subset);
        assert_eq!(p.family, "Kalpurush");
        assert_eq!(p.style, "Bold");
        assert_eq!(p.weight, 700);
        assert!(p.bold);

        let p = parse_base_font("Arial,Bold");
        assert_eq!(p.family, "Arial");
        assert!(p.bold);

        let p = parse_base_font("Helvetica-BoldMT");
        assert_eq!(p.family, "Helvetica");
        assert!(p.bold);

        let p = parse_base_font("TimesNewRomanPS-BoldItalicMT");
        assert_eq!(p.family, "Times New Roman");
        assert!(p.bold && p.italic);
        assert_eq!(p.style, "Bold Italic");

        let p = parse_base_font("Roboto-Medium");
        assert_eq!(p.family, "Roboto");
        assert_eq!(p.weight, 500);

        let p = parse_base_font("NotoSansBengali-SemiBold");
        assert_eq!(p.family, "Noto Sans Bengali");
        assert_eq!(p.weight, 600);
    }

    #[test]
    fn exact_font_identification() {
        let id = identify_font("ABCDEF+Kalpurush", None, "আমার নাম");
        assert_eq!(id.exact_name, "Kalpurush");
        assert_eq!(id.confidence_kind, "exact-name");
        assert!(id.scripts.contains(&"Bengali".to_string()));
        assert!(id.languages.contains(&"Bengali".to_string()));

        let id = identify_font("SutonnyMJ", None, "Avwg evsjvq wjwL");
        assert_eq!(id.exact_name, "SutonnyMJ");
        assert!(id.legacy_label.contains("Bijoy"), "legacy: {}", id.legacy_label);

        let id = identify_font("XYZABC+NotoSansDevanagari-Bold", None, "मेरा नाम");
        assert_eq!(id.exact_name, "Noto Sans Devanagari");
        assert_eq!(id.style, "Bold");
        assert!(id.scripts.contains(&"Devanagari".to_string()));
        assert!(id.languages.contains(&"Hindi".to_string()));

        let id = identify_font("ArialMT", None, "Hello");
        assert_eq!(id.exact_name, "Arial");
        assert_eq!(id.confidence_kind, "alias");

        let id = identify_font("KrutiDev010", None, "esjk uke");
        assert!(id.legacy_label.contains("legacy"));

        // Clear but unknown family name is still the exact name from the PDF.
        let id = identify_font("MyCustomDisplayFont-Bold", None, "Hello world");
        assert_eq!(id.confidence_kind, "exact-name");
        assert_eq!(id.exact_name, "My Custom Display Font");
    }

    #[test]
    fn fingerprint_fallback_is_labelled() {
        // Synthetic Helvetica-like metrics, generic name.
        let mut probe = HashMap::new();
        probe.insert(' ', 278.0);
        probe.insert('i', 278.0);
        probe.insert('m', 833.0);
        probe.insert('W', 944.0);
        probe.insert('H', 722.0);
        probe.insert('0', 556.0);
        probe.insert('a', 556.0);
        probe.insert('e', 556.0);
        let metrics = MetricProfile {
            avg_width: 550.0,
            probe,
            cap_height: 718.0,
            x_height: 523.0,
            stem_v: 80.0,
            italic_angle: 0.0,
            serif: false,
            bbox_height: 1000.0,
        };
        let (r, conf) = fingerprint(&metrics).expect("fingerprint match");
        assert!(r.name.contains("Helvetica"), "matched {}", r.name);
        assert!(conf >= 80, "confidence {}", conf);

        let id = identify_font("F1", Some(&metrics), "Hello world this is text");
        assert_eq!(id.confidence_kind, "fingerprint");
        assert!(id.exact_name.contains("Helvetica"));
        assert!(id.confidence_percent >= 80);

        // Generic name, no metrics: unknown, not faked.
        let id = identify_font("ABCDEE+Custom", None, "");
        assert_eq!(id.confidence_kind, "unknown");
    }

    #[test]
    fn coverage_scripts_counting() {
        let chars: Vec<char> = "অআকখ abcd ०१२".chars().collect();
        let scripts = coverage_scripts(&chars);
        assert!(scripts.contains(&"Bengali".to_string()));
        assert!(scripts.contains(&"Latin".to_string()));
        assert!(scripts.contains(&"Devanagari".to_string()));
    }
}
