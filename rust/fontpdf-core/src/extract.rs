//! Text block extraction: content-stream interpretation with text state.

use crate::model::*;
use crate::pdfutil::*;
use lopdf::content::Content;
use lopdf::{Dictionary, Document, Object, ObjectId};
use std::collections::HashMap;

#[derive(Clone, Copy)]
struct Matrix {
    a: f32, b: f32, c: f32, d: f32, e: f32, f: f32,
}

impl Matrix {
    fn identity() -> Self { Matrix { a: 1.0, b: 0.0, c: 0.0, d: 1.0, e: 0.0, f: 0.0 } }
    fn translate(x: f32, y: f32) -> Self { Matrix { e: x, f: y, ..Self::identity() } }
    /// Apply self first, then other (PDF row-vector convention).
    fn mul(self, o: Matrix) -> Matrix {
        Matrix {
            a: self.a * o.a + self.b * o.c,
            b: self.a * o.b + self.b * o.d,
            c: self.c * o.a + self.d * o.c,
            d: self.c * o.b + self.d * o.d,
            e: self.e * o.a + self.f * o.c + o.e,
            f: self.e * o.b + self.f * o.d + o.f,
        }
    }
    fn point(self, x: f32, y: f32) -> (f32, f32) {
        (self.a * x + self.c * y + self.e, self.b * x + self.d * y + self.f)
    }
}

#[derive(Clone)]
struct GState {
    ctm: Matrix,
    color: (f32, f32, f32),
}

#[derive(Clone)]
struct TextState {
    font_name: String,
    font_size: f32,
    char_space: f32,
    word_space: f32,
    h_scale: f32, // percent
    leading: f32,
    rise: f32,
    tm: Matrix,
    tlm: Matrix,
}

impl Default for TextState {
    fn default() -> Self {
        TextState {
            font_name: String::new(),
            font_size: 0.0,
            char_space: 0.0,
            word_space: 0.0,
            h_scale: 100.0,
            leading: 0.0,
            rise: 0.0,
            tm: Matrix::identity(),
            tlm: Matrix::identity(),
        }
    }
}

struct Run {
    text: String,
    x: f32,
    baseline_y: f32,
    width: f32,
    font_size: f32,
    resource_name: String,
    color_rgb: i32,
    location: OpLocation,
    raw_font_size: f32,
    orig_tz: f32,
    in_form: bool,
    font_base: String,
}

/// Interpreter state carried across a page's content streams (they are
/// logically one stream) but reset inside Form XObjects.
pub struct InterpState {
    gs: GState,
    stack: Vec<GState>,
    ts: TextState,
}

impl InterpState {
    pub fn new(ctm: Matrix) -> Self {
        InterpState {
            gs: GState { ctm, color: (0.0, 0.0, 0.0) },
            stack: Vec::new(),
            ts: TextState::default(),
        }
    }
}

pub fn extract_document(path: &str) -> ExtractOut {
    let doc = match Document::load(path) {
        Ok(d) => d,
        Err(e) => return ExtractOut::err(format!("PDF load failed: {}", e)),
    };
    extract_from_doc(&doc)
}

