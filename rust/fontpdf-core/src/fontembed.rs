//! Tier-2 matched fonts: embed a system TTF as Type0/CIDFontType2 Identity-H.

use crate::encoding;
use crate::model::*;
use lopdf::{Dictionary, Document, Object, ObjectId, Stream};
use std::collections::HashMap;
use std::path::PathBuf;

pub fn system_candidates(kind: i32, bold: bool, italic: bool) -> Vec<&'static str> {
    match kind {
        KIND_BANGLA => {
            if bold {
                vec!["/system/fonts/NotoSansBengali-Bold.ttf",
                     "/system/fonts/NotoSansBengali-Regular.ttf",
                     "/system/fonts/NotoSerifBengali-Bold.ttf",
                     "/system/fonts/NotoSerifBengali-Regular.ttf"]
            } else {
                vec!["/system/fonts/NotoSansBengali-Regular.ttf",
                     "/system/fonts/NotoSerifBengali-Regular.ttf",
                     "/system/fonts/NotoSansBengaliUI-Regular.ttf"]
            }
        }
        KIND_SERIF => {
            if bold && italic {
                vec!["/system/fonts/NotoSerif-BoldItalic.ttf",
                     "/system/fonts/NotoSerif-Bold.ttf",
                     "/system/fonts/NotoSerif-Regular.ttf",
                     "/usr/share/fonts/truetype/dejavu/DejaVuSerif-Bold.ttf",
                     "/usr/share/fonts/truetype/dejavu/DejaVuSerif.ttf"]
            } else if bold {
                vec!["/system/fonts/NotoSerif-Bold.ttf",
                     "/system/fonts/NotoSerif-Regular.ttf",
                     "/usr/share/fonts/truetype/dejavu/DejaVuSerif-Bold.ttf",
                     "/usr/share/fonts/truetype/dejavu/DejaVuSerif.ttf"]
            } else if italic {
                vec!["/system/fonts/NotoSerif-Italic.ttf",
                     "/system/fonts/NotoSerif-Regular.ttf",
                     "/usr/share/fonts/truetype/dejavu/DejaVuSerif.ttf"]
            } else {
                vec!["/system/fonts/NotoSerif-Regular.ttf",
                     "/usr/share/fonts/truetype/dejavu/DejaVuSerif.ttf"]
            }
        }
        KIND_MONO => vec!["/system/fonts/DroidSansMono.ttf",
                          "/system/fonts/RobotoMono-Regular.ttf",
                          "/system/fonts/CutiveMono.ttf",
                          "/usr/share/fonts/truetype/dejavu/DejaVuSansMono.ttf",
                          "/system/fonts/Roboto-Regular.ttf"],
        _ => {
            if bold && italic {
                vec!["/system/fonts/Roboto-BoldItalic.ttf",
                     "/system/fonts/Roboto-Bold.ttf",
                     "/system/fonts/Roboto-Regular.ttf",
                     "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf",
                     "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"]
            } else if bold {
                vec!["/system/fonts/Roboto-Bold.ttf",
                     "/system/fonts/Roboto-Regular.ttf",
                     "/system/fonts/NotoSans-Bold.ttf",
                     "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf",
                     "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"]
            } else if italic {
                vec!["/system/fonts/Roboto-Italic.ttf",
                     "/system/fonts/Roboto-Regular.ttf",
                     "/usr/share/fonts/truetype/dejavu/DejaVuSans-Oblique.ttf",
                     "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"]
            } else {
                vec!["/system/fonts/Roboto-Regular.ttf",
                     "/system/fonts/NotoSans-Regular.ttf",
                     "/system/fonts/DroidSans.ttf",
                     "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"]
            }
        }
    }
}

pub fn find_system_font(kind: i32, bold: bool, italic: bool) -> Option<PathBuf> {
    for p in system_candidates(kind, bold, italic) {
        let path = PathBuf::from(p);
        if path.exists() {
            return Some(path);
        }
    }
    None
}

