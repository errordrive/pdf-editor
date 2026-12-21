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