pub fn extract_from_doc(doc: &Document) -> ExtractOut {
    let encrypted = doc.is_encrypted();
    let pages = page_ids(doc);
    let mut pages_out = Vec::new();
    // base_font|subtype -> (font, pages used, sample text)
    let mut font_map: HashMap<String, (FontInternal, Vec<usize>, String)> = HashMap::new();
    let mut next_id = 0usize;

    for (page_idx, page_id) in pages.iter().enumerate() {
        let (w, h, _rot) = page_geometry(doc, *page_id);
        let resources = page_resources(doc, *page_id).unwrap_or_default();
        let fonts = resource_fonts(doc, &resources);
        for f in fonts.values() {
            let key = format!("{}|{}", f.base_font, f.subtype);
            let entry = font_map.entry(key)
                .or_insert_with(|| (f.clone(), Vec::new(), String::new()));
            if !entry.1.contains(&page_idx) {
                entry.1.push(page_idx);
            }
        }
        let mut runs = Vec::new();
        let mut state = InterpState::new(Matrix::identity());
        for (stream_key, content) in page_content_streams(doc, *page_id) {
            interpret(doc, &content, &resources, &fonts, &stream_key,
                      &mut state, &mut runs, 0);
        }
        let blocks = merge_runs(runs, &fonts, page_idx, &mut next_id);
        pages_out.push(PageOut { width: w, height: h, blocks });
    }

    // Sample text per font (for language/script inference) + language summary.
    let mut lang_chars: HashMap<String, (String, String, usize, usize)> = HashMap::new();
    for page in &pages_out {
        for b in &page.blocks {
            for (key, entry) in font_map.iter_mut() {
                if key.starts_with(&format!("{}|", b.font_name)) && entry.2.len() < 2000 {
                    entry.2.push_str(&b.text);
                    entry.2.push(' ');
                }
            }
            let chars = b.text.chars().filter(|c| c.is_alphabetic()).count();
            let e = lang_chars.entry(b.language.clone()).or_insert_with(|| {
                (b.language_native.clone(), b.script.clone(), 0, 0)
            });
            e.2 += chars;
            e.3 += 1;
        }
    }
    let total_chars: usize = lang_chars.values().map(|v| v.2).sum();
    let mut languages: Vec<LangShare> = lang_chars.into_iter().map(|(language, v)| {
        LangShare {
            language,
            native_name: v.0,
            script: v.1,
            percent: if total_chars > 0 {
                v.2 as f32 * 100.0 / total_chars as f32
            } else { 0.0 },
            blocks: v.3,
        }
    }).collect();
    languages.sort_by(|a, b| b.percent.partial_cmp(&a.percent)
        .unwrap_or(std::cmp::Ordering::Equal));

    let fonts_out: Vec<FontOut> = font_map.into_values().map(|(f, used, sample)| {
        let metrics = f.metric_profile();
        let identity = crate::detect::identify_font(&f.base_font, Some(&metrics), &sample);
        let coverage = f.coverage_chars();
        let coverage_sample: String = coverage.iter()
            .filter(|c| !c.is_whitespace())
            .take(48)
            .collect();
        FontOut {
            name: f.base_font.clone(),
            subtype: f.subtype.clone(),
            embedded: f.embedded,
            subset: f.subset,
            pages: used.len(),
            exact_name: identity.exact_name,
            family: identity.family,
            style: identity.style,
            weight: identity.weight,
            category: identity.category,
            scripts: identity.scripts,
            languages: identity.languages,
            confidence_kind: identity.confidence_kind,
            confidence_percent: identity.confidence_percent,
            legacy_label: identity.legacy_label,
            encoding: f.encoding_name.clone(),
            embedded_kind: f.embedded_kind.clone(),
            to_unicode: f.has_to_unicode,
            glyph_count: f.glyph_count(),
            coverage_scripts: crate::detect::coverage_scripts(&coverage),
            coverage_sample,
            used_on_pages: used.iter().map(|p| p + 1).collect(),
            metrics: format!(
                "Flags {} · Ascent {:.0} · Descent {:.0} · CapHeight {:.0} · XHeight {:.0} · StemV {:.0} · ItalicAngle {:.1} · BBox [{:.0} {:.0} {:.0} {:.0}]",
                f.flags, f.ascent, f.descent, f.cap_height, f.x_height,
                f.stem_v, f.italic_angle, f.bbox[0], f.bbox[1], f.bbox[2], f.bbox[3]),
        }
    }).collect();

    let total_blocks: usize = pages_out.iter().map(|p| p.blocks.len()).sum();
    if encrypted && total_blocks == 0 {
        return ExtractOut {
            ok: false,
            error: Some("This PDF is password-protected. Remove the password first, then open it here.".into()),
            encrypted: true,
            pages: pages_out,
            fonts: fonts_out,
            languages,
        };
    }
    ExtractOut {
        ok: true,
        error: None,
        encrypted,
        pages: pages_out,
        fonts: fonts_out,
        languages,
    }
}