pub struct EmbeddedFont {
    pub font_id: ObjectId,
    /// char -> glyph id for every char this font was asked to cover so far.
    pub glyphs: HashMap<char, u16>,
    pub widths: HashMap<u16, f32>, // glyph id -> width in 1000 em
    pub path: PathBuf,
}

/// Embed (full, not subset) a TTF file into the document.
/// `cover_chars` get glyph ids + ToUnicode entries; returns None if the
/// font cannot cover all of them.
pub fn embed_ttf(doc: &mut Document, path: &PathBuf, cover_chars: &[char])
    -> Option<EmbeddedFont>
{
    let data = std::fs::read(path).ok()?;
    let face = ttf_parser::Face::parse(&data, 0).ok()?;
    let upem = face.units_per_em() as f32;
    if upem <= 0.0 {
        return None;
    }
    let mut glyphs: HashMap<char, u16> = HashMap::new();
    let mut widths: HashMap<u16, f32> = HashMap::new();
    for &c in cover_chars {
        if c == '\n' || c == '\r' {
            continue;
        }
        let gid = face.glyph_index(c)?;
        glyphs.insert(c, gid.0);
        let adv = face.glyph_hor_advance(gid).unwrap_or(0) as f32;
        widths.insert(gid.0, adv * 1000.0 / upem);
    }

    let base_name = path.file_stem()
        .map(|s| s.to_string_lossy().replace(|ch: char| !ch.is_ascii_alphanumeric(), ""))
        .unwrap_or_else(|| "MatchedFont".into());
    let ascender = face.ascender() as f32 * 1000.0 / upem;
    let descender = face.descender() as f32 * 1000.0 / upem;
    let cap_height = face.capital_height().unwrap_or(face.ascender()) as f32 * 1000.0 / upem;
    let bbox = face.global_bounding_box();
    let scale = 1000.0 / upem;

    // FontFile2 stream (full embed).
    let mut ff_dict = Dictionary::new();
    ff_dict.set("Length1", Object::Integer(data.len() as i64));
    let mut ff_stream = Stream::new(ff_dict, data);
    crate::pdfutil::compress_if_large(&mut ff_stream);
    let ff_id = doc.add_object(Object::Stream(ff_stream));

    // FontDescriptor
    let mut fd = Dictionary::new();
    fd.set("Type", Object::Name(b"FontDescriptor".to_vec()));
    fd.set("FontName", Object::Name(base_name.clone().into_bytes()));
    fd.set("Flags", Object::Integer(32));
    fd.set("FontBBox", Object::Array(vec![
        Object::Real(bbox.x_min as f32 * scale),
        Object::Real(bbox.y_min as f32 * scale),
        Object::Real(bbox.x_max as f32 * scale),
        Object::Real(bbox.y_max as f32 * scale),
    ]));
    fd.set("ItalicAngle", Object::Integer(0));
    fd.set("Ascent", Object::Real(ascender));
    fd.set("Descent", Object::Real(descender));
    fd.set("CapHeight", Object::Real(cap_height));
    fd.set("StemV", Object::Integer(80));
    fd.set("FontFile2", Object::Reference(ff_id));
    let fd_id = doc.add_object(Object::Dictionary(fd));

    // CIDFontType2 descendant with DW + W widths.
    let mut w_array: Vec<Object> = Vec::new();
    let mut sorted: Vec<(u16, f32)> = widths.iter().map(|(g, w)| (*g, *w)).collect();
    sorted.sort_by_key(|(g, _)| *g);
    for (gid, w) in &sorted {
        w_array.push(Object::Integer(*gid as i64));
        w_array.push(Object::Array(vec![Object::Real(*w)]));
    }
    let mut cid = Dictionary::new();
    cid.set("Type", Object::Name(b"Font".to_vec()));
    cid.set("Subtype", Object::Name(b"CIDFontType2".to_vec()));
    cid.set("BaseFont", Object::Name(base_name.clone().into_bytes()));
    let mut sysinfo = Dictionary::new();
    sysinfo.set("Registry", Object::String(b"Adobe".to_vec(), lopdf::StringFormat::Literal));
    sysinfo.set("Ordering", Object::String(b"Identity".to_vec(), lopdf::StringFormat::Literal));
    sysinfo.set("Supplement", Object::Integer(0));
    cid.set("CIDSystemInfo", Object::Dictionary(sysinfo));
    cid.set("FontDescriptor", Object::Reference(fd_id));
    cid.set("DW", Object::Integer(1000));
    cid.set("W", Object::Array(w_array));
    cid.set("CIDToGIDMap", Object::Name(b"Identity".to_vec()));
    let cid_id = doc.add_object(Object::Dictionary(cid));

    // ToUnicode CMap for covered glyphs.
    let pairs: Vec<(u16, char)> = glyphs.iter().map(|(c, g)| (*g, *c)).collect();
    let tu_data = encoding::build_tounicode(&pairs);
    let mut tu_stream = Stream::new(Dictionary::new(), tu_data);
    crate::pdfutil::compress_if_large(&mut tu_stream);
    let tu_id = doc.add_object(Object::Stream(tu_stream));

    // Type0 wrapper.
    let mut type0 = Dictionary::new();
    type0.set("Type", Object::Name(b"Font".to_vec()));
    type0.set("Subtype", Object::Name(b"Type0".to_vec()));
    type0.set("BaseFont", Object::Name(base_name.into_bytes()));
    type0.set("Encoding", Object::Name(b"Identity-H".to_vec()));
    type0.set("DescendantFonts", Object::Array(vec![Object::Reference(cid_id)]));
    type0.set("ToUnicode", Object::Reference(tu_id));
    let font_id = doc.add_object(Object::Dictionary(type0));

    Some(EmbeddedFont { font_id, glyphs, widths, path: path.clone() })
}

