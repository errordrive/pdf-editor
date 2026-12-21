//! lopdf traversal helpers + internal font model.

use crate::encoding;
use crate::model;
use lopdf::{Dictionary, Document, Object, ObjectId};
use std::collections::HashMap;

pub fn resolve<'a>(doc: &'a Document, obj: &'a Object) -> Option<&'a Object> {
    let mut cur = obj;
    for _ in 0..16 {
        match cur {
            Object::Reference(id) => cur = doc.objects.get(id)?,
            _ => return Some(cur),
        }
    }
    None
}

pub fn as_dict<'a>(doc: &'a Document, obj: &'a Object) -> Option<&'a Dictionary> {
    match resolve(doc, obj)? {
        Object::Dictionary(d) => Some(d),
        Object::Stream(s) => Some(&s.dict),
        _ => None,
    }
}

pub fn dict_get<'a>(doc: &'a Document, dict: &'a Dictionary, key: &[u8]) -> Option<&'a Object> {
    dict.get(key).ok().and_then(|o| resolve(doc, o))
}

pub fn name_of(obj: &Object) -> Option<String> {
    match obj {
        Object::Name(n) => Some(String::from_utf8_lossy(n).into_owned()),
        _ => None,
    }
}

pub fn num(obj: &Object) -> Option<f32> {
    match obj {
        Object::Integer(i) => Some(*i as f32),
        Object::Real(r) => Some(*r),
        _ => None,
    }
}

pub fn page_ids(doc: &Document) -> Vec<ObjectId> {
    doc.get_pages().values().cloned().collect()
}

/// MediaBox (inherited) -> (width, height, rotate)
pub fn page_geometry(doc: &Document, page_id: ObjectId) -> (f32, f32, i64) {
    let mut cur = Some(page_id);
    let mut mediabox: Option<(f32, f32)> = None;
    let mut rotate: i64 = 0;
    let mut depth = 0;
    while let Some(id) = cur {
        depth += 1;
        if depth > 32 {
            break;
        }
        let dict = match doc.objects.get(&id).and_then(|o| as_dict(doc, o)) {
            Some(d) => d,
            None => break,
        };
        if mediabox.is_none() {
            if let Some(Object::Array(arr)) = dict_get(doc, dict, b"MediaBox") {
                let v: Vec<f32> = arr.iter().filter_map(|o| {
                    resolve(doc, o).and_then(num)
                }).collect();
                if v.len() == 4 {
                    mediabox = Some(((v[2] - v[0]).abs(), (v[3] - v[1]).abs()));
                }
            }
        }
        if rotate == 0 {
            if let Some(r) = dict_get(doc, dict, b"Rotate").and_then(num) {
                rotate = r as i64;
            }
        }
        cur = match dict.get(b"Parent") {
            Ok(Object::Reference(p)) => Some(*p),
            _ => None,
        };
    }
    let (mut w, mut h) = mediabox.unwrap_or((595.0, 842.0));
    if rotate == 90 || rotate == 270 {
        std::mem::swap(&mut w, &mut h);
    }
    (w, h, rotate)
}

/// Resources dictionary for a page, following Parent inheritance.
/// Returns (resources dict clone, was_inherited_or_shared).
pub fn page_resources(doc: &Document, page_id: ObjectId) -> Option<Dictionary> {
    let mut cur = Some(page_id);
    let mut depth = 0;
    while let Some(id) = cur {
        depth += 1;
        if depth > 32 {
            break;
        }
        let dict = doc.objects.get(&id).and_then(|o| as_dict(doc, o))?;
        if let Some(res) = dict.get(b"Resources").ok() {
            if let Some(rd) = as_dict(doc, res) {
                return Some(rd.clone());
            }
        }
        cur = match dict.get(b"Parent") {
            Ok(Object::Reference(p)) => Some(*p),
            _ => None,
        };
    }
    None
}