/// Page content streams with stable keys ("page:<index>") for in-place edits.
pub fn page_content_streams(doc: &Document, page_id: ObjectId) -> Vec<(String, Vec<u8>)> {
    let mut out = Vec::new();
    let page_dict = match doc.objects.get(&page_id).and_then(|o| as_dict(doc, o)) {
        Some(d) => d.clone(),
        None => return out,
    };
    let contents = match page_dict.get(b"Contents") {
        Ok(o) => o.clone(),
        Err(_) => return out,
    };
    let mut streams: Vec<Vec<u8>> = Vec::new();
    collect_streams(doc, &contents, &mut streams);
    for (i, data) in streams.into_iter().enumerate() {
        out.push((format!("page:{}", i), data));
    }
    out
}

/// Object ids of a page's content streams, same order as page_content_streams.
/// A direct (non-indirect) stream yields None for its slot.
pub fn page_content_ids(doc: &Document, page_id: ObjectId) -> Vec<Option<ObjectId>> {
    let mut out = Vec::new();
    let page_dict = match doc.objects.get(&page_id).and_then(|o| as_dict(doc, o)) {
        Some(d) => d.clone(),
        None => return out,
    };
    let contents = match page_dict.get(b"Contents") {
        Ok(o) => o.clone(),
        Err(_) => return out,
    };
    collect_stream_ids(doc, &contents, &mut out);
    out
}

fn collect_streams(doc: &Document, obj: &Object, out: &mut Vec<Vec<u8>>) {
    match resolve(doc, obj) {
        Some(Object::Stream(stream)) => {
            out.push(stream_bytes(stream));
        }
        Some(Object::Array(arr)) => {
            for item in arr {
                collect_streams(doc, item, out);
            }
        }
        _ => {}
    }
}

fn collect_stream_ids(doc: &Document, obj: &Object, out: &mut Vec<Option<ObjectId>>) {
    match obj {
        Object::Reference(id) => match doc.objects.get(id) {
            Some(Object::Stream(_)) => out.push(Some(*id)),
            Some(Object::Array(arr)) => {
                for item in arr.clone() {
                    collect_stream_ids(doc, &item, out);
                }
            }
            _ => {}
        },
        Object::Array(arr) => {
            for item in arr {
                collect_stream_ids(doc, item, out);
            }
        }
        Object::Stream(_) => out.push(None),
        _ => {}
    }
}

fn operand_num(operands: &[Object], i: usize) -> f32 {
    operands.get(i).and_then(num).unwrap_or(0.0)
}