impl EmbeddedFont {
    pub fn encode(&self, text: &str) -> Option<Vec<u8>> {
        let mut out = Vec::new();
        for c in text.chars() {
            let gid = self.glyphs.get(&c)?;
            out.push((gid >> 8) as u8);
            out.push((gid & 0xFF) as u8);
        }
        Some(out)
    }

    pub fn text_width_pts(&self, text: &str, size: f32) -> f32 {
        let mut total = 0f32;
        for c in text.chars() {
            if let Some(gid) = self.glyphs.get(&c) {
                total += self.widths.get(gid).cloned().unwrap_or(1000.0);
            }
        }
        total / 1000.0 * size
    }
}

// ---------------------------------------------------------------------
// v2.1: per-script matched font selection by scanning system fonts
// ---------------------------------------------------------------------

/// Filename patterns (lowercase substrings) preferred for each script,
/// most specific first.
pub fn script_font_patterns(script: &str) -> Vec<&'static str> {
    match script {
        "Bengali" => vec!["notosansbengali", "notoserifbengali", "hindsiliguri", "bengali"],
        "Devanagari" => vec!["notosansdevanagari", "notoserifdevanagari", "devanagari", "mangal"],
        "Arabic" => vec!["notonaskharabic", "notonastaliq", "notosansarabic", "arabic", "amiri"],
        "Tamil" => vec!["notosanstamil", "notoseriftamil", "hindmadurai", "tamil"],
        "Telugu" => vec!["notosanstelugu", "notoseriftelugu", "hindguntur", "telugu"],
        "Kannada" => vec!["notosanskannada", "notoserifkannada", "hindmysuru", "kannada"],
        "Malayalam" => vec!["notosansmalayalam", "notoserifmalayalam", "malayalam"],
        "Gujarati" => vec!["notosansgujarati", "notoserifgujarati", "hindvadodara", "gujarati"],
        "Gurmukhi" => vec!["notosansgurmukhi", "notoserifgurmukhi", "hindjalandhar", "gurmukhi"],
        "Odia" => vec!["notosansoriya", "notoseriforiya", "notosansodia", "oriya", "odia"],
        "Sinhala" => vec!["notosanssinhala", "notoserifsinhala", "sinhala"],
        "Thai" => vec!["notosansthai", "notoserifthai", "thai"],
        "Lao" => vec!["notosanslao", "notoseriflao", "lao"],
        "Khmer" => vec!["notosanskhmer", "notoserifkhmer", "khmer"],
        "Myanmar" => vec!["notosansmyanmar", "notoserifmyanmar", "myanmar"],
        "Hebrew" => vec!["notosanshebrew", "notoserifhebrew", "hebrew"],
        "Armenian" => vec!["notosansarmenian", "notoserifarmenian", "armenian"],
        "Georgian" => vec!["notosansgeorgian", "notoserifgeorgian", "georgian"],
        "Ethiopic" => vec!["notosansethiopic", "notoserifethiopic", "ethiopic"],
        "Tibetan" => vec!["notoseriftibetan", "notosanstibetan", "tibetan"],
        "Mongolian" => vec!["notosansmongolian", "mongolian"],
        "Syriac" => vec!["notosanssyriac", "syriac"],
        "Thaana" => vec!["notosansthaana", "thaana"],
        "Han" | "Hiragana" | "Katakana" => vec!["notosanscjk", "notoserifcjk", "cjk", "droidsansfallback"],
        "Hangul" => vec!["notosanscjk", "notosanskr", "cjk", "droidsansfallback"],
        "Greek" | "Cyrillic" => vec!["roboto", "notosans", "droidsans", "dejavu"],
        _ => vec!["roboto", "notosans", "droidsans", "dejavu"],
    }
}