#[derive(Clone, Debug)]
pub struct FontInternal {
    pub resource_name: String,
    pub base_font: String,
    pub subtype: String,
    pub embedded: bool,
    pub subset: bool,
    /// Bytes per character code (1 simple, 2 Type0/CID).
    pub code_len: usize,
    pub to_unicode: HashMap<u32, String>,
    /// Differences encoding: code -> unicode char.
    pub differences: HashMap<u32, char>,
    /// Glyph widths in 1000-unit em, by code.
    pub widths: HashMap<u32, f32>,
    pub default_width: f32,
    pub first_char: Option<u32>,
    pub last_char: Option<u32>,
}

impl FontInternal {
    pub fn decode(&self, bytes: &[u8]) -> String {
        let mut out = String::new();
        if self.code_len == 2 {
            for pair in bytes.chunks(2) {
                let code = if pair.len() == 2 {
                    ((pair[0] as u32) << 8) | pair[1] as u32
                } else {
                    pair[0] as u32
                };
                if let Some(s) = self.to_unicode.get(&code) {
                    out.push_str(s);
                } else if code < 256 {
                    if let Some(c) = encoding::winansi_decode_byte(code as u8) {
                        out.push(c);
                    }
                }
            }
        } else {
            for &b in bytes {
                let code = b as u32;
                if let Some(s) = self.to_unicode.get(&code) {
                    out.push_str(s);
                } else if let Some(c) = self.differences.get(&code) {
                    out.push(*c);
                } else if let Some(c) = encoding::winansi_decode_byte(b) {
                    out.push(c);
                }
            }
        }
        out
    }

    /// Encode text with this exact font. None if any char has no glyph code.
    pub fn encode_exact(&self, text: &str, old_text: &str) -> Option<Vec<u8>> {
        // Reverse ToUnicode (single-char values only).
        let mut reverse: HashMap<char, u32> = HashMap::new();
        for (code, s) in &self.to_unicode {
            let mut chars = s.chars();
            if let (Some(c), None) = (chars.next(), chars.next()) {
                reverse.entry(c).or_insert(*code);
            }
        }
        let mut out = Vec::new();
        for c in text.chars() {
            if let Some(code) = reverse.get(&c) {
                push_code(&mut out, *code, self.code_len);
                continue;
            }
            if self.code_len == 1 {
                if let Some((code, _)) = self.differences.iter().find(|(_, v)| **v == c) {
                    out.push(*code as u8);
                    continue;
                }
                if let Some(b) = encoding::winansi_encode_char(c) {
                    // Subset simple font: only trust codes that were in the
                    // original text or inside the declared width range.
                    if self.subset && self.embedded {
                        let in_old = old_text.contains(c);
                        let in_range = match (self.first_char, self.last_char) {
                            (Some(f), Some(l)) => (b as u32) >= f && (b as u32) <= l
                                && self.widths.contains_key(&(b as u32)),
                            _ => false,
                        };
                        if !in_old && !in_range {
                            return None;
                        }
                    }
                    out.push(b);
                    continue;
                }
                return None;
            }
            return None;
        }
        Some(out)
    }

    pub fn width_of_code(&self, code: u32) -> f32 {
        if let Some(w) = self.widths.get(&code) {
            return *w;
        }
        if self.code_len == 1 {
            if let Some(c) = encoding::winansi_decode_byte(code as u8) {
                return approx_width(&self.base_font, c);
            }
        }
        self.default_width
    }

    /// Width in points of encoded bytes at font size.
    pub fn text_width_pts(&self, encoded: &[u8], size: f32) -> f32 {
        let mut total = 0f32;
        if self.code_len == 2 {
            for pair in encoded.chunks(2) {
                let code = if pair.len() == 2 {
                    ((pair[0] as u32) << 8) | pair[1] as u32
                } else {
                    pair[0] as u32
                };
                total += self.width_of_code(code);
            }
        } else {
            for &b in encoded {
                total += self.width_of_code(b as u32);
            }
        }
        total / 1000.0 * size
    }
}

pub fn push_code(out: &mut Vec<u8>, code: u32, code_len: usize) {
    if code_len == 2 {
        out.push((code >> 8) as u8);
        out.push((code & 0xFF) as u8);
    } else {
        out.push((code & 0xFF) as u8);
    }
}