fn interpret(
    doc: &Document,
    content: &[u8],
    resources: &Dictionary,
    fonts: &HashMap<String, FontInternal>,
    stream_key: &str,
    state: &mut InterpState,
    runs: &mut Vec<Run>,
    depth: usize,
) {
    let parsed = match Content::decode(content) {
        Ok(c) => c,
        Err(_) => return,
    };
    let gs = &mut state.gs;
    let stack = &mut state.stack;
    let ts = &mut state.ts;
    let in_form = stream_key.starts_with("form:");

    for (op_index, op) in parsed.operations.iter().enumerate() {
        let location = OpLocation { stream: stream_key.to_string(), op: op_index };
        let ops = &op.operands;
        match op.operator.as_str() {
            "q" => stack.push(gs.clone()),
            "Q" => {
                if let Some(prev) = stack.pop() {
                    *gs = prev;
                }
            }
            "cm" => {
                let m = Matrix {
                    a: operand_num(ops, 0), b: operand_num(ops, 1),
                    c: operand_num(ops, 2), d: operand_num(ops, 3),
                    e: operand_num(ops, 4), f: operand_num(ops, 5),
                };
                gs.ctm = m.mul(gs.ctm);
            }
            "rg" => gs.color = (operand_num(ops, 0), operand_num(ops, 1), operand_num(ops, 2)),
            "g" => {
                let v = operand_num(ops, 0);
                gs.color = (v, v, v);
            }
            "k" => {
                let (c, m, y, k) = (operand_num(ops, 0), operand_num(ops, 1),
                                     operand_num(ops, 2), operand_num(ops, 3));
                gs.color = (1.0 - (c + k).min(1.0), 1.0 - (m + k).min(1.0),
                            1.0 - (y + k).min(1.0));
            }
            "BT" => {
                ts.tm = Matrix::identity();
                ts.tlm = Matrix::identity();
            }
            "Tf" => {
                if let Some(Object::Name(n)) = ops.get(0) {
                    ts.font_name = String::from_utf8_lossy(n).into_owned();
                }
                ts.font_size = operand_num(ops, 1);
            }
            "Tc" => ts.char_space = operand_num(ops, 0),
            "Tw" => ts.word_space = operand_num(ops, 0),
            "Tz" => ts.h_scale = operand_num(ops, 0),
            "TL" => ts.leading = operand_num(ops, 0),
            "Ts" => ts.rise = operand_num(ops, 0),
            "Td" | "TD" => {
                let (tx, ty) = (operand_num(ops, 0), operand_num(ops, 1));
                if op.operator == "TD" {
                    ts.leading = -ty;
                }
                ts.tlm = Matrix::translate(tx, ty).mul(ts.tlm);
                ts.tm = ts.tlm;
            }
            "Tm" => {
                let m = Matrix {
                    a: operand_num(ops, 0), b: operand_num(ops, 1),
                    c: operand_num(ops, 2), d: operand_num(ops, 3),
                    e: operand_num(ops, 4), f: operand_num(ops, 5),
                };
                ts.tm = m;
                ts.tlm = m;
            }
            "T*" => {
                let ty = -ts.leading;
                ts.tlm = Matrix::translate(0.0, ty).mul(ts.tlm);
                ts.tm = ts.tlm;
            }
            "Tj" | "'" | "\"" => {
                if op.operator == "'" || op.operator == "\"" {
                    let ty = -ts.leading;
                    ts.tlm = Matrix::translate(0.0, ty).mul(ts.tlm);
                    ts.tm = ts.tlm;
                }
                let str_idx = if op.operator == "\"" { 2 } else { 0 };
                if let Some(Object::String(bytes, _)) = ops.get(str_idx) {
                    show_text(ts, gs, fonts, &[(bytes.clone(), 0.0)], runs, location.clone(), in_form);
                }
            }
            "TJ" => {
                if let Some(Object::Array(arr)) = ops.get(0) {
                    let mut parts: Vec<(Vec<u8>, f32)> = Vec::new();
                    for item in arr {
                        match item {
                            Object::String(bytes, _) => parts.push((bytes.clone(), 0.0)),
                            Object::Integer(n) => {
                                if let Some(last) = parts.last_mut() {
                                    last.1 += *n as f32;
                                } else {
                                    parts.push((Vec::new(), *n as f32));
                                }
                            }
                            Object::Real(n) => {
                                if let Some(last) = parts.last_mut() {
                                    last.1 += *n;
                                } else {
                                    parts.push((Vec::new(), *n));
                                }
                            }
                            _ => {}
                        }
                    }
                    show_text(ts, gs, fonts, &parts, runs, location.clone(), in_form);
                }
            }
            "Do" if depth < 3 => {
                if let Some(Object::Name(n)) = ops.get(0) {
                    let xname = String::from_utf8_lossy(n).into_owned();
                    let xobj_ref = dict_get(doc, resources, b"XObject")
                        .and_then(|o| as_dict(doc, o))
                        .and_then(|d| d.get(xname.as_bytes()).ok().cloned());
                    if let Some(xobj) = &xobj_ref {
                        if let Some(Object::Stream(stream)) = resolve(doc, xobj) {
                            let subtype = dict_get(doc, &stream.dict, b"Subtype")
                                .and_then(name_of).unwrap_or_default();
                            if subtype == "Form" {
                                let mut form_ctm = gs.ctm;
                                if let Some(Object::Array(arr)) =
                                    dict_get(doc, &stream.dict, b"Matrix")
                                {
                                    let v: Vec<f32> = arr.iter()
                                        .filter_map(|o| resolve(doc, o).and_then(num))
                                        .collect();
                                    if v.len() == 6 {
                                        let m = Matrix { a: v[0], b: v[1], c: v[2],
                                                         d: v[3], e: v[4], f: v[5] };
                                        form_ctm = m.mul(gs.ctm);
                                    }
                                }
                                let form_res = dict_get(doc, &stream.dict, b"Resources")
                                    .and_then(|o| as_dict(doc, o))
                                    .cloned()
                                    .unwrap_or_else(|| resources.clone());
                                let form_fonts = resource_fonts(doc, &form_res);
                                let merged_fonts = if form_fonts.is_empty() {
                                    fonts.clone()
                                } else {
                                    form_fonts
                                };
                                let data = stream_bytes(stream); if !data.is_empty() {
                                    let form_key = match xobj {
                                        Object::Reference(id) =>
                                            format!("form:{}:{}", id.0, id.1),
                                        _ => "form:direct".to_string(),
                                    };
                                    let mut form_state = InterpState::new(form_ctm);
                                    form_state.gs.color = gs.color;
                                    interpret(doc, &data, &form_res, &merged_fonts,
                                              &form_key, &mut form_state, runs, depth + 1);
                                }
                            }
                        }
                    }
                }
            }
            _ => {}
        }
    }
}