fn style_score(filename_lower: &str, bold: bool, italic: bool, serif: bool) -> i32 {
    let mut score = 0;
    let is_bold = filename_lower.contains("bold");
    let is_italic = filename_lower.contains("italic") || filename_lower.contains("oblique");
    let is_serif = filename_lower.contains("serif");
    if bold == is_bold { score += 4; }
    if italic == is_italic { score += 2; }
    if serif == is_serif { score += 8; }
    if filename_lower.contains("regular") { score += 1; }
    if filename_lower.contains("ui") && !filename_lower.contains("regular") { score -= 1; }
    score
}

/// Pure selection over a filename list (unit-testable): returns matching
/// filenames, best first.
pub fn pick_fonts_from_list(
    script: &str,
    filenames: &[String],
    bold: bool,
    italic: bool,
    serif: bool,
) -> Vec<String> {
    let patterns = script_font_patterns(script);
    let mut scored: Vec<(i32, String)> = Vec::new();
    for name in filenames {
        let lower = name.to_lowercase().replace(['-', '_', ' '], "");
        if !(lower.ends_with(".ttf") || lower.ends_with(".otf")) {
            continue;
        }
        for (idx, pat) in patterns.iter().enumerate() {
            if lower.contains(pat) {
                let rank = (patterns.len() - idx) as i32 * 4
                    + style_score(&lower, bold, italic, serif);
                scored.push((rank, name.clone()));
                break;
            }
        }
    }
    scored.sort_by(|a, b| b.0.cmp(&a.0).then(a.1.cmp(&b.1)));
    scored.into_iter().map(|(_, n)| n).collect()
}

/// Scan system font directories and return candidate paths for a script,
/// best first. Android: /system/fonts (flat). Host CI: DejaVu dirs.
pub fn find_system_fonts_for_script(
    script: &str,
    bold: bool,
    italic: bool,
    serif: bool,
) -> Vec<PathBuf> {
    let dirs = [
        "/system/fonts",
        "/usr/share/fonts/truetype/dejavu",
        "/usr/share/fonts",
    ];
    let mut found: Vec<PathBuf> = Vec::new();
    for dir in dirs {
        let entries = match std::fs::read_dir(dir) {
            Ok(e) => e,
            Err(_) => continue,
        };
        let mut names: Vec<String> = Vec::new();
        for entry in entries.flatten() {
            if let Some(name) = entry.file_name().to_str() {
                names.push(name.to_string());
            }
        }
        for name in pick_fonts_from_list(script, &names, bold, italic, serif) {
            let path = PathBuf::from(dir).join(&name);
            if path.exists() && !found.contains(&path) {
                found.push(path);
            }
        }
        if !found.is_empty() && dir == "/system/fonts" {
            break;
        }
    }
    found
}