/// Rough standard-14 advance widths (1000 em) when no Widths array exists.
pub fn approx_width(font_name: &str, c: char) -> f32 {
    let n = font_name.to_lowercase();
    if n.contains("courier") || n.contains("mono") {
        return 600.0;
    }
    let serif = n.contains("times") || n.contains("serif") || n.contains("roman");
    match c {
        ' ' => 278.0,
        'i' | 'l' | 'j' | 'I' | '.' | ',' | ':' | ';' | '\'' | '!' | '|' | 'f' | 't' | 'r' => {
            if serif { 333.0 } else { 278.0 }
        }
        'm' => 833.0,
        'w' => 944.0,
        'M' => 889.0,
        'W' => 944.0,
        '0'..='9' => 556.0,
        'A'..='Z' => 667.0,
        '-' => 333.0,
        '(' | ')' | '[' | ']' => 333.0,
        _ => 556.0,
    }
}

fn font_descriptor_embedded(doc: &Document, font_dict: &Dictionary) -> bool {
    let check = |d: &Dictionary| -> bool {
        if let Some(fd) = dict_get(doc, d, b"FontDescriptor").and_then(|o| as_dict(doc, o)) {
            return fd.has(b"FontFile") || fd.has(b"FontFile2") || fd.has(b"FontFile3");
        }
        false
    };
    if check(font_dict) {
        return true;
    }
    // Type0: descriptor lives on the descendant CIDFont.
    if let Some(Object::Array(desc)) = dict_get(doc, font_dict, b"DescendantFonts") {
        for d in desc {
            if let Some(dd) = as_dict(doc, d) {
                if check(dd) {
                    return true;
                }
            }
        }
    }
    false
}

fn load_widths(doc: &Document, font_dict: &Dictionary, font: &mut FontInternal) {
    // Simple font: FirstChar/LastChar/Widths
    if let Some(fc) = dict_get(doc, font_dict, b"FirstChar").and_then(num) {
        font.first_char = Some(fc as u32);
    }
    if let Some(lc) = dict_get(doc, font_dict, b"LastChar").and_then(num) {
        font.last_char = Some(lc as u32);
    }
    if let Some(Object::Array(widths)) = dict_get(doc, font_dict, b"Widths") {
        let first = font.first_char.unwrap_or(0);
        for (i, w) in widths.iter().enumerate() {
            if let Some(v) = resolve(doc, w).and_then(num) {
                font.widths.insert(first + i as u32, v);
            }
        }
    }
    // CIDFont descendant: DW + W
    let mut descendants: Vec<Dictionary> = Vec::new();
    if let Some(Object::Array(desc)) = dict_get(doc, font_dict, b"DescendantFonts") {
        for d in desc {
            if let Some(dd) = as_dict(doc, d) {
                descendants.push(dd.clone());
            }
        }
    }
    if descendants.is_empty() && font.subtype.starts_with("CIDFont") {
        descendants.push(font_dict.clone());
    }
    for dd in &descendants {
        if let Some(dw) = dict_get(doc, dd, b"DW").and_then(num) {
            font.default_width = dw;
        }
        if let Some(Object::Array(w)) = dict_get(doc, dd, b"W") {
            parse_w_array(doc, w, &mut font.widths);
        }
    }
}

fn parse_w_array(doc: &Document, w: &[Object], out: &mut HashMap<u32, f32>) {
    let mut i = 0;
    while i < w.len() {
        let first = match resolve(doc, &w[i]).and_then(num) {
            Some(v) => v as u32,
            None => break,
        };
        if i + 1 >= w.len() {
            break;
        }
        match resolve(doc, &w[i + 1]) {
            Some(Object::Array(list)) => {
                for (j, item) in list.iter().enumerate() {
                    if let Some(v) = resolve(doc, item).and_then(num) {
                        out.insert(first + j as u32, v);
                    }
                }
                i += 2;
            }
            Some(other) => {
                // cfirst clast width
                if i + 2 >= w.len() {
                    break;
                }
                let last = num(other).unwrap_or(first as f32) as u32;
                if let Some(width) = resolve(doc, &w[i + 2]).and_then(num) {
                    let mut c = first;
                    while c <= last && c <= first + 65535 {
                        out.insert(c, width);
                        c += 1;
                    }
                }
                i += 3;
            }
            None => break,
        }
    }
}