/// parts: (string bytes, TJ adjustment after it in thousandths of em)
fn show_text(
    ts: &mut TextState,
    gs: &GState,
    fonts: &HashMap<String, FontInternal>,
    parts: &[(Vec<u8>, f32)],
    runs: &mut Vec<Run>,
    location: OpLocation,
    in_form: bool,
) {
    let font = match fonts.get(&ts.font_name) {
        Some(f) => f,
        None => return,
    };
    if ts.font_size == 0.0 {
        return;
    }
    let mut text = String::new();
    let mut advance_text = 0f32; // in text space units
    for (bytes, tj_adj) in parts {
        text.push_str(&font.decode(bytes));
        // Glyph advances
        let mut glyph_units = 0f32;
        let mut spaces = 0usize;
        if font.code_len == 2 {
            for pair in bytes.chunks(2) {
                let code = if pair.len() == 2 {
                    ((pair[0] as u32) << 8) | pair[1] as u32
                } else {
                    pair[0] as u32
                };
                glyph_units += font.width_of_code(code);
            }
        } else {
            for &b in bytes {
                glyph_units += font.width_of_code(b as u32);
                if b == b' ' {
                    spaces += 1;
                }
            }
        }
        let glyph_count = if font.code_len == 2 {
            (bytes.len() + 1) / 2
        } else {
            bytes.len()
        };
        advance_text += ((glyph_units / 1000.0) * ts.font_size
            + ts.char_space * glyph_count as f32
            + ts.word_space * spaces as f32)
            * (ts.h_scale / 100.0);
        advance_text += (-tj_adj / 1000.0) * ts.font_size * (ts.h_scale / 100.0);
    }

    let render = ts.tm.mul(gs.ctm);
    let (x, y) = render.point(0.0, ts.rise);
    let x_scale = (render.a * render.a + render.b * render.b).sqrt();
    let y_scale = (render.c * render.c + render.d * render.d).sqrt();
    let eff_size = (ts.font_size * y_scale).abs();
    let width = (advance_text * x_scale).abs();

    if !text.trim().is_empty() && eff_size > 0.5 {
        let (r, g, b) = gs.color;
        let color_rgb = (((r.clamp(0.0, 1.0) * 255.0) as i32) << 16)
            | (((g.clamp(0.0, 1.0) * 255.0) as i32) << 8)
            | ((b.clamp(0.0, 1.0) * 255.0) as i32);
        runs.push(Run {
            text,
            x,
            baseline_y: y,
            width: width.max(1.0),
            font_size: eff_size,
            resource_name: ts.font_name.clone(),
            color_rgb,
            location,
            raw_font_size: ts.font_size,
            orig_tz: ts.h_scale,
            in_form,
            font_base: font.base_font.clone(),
        });
    }
    // Advance text matrix.
    ts.tm = Matrix::translate(advance_text, 0.0).mul(ts.tm);
}

