use serde::{Deserialize, Serialize};

/// Exact content-stream location of a shown-text operator, so apply can
/// rewrite it in place (no cover rect, background untouched).
/// stream: "page:<contentsIndex>" or "form:<objNum>:<genNum>".
#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct OpLocation {
    pub stream: String,
    pub op: usize,
}

#[derive(Serialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct Block {
    pub id: usize,
    pub page: usize,
    pub text: String,
    /// Left edge, PDF points, origin bottom-left.
    pub x: f32,
    /// Baseline y from page bottom, PDF points.
    pub baseline_y: f32,
    pub width: f32,
    pub height: f32,
    pub font_name: String,
    pub font_size: f32,
    pub bold: bool,
    pub italic: bool,
    pub kind: i32,
    pub color_rgb: i32,
    pub resource_name: String,
    pub subset: bool,
    pub embedded: bool,
    /// Operator locations this block came from (in-place edit targets).
    pub locations: Vec<OpLocation>,
    /// Raw Tf size in the content stream (fontSize is effective size).
    pub raw_font_size: f32,
    /// Original Tz horizontal scaling (percent).
    pub orig_tz: f32,
    pub in_form: bool,
    // --- v2.1 detection ---
    pub script: String,
    pub secondary_script: String,
    pub script_percent: f32,
    pub language: String,
    pub language_native: String,
    pub language_confidence: String,
    pub font_exact_name: String,
    pub font_confidence_kind: String,
    pub legacy_label: String,
    /// Characters this font can render (coverage), for live edit warnings.
    pub coverage_chars: String,
    pub glyph_count: usize,
}

#[derive(Serialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct PageOut {
    pub width: f32,
    pub height: f32,
    pub blocks: Vec<Block>,
}

#[derive(Serialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct FontOut {
    pub name: String,
    pub subtype: String,
    pub embedded: bool,
    pub subset: bool,
    pub pages: usize,
    // --- v2.1 exact font detection report ---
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
    pub legacy_label: String,
    pub encoding: String,
    pub embedded_kind: String,
    pub to_unicode: bool,
    pub glyph_count: usize,
    pub coverage_scripts: Vec<String>,
    pub coverage_sample: String,
    pub used_on_pages: Vec<usize>,
    pub metrics: String,
}

#[derive(Serialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct LangShare {
    pub language: String,
    pub native_name: String,
    pub script: String,
    pub percent: f32,
    pub blocks: usize,
}

#[derive(Serialize, Debug)]
#[serde(rename_all = "camelCase")]
pub struct ExtractOut {
    pub ok: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub error: Option<String>,
    pub encrypted: bool,
    pub pages: Vec<PageOut>,
    pub fonts: Vec<FontOut>,
    pub languages: Vec<LangShare>,
}

impl ExtractOut {
    pub fn err(msg: impl Into<String>) -> Self {
        ExtractOut { ok: false, error: Some(msg.into()), encrypted: false, pages: vec![], fonts: vec![], languages: vec![] }
    }
}

pub const KIND_SANS: i32 = 0;
pub const KIND_SERIF: i32 = 1;
pub const KIND_MONO: i32 = 2;
pub const KIND_BANGLA: i32 = 3;

pub fn is_bold_name(name: &str) -> bool {
    let n = name.to_lowercase();
    ["bold", "black", "heavy", "semibold", "demi"].iter().any(|k| n.contains(k))
}

pub fn is_italic_name(name: &str) -> bool {
    let n = name.to_lowercase();
    n.contains("italic") || n.contains("oblique")
}

pub fn is_subset_name(name: &str) -> bool {
    let b = name.as_bytes();
    b.len() >= 8 && b[6] == b'+' && b[..6].iter().all(|c| c.is_ascii_uppercase())
}

pub fn has_bangla(s: &str) -> bool {
    s.chars().any(|c| ('\u{0980}'..='\u{09FF}').contains(&c))
}

pub fn classify(font_name: &str, text: &str) -> i32 {
    if has_bangla(text) {
        return KIND_BANGLA;
    }
    let n = font_name.to_lowercase();
    if ["bengali", "bangla", "kalpurush", "sutonny", "solaiman", "hindsiliguri", "hind siliguri"]
        .iter().any(|k| n.contains(k)) {
        return KIND_BANGLA;
    }
    if ["courier", "mono", "consolas", "menlo"].iter().any(|k| n.contains(k)) {
        return KIND_MONO;
    }
    if ["times", "serif", "georgia", "garamond", "book", "roman", "cambria", "palatino"]
        .iter().any(|k| n.contains(k)) {
        return KIND_SERIF;
    }
    KIND_SANS
}

#[derive(Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct EditIn {
    #[serde(rename = "type")]
    pub edit_type: i32, // 0 replace, 1 delete, 2 add
    pub page: usize,
    #[serde(default)]
    pub old_text: String,
    #[serde(default)]
    pub new_text: String,
    pub x: f32,
    pub baseline_y: f32,
    #[serde(default)]
    pub width: f32,
    #[serde(default)]
    pub height: f32,
    #[serde(default = "default_size")]
    pub font_size: f32,
    #[serde(default)]
    pub font_name: String,
    #[serde(default)]
    pub resource_name: String,
    #[serde(default)]
    pub kind: i32,
    #[serde(default)]
    pub bold: bool,
    #[serde(default)]
    pub italic: bool,
    #[serde(default = "default_true")]
    pub fit_width: bool,
    #[serde(default)]
    pub text_color: i64,
    #[serde(default)]
    pub bg_color: i64,
    /// In-place operator targets for replace/delete. Empty = cannot edit
    /// in place; apply refuses rather than painting a background box.
    #[serde(default)]
    pub locations: Vec<OpLocation>,
    #[serde(default)]
    pub orig_font_size: f32,
    #[serde(default)]
    pub raw_font_size: f32,
    #[serde(default = "default_tz")]
    pub orig_tz: f32,
    #[serde(default)]
    pub orig_color: i64,
    /// Detected script of the new text (Java hint; Rust re-detects anyway).
    #[serde(default)]
    pub script: String,
}

fn default_tz() -> f32 { 100.0 }

fn default_size() -> f32 { 12.0 }
fn default_true() -> bool { true }

#[derive(Deserialize, Debug)]
pub struct EditsIn {
    pub edits: Vec<EditIn>,
}

#[derive(Serialize, Debug)]
#[serde(rename_all = "camelCase")]
pub struct ApplyOut {
    pub ok: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub error: Option<String>,
    /// Tier actually used per edit, same order as input (1 exact, 2 matched, 3 standard).
    pub tiers: Vec<i32>,
}

impl ApplyOut {
    pub fn err(msg: impl Into<String>) -> Self {
        ApplyOut { ok: false, error: Some(msg.into()), tiers: vec![] }
    }
}