fn load_differences(doc: &Document, font_dict: &Dictionary, font: &mut FontInternal) {
    let enc = match dict_get(doc, font_dict, b"Encoding") {
        Some(o) => o,
        None => return,
    };
    let enc_dict = match as_dict(doc, enc) {
        Some(d) => d,
        None => return,
    };
    if let Some(Object::Array(diffs)) = dict_get(doc, enc_dict, b"Differences") {
        let mut code: Option<u32> = None;
        for item in diffs {
            match resolve(doc, item) {
                Some(Object::Integer(n)) => code = Some(*n as u32),
                Some(Object::Name(name)) => {
                    if let Some(c) = code {
                        let gname = String::from_utf8_lossy(name);
                        if let Some(ch) = encoding::glyph_name_unicode(&gname) {
                            font.differences.insert(c, ch);
                        }
                        code = Some(c + 1);
                    }
                }
                _ => {}
            }
        }
    }
}

pub fn load_font(doc: &Document, resource_name: &str, font_obj: &Object) -> Option<FontInternal> {
    let dict = as_dict(doc, font_obj)?;
    let base_font = dict_get(doc, dict, b"BaseFont")
        .and_then(name_of)
        .unwrap_or_else(|| "Unknown".to_string());
    let subtype = dict_get(doc, dict, b"Subtype")
        .and_then(name_of)
        .unwrap_or_else(|| "Type1".to_string());
    let code_len = if subtype == "Type0" || subtype.starts_with("CIDFont") { 2 } else { 1 };
    let mut font = FontInternal {
        resource_name: resource_name.to_string(),
        subset: model::is_subset_name(&base_font),
        base_font,
        subtype,
        embedded: font_descriptor_embedded(doc, dict),
        code_len,
        to_unicode: HashMap::new(),
        differences: HashMap::new(),
        widths: HashMap::new(),
        default_width: 1000.0,
        first_char: None,
        last_char: None,
    };
    if let Some(tu) = dict_get(doc, dict, b"ToUnicode") {
        if let Object::Stream(stream) = tu {
            let data = stream_bytes(stream); if !data.is_empty() {
                font.to_unicode = encoding::parse_tounicode(&data);
            }
        }
    }
    load_widths(doc, dict, &mut font);
    load_differences(doc, dict, &mut font);
    Some(font)
}

/// All fonts in a resources dictionary: resource name -> FontInternal.
pub fn resource_fonts(doc: &Document, resources: &Dictionary) -> HashMap<String, FontInternal> {
    let mut out = HashMap::new();
    if let Some(font_dict) = dict_get(doc, resources, b"Font").and_then(|o| as_dict(doc, o)) {
        for (name, obj) in font_dict.iter() {
            let rname = String::from_utf8_lossy(name).into_owned();
            if let Some(f) = load_font(doc, &rname, obj) {
                out.insert(rname, f);
            }
        }
    }
    out
}

/// Compress a stream only when it is large enough to benefit.
/// (lopdf's compress on tiny streams produced streams our own reader
/// could not decompress back; plain small streams are always safe.)
pub fn compress_if_large(stream: &mut lopdf::Stream) {
    if stream.content.len() > 512 {
        let _ = stream.compress();
    }
}

/// Raw bytes of a stream, decompressing if needed. Unfiltered streams
/// (some producers write them plain) fall back to the stored content —
/// lopdf's decompressed_content errors when no Filter is present.
pub fn stream_bytes(stream: &lopdf::Stream) -> Vec<u8> {
    match stream.decompressed_content() {
        Ok(data) => data,
        Err(_) => stream.content.clone(),
    }
}