#[cfg(test)]
mod tests {
    use super::*;

    fn fake_list() -> Vec<String> {
        [
            "Roboto-Regular.ttf", "Roboto-Bold.ttf", "NotoSansBengali-Regular.ttf",
            "NotoSansBengali-Bold.ttf", "NotoSerifBengali-Regular.ttf",
            "NotoSansDevanagari-Regular.ttf", "NotoSansDevanagari-Bold.ttf",
            "NotoNaskhArabic-Regular.ttf", "NotoNastaliqUrdu-Regular.ttf",
            "NotoSansTamil-Regular.ttf", "NotoSansTelugu-Regular.ttf",
            "NotoSansKannada-Regular.ttf", "NotoSansMalayalam-Regular.ttf",
            "NotoSansGujarati-Regular.ttf", "NotoSansGurmukhi-Regular.ttf",
            "NotoSansOriya-Regular.ttf", "NotoSansSinhala-Regular.ttf",
            "NotoSansThai-Regular.ttf", "NotoSansMyanmar-Regular.ttf",
            "NotoSansKhmer-Regular.ttf", "NotoSansHebrew-Regular.ttf",
            "NotoSerif-Regular.ttf", "DroidSansMono.ttf",
            "NotoSansCJK-Regular.ttc", "fonts.xml",
        ].iter().map(|s| s.to_string()).collect()
    }

    #[test]
    fn matched_font_selection_per_script() {
        let files = fake_list();
        let first = |script: &str, bold: bool| {
            pick_fonts_from_list(script, &files, bold, false, false)
                .first().cloned().unwrap_or_default()
        };
        assert_eq!(first("Bengali", false), "NotoSansBengali-Regular.ttf");
        assert_eq!(first("Bengali", true), "NotoSansBengali-Bold.ttf");
        assert_eq!(first("Devanagari", false), "NotoSansDevanagari-Regular.ttf");
        assert_eq!(first("Devanagari", true), "NotoSansDevanagari-Bold.ttf");
        assert_eq!(first("Arabic", false), "NotoNaskhArabic-Regular.ttf");
        assert_eq!(first("Tamil", false), "NotoSansTamil-Regular.ttf");
        assert_eq!(first("Telugu", false), "NotoSansTelugu-Regular.ttf");
        assert_eq!(first("Kannada", false), "NotoSansKannada-Regular.ttf");
        assert_eq!(first("Malayalam", false), "NotoSansMalayalam-Regular.ttf");
        assert_eq!(first("Gujarati", false), "NotoSansGujarati-Regular.ttf");
        assert_eq!(first("Gurmukhi", false), "NotoSansGurmukhi-Regular.ttf");
        assert_eq!(first("Odia", false), "NotoSansOriya-Regular.ttf");
        assert_eq!(first("Sinhala", false), "NotoSansSinhala-Regular.ttf");
        assert_eq!(first("Thai", false), "NotoSansThai-Regular.ttf");
        assert_eq!(first("Myanmar", false), "NotoSansMyanmar-Regular.ttf");
        assert_eq!(first("Khmer", false), "NotoSansKhmer-Regular.ttf");
        assert_eq!(first("Hebrew", false), "NotoSansHebrew-Regular.ttf");
        assert_eq!(first("Latin", false), "Roboto-Regular.ttf");
        // Serif preference for Bengali picks the serif family.
        let serif = pick_fonts_from_list("Bengali", &files, false, false, true);
        assert_eq!(serif.first().map(|s| s.as_str()),
                   Some("NotoSerifBengali-Regular.ttf"));
    }
}