fn merge_runs(
    mut runs: Vec<Run>,
    fonts: &HashMap<String, FontInternal>,
    page: usize,
    next_id: &mut usize,
) -> Vec<Block> {
    runs.sort_by(|a, b| {
        if (a.baseline_y - b.baseline_y).abs() > 2.0 {
            b.baseline_y.partial_cmp(&a.baseline_y).unwrap_or(std::cmp::Ordering::Equal)
        } else {
            a.x.partial_cmp(&b.x).unwrap_or(std::cmp::Ordering::Equal)
        }
    });
    let mut blocks: Vec<Block> = Vec::new();
    for r in runs {
        let merge = blocks.last().map(|cur: &Block| {
            let gap = r.x - (cur.x + cur.width);
            (r.baseline_y - cur.baseline_y).abs() <= (cur.font_size * 0.35).max(2.0)
                && (r.font_size - cur.font_size).abs() <= 0.6
                && r.resource_name == cur.resource_name
                && gap >= -cur.font_size * 0.5
                && gap <= cur.font_size * 1.4
        }).unwrap_or(false);
        if merge {
            let cur = blocks.last_mut().unwrap();
            let gap = r.x - (cur.x + cur.width);
            if gap > cur.font_size * 0.22 && !cur.text.ends_with(' ') && !r.text.starts_with(' ') {
                cur.text.push(' ');
            }
            cur.text.push_str(&r.text);
            cur.width = (r.x + r.width) - cur.x;
            cur.height = cur.height.max(r.font_size);
            if !cur.locations.contains(&r.location) {
                cur.locations.push(r.location.clone());
            }
        } else {
            let font = fonts.get(&r.resource_name);
            let font_name = font.map(|f| f.base_font.clone()).unwrap_or_else(|| r.font_base.clone());
            let block = Block {
                id: *next_id,
                page,
                text: r.text.clone(),
                x: r.x,
                baseline_y: r.baseline_y,
                width: r.width,
                height: r.font_size,
                font_size: r.font_size,
                bold: is_bold_name(&font_name),
                italic: is_italic_name(&font_name),
                kind: classify(&font_name, &r.text),
                color_rgb: r.color_rgb,
                resource_name: r.resource_name.clone(),
                subset: font.map(|f| f.subset).unwrap_or(false),
                embedded: font.map(|f| f.embedded).unwrap_or(false),
                locations: vec![r.location.clone()],
                raw_font_size: r.raw_font_size,
                orig_tz: r.orig_tz,
                in_form: r.in_form,
                font_name,
                script: String::new(),
                secondary_script: String::new(),
                script_percent: 0.0,
                language: String::new(),
                language_native: String::new(),
                language_confidence: String::new(),
                font_exact_name: String::new(),
                font_confidence_kind: String::new(),
                legacy_label: String::new(),
                coverage_chars: String::new(),
                glyph_count: 0,
            };
            *next_id += 1;
            blocks.push(block);
        }
    }
    for b in &mut blocks {
        b.text = b.text.trim().to_string();
    }
    blocks.retain(|b| !b.text.is_empty());
    // --- v2.1 detection pass: script + language + exact font per block ---
    for b in &mut blocks {
        let font = fonts.get(&b.resource_name);
        let metrics = font.map(|f| f.metric_profile());
        let identity = crate::detect::identify_font(
            &b.font_name, metrics.as_ref(), &b.text);
        let analysis = crate::detect::analyze_text(&b.text);
        b.script = analysis.script;
        b.secondary_script = analysis.secondary_script;
        b.script_percent = analysis.script_percent;
        b.language = analysis.language;
        b.language_native = analysis.native_name;
        b.language_confidence = analysis.language_confidence.to_string();
        // Legacy-encoded text looks like Latin; report the real language.
        if !identity.legacy_label.is_empty()
            && (b.script == "Latin" || b.script == "Common")
        {
            if let Some((script, label)) = crate::detect::legacy_info(&b.font_name) {
                b.script = script.to_string();
                b.language = label.to_string();
                b.language_native = crate::detect::native_name(
                    match script {
                        "Bengali" => "Bengali",
                        "Devanagari" => "Hindi",
                        "Tamil" => "Tamil",
                        _ => "English",
                    }).to_string();
                b.language_confidence = "medium".into();
            }
        }
        b.font_exact_name = identity.exact_name;
        b.font_confidence_kind = identity.confidence_kind;
        b.legacy_label = identity.legacy_label;
        if let Some(f) = font {
            b.coverage_chars = f.coverage_chars().iter().take(3000).collect();
            b.glyph_count = f.glyph_count();
        }
    }
    blocks
}
