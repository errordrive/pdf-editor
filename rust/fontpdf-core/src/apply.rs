//! Applying edits IN PLACE: rewrite the original shown-text operators
//! (Tj/TJ/'/") inside the original content stream. No cover/background
//! rect is ever painted — the old glyphs simply never render, and the
//! background (color, photo, gradient) stays 100% untouched.
//!
//! Tier 1 exact original font resource, tier 2 matched embedded system
//! TTF (Tf switch inserted before the op, original Tf restored after),
//! tier 3 standard-14 Type1. Add-text appends a fresh content stream
//! (nothing to cover). If a block has no recorded operator locations,
//! the edit is refused instead of painting over it.

use crate::encoding;
use crate::extract::page_content_ids;
use crate::fontembed;
use crate::model::*;
use crate::pdfutil::*;
use lopdf::content::{Content, Operation};
use lopdf::{Dictionary, Document, Object, ObjectId, StringFormat};
use std::collections::HashMap;

fn color_ops(argb: i64) -> (f32, f32, f32) {
    let r = ((argb >> 16) & 0xFF) as f32 / 255.0;
    let g = ((argb >> 8) & 0xFF) as f32 / 255.0;
    let b = (argb & 0xFF) as f32 / 255.0;
    (r, g, b)
}

fn standard_font_name(kind: i32, bold: bool, italic: bool) -> &'static str {
    match kind {
        KIND_SERIF => {
            if bold && italic { "Times-BoldItalic" }
            else if bold { "Times-Bold" }
            else if italic { "Times-Italic" }
            else { "Times-Roman" }
        }
        KIND_MONO => {
            if bold && italic { "Courier-BoldOblique" }
            else if bold { "Courier-Bold" }
            else if italic { "Courier-Oblique" }
            else { "Courier" }
        }
        _ => {
            if bold && italic { "Helvetica-BoldOblique" }
            else if bold { "Helvetica-Bold" }
            else if italic { "Helvetica-Oblique" }
            else { "Helvetica" }
        }
    }
}

/// Ensure the page has its own Resources/Font dicts (clone inherited/shared
/// ones) and insert `name -> font_id`.
fn add_font_to_page(doc: &mut Document, page_id: ObjectId, name: &str, font_id: ObjectId) -> bool {
    let mut resources = page_resources(doc, page_id).unwrap_or_default();
    let mut font_dict = dict_get(doc, &resources, b"Font")
        .and_then(|o| as_dict(doc, o))
        .cloned()
        .unwrap_or_default();
    font_dict.set(name, Object::Reference(font_id));
    resources.set("Font", Object::Dictionary(font_dict));
    match doc.objects.get_mut(&page_id) {
        Some(Object::Dictionary(page)) => {
            page.set("Resources", Object::Dictionary(resources));
            true
        }
        Some(Object::Stream(stream)) => {
            stream.dict.set("Resources", Object::Dictionary(resources));
            true
        }
        _ => false,
    }
}

/// Add a font resource to a Form XObject's own Resources (for in-place
/// edits of text inside forms, where page resources do not apply).
fn add_font_to_form(doc: &mut Document, form_id: ObjectId, name: &str, font_id: ObjectId) -> bool {
    let mut resources = match doc.objects.get(&form_id) {
        Some(Object::Stream(stream)) => dict_get(doc, &stream.dict, b"Resources")
            .and_then(|o| as_dict(doc, o)).cloned().unwrap_or_default(),
        _ => return false,
    };
    let mut font_dict = dict_get(doc, &resources, b"Font")
        .and_then(|o| as_dict(doc, o)).cloned().unwrap_or_default();
    font_dict.set(name, Object::Reference(font_id));
    resources.set("Font", Object::Dictionary(font_dict));
    match doc.objects.get_mut(&form_id) {
        Some(Object::Stream(stream)) => {
            stream.dict.set("Resources", Object::Dictionary(resources));
            true
        }
        _ => false,
    }
}

fn fresh_resource_name(existing: &HashMap<String, FontInternal>, counter: &mut usize) -> String {
    loop {
        *counter += 1;
        let name = format!("FPDF{}", counter);
        if !existing.contains_key(&name) {
            return name;
        }
    }
}

/// Resolve a stream key to the stream object id to rewrite.
/// "page:<idx>" is relative to the edit's page; "form:<num>:<gen>" is absolute.
fn stream_object_id(doc: &Document, page_id: ObjectId, key: &str) -> Option<ObjectId> {
    if let Some(idx) = key.strip_prefix("page:") {
        let idx: usize = idx.parse().ok()?;
        page_content_ids(doc, page_id).get(idx).cloned().flatten()
    } else if let Some(rest) = key.strip_prefix("form:") {
        let mut parts = rest.split(':');
        let num: u32 = parts.next()?.parse().ok()?;
        let gen: u16 = parts.next()?.parse().ok()?;
        Some((num, gen))
    } else {
        None
    }
}

/// One planned in-place edit against one stream.
struct PlannedEdit {
    edit_index: usize,
    /// Operator indices in this stream, first is the replacement target.
    ops: Vec<usize>,
    /// Setup ops inserted before the first op (Tf/Tz/color switches).
    setup: Vec<Operation>,
    /// Restore ops inserted after the first op.
    restore: Vec<Operation>,
    /// New encoded bytes for the first op; None = delete (empty all ops).
    replacement: Option<Vec<u8>>,
}

fn set_op_text(op: &mut Operation, bytes: &[u8]) {
    let s = Object::String(bytes.to_vec(), StringFormat::Hexadecimal);
    match op.operator.as_str() {
        "TJ" => {
            op.operator = "Tj".to_string();
            op.operands = vec![s];
        }
        "\"" => {
            if op.operands.len() >= 3 {
                op.operands[2] = s;
            } else {
                op.operator = "Tj".to_string();
                op.operands = vec![s];
            }
        }
        _ => {
            // Tj and '
            op.operands = vec![s];
        }
    }
}

pub fn apply_edits(in_path: &str, out_path: &str, edits: &[EditIn]) -> ApplyOut {
    let mut doc = match Document::load(in_path) {
        Ok(d) => d,
        Err(e) => return ApplyOut::err(format!("PDF load failed: {}", e)),
    };
    if doc.is_encrypted() {
        let _ = doc.decrypt("");
    }
    let pages = page_ids(&doc);
    let mut tiers: Vec<i32> = vec![3; edits.len()];
    let mut name_counter = 0usize;
    let mut embed_cache: HashMap<String, fontembed::EmbeddedFont> = HashMap::new();
    let mut standard_cache: HashMap<String, ObjectId> = HashMap::new();

    // stream object id -> planned edits against it
    let mut planned: HashMap<ObjectId, Vec<PlannedEdit>> = HashMap::new();
    // page index -> appended add-text content
    let mut appended: HashMap<usize, String> = HashMap::new();

    for (i, e) in edits.iter().enumerate() {
        let page_id = match pages.get(e.page) {
            Some(id) => *id,
            None => return ApplyOut::err(format!("Page {} does not exist", e.page + 1)),
        };
        let resources = page_resources(&doc, page_id).unwrap_or_default();
        let fonts = resource_fonts(&doc, &resources);

        // ---- Add text: appended stream, no background involved ----
        if e.edit_type == 2 {
            if e.new_text.is_empty() {
                tiers[i] = 1;
                continue;
            }
            let (rname, encoded, tier) = match resolve_new_font(
                &mut doc, page_id, None, &fonts, e, &mut embed_cache,
                &mut standard_cache, &mut name_counter,
            ) {
                Some(v) => v,
                None => return ApplyOut::err(format!(
                    "Ei text-er script ({}) er jonno phone-e usable system font pawa jayni —                      garble na kore edit-ta refuse kora holo.", edit_script(e))),
            };
            tiers[i] = tier;
            let (r, g, b) = color_ops(e.text_color);
            let hex: String = encoded.iter().map(|x| format!("{:02X}", x)).collect();
            let content = appended.entry(e.page).or_insert_with(|| "q\n".to_string());
            content.push_str(&format!(
                "BT /{} {:.2} Tf {:.4} {:.4} {:.4} rg 1 0 0 1 {:.2} {:.2} Tm <{}> Tj ET\n",
                rname, e.font_size, r, g, b, e.x, e.baseline_y, hex
            ));
            continue;
        }

        // ---- Replace / delete: must have operator locations ----
        if e.locations.is_empty() {
            return ApplyOut::err(
                "Ei text block-ta in-place edit kora jacche na (operator location nai). \
                 Background box diye dhaka hobe na bole edit-ta refuse kora holo.");
        }

        // Group this edit's locations by stream.
        let mut by_stream: Vec<(ObjectId, Vec<usize>)> = Vec::new();
        for loc in &e.locations {
            let sid = match stream_object_id(&doc, page_id, &loc.stream) {
                Some(id) => id,
                None => return ApplyOut::err(
                    "Text block-er content stream khuje pawa jayni — in-place edit refuse kora holo."),
            };
            if let Some(entry) = by_stream.iter_mut().find(|(id, _)| *id == sid) {
                if !entry.1.contains(&loc.op) {
                    entry.1.push(loc.op);
                }
            } else {
                by_stream.push((sid, vec![loc.op]));
            }
        }
        for (_, ops) in by_stream.iter_mut() {
            ops.sort_unstable();
        }

        if e.edit_type == 1 {
            // Delete: empty the operators. Nothing painted.
            tiers[i] = 1;
            for (sid, ops) in by_stream {
                planned.entry(sid).or_default().push(PlannedEdit {
                    edit_index: i,
                    ops,
                    setup: vec![],
                    restore: vec![],
                    replacement: None,
                });
            }
            continue;
        }

        // ---- Replace: resolve font tier ----
        let mut setup: Vec<Operation> = Vec::new();
        let mut restore: Vec<Operation> = Vec::new();
        let raw_size = if e.raw_font_size > 0.0 { e.raw_font_size } else { e.font_size };
        let size_ratio = if e.orig_font_size > 0.0 {
            e.font_size / e.orig_font_size
        } else {
            1.0
        };
        let new_raw_size = raw_size * size_ratio;
        let size_changed = (size_ratio - 1.0).abs() > 0.01;

        let mut resolved: Option<(Vec<u8>, f32, i32)> = None; // bytes, natural width pts, tier

        // Tier 1: exact original font, original Tf stays untouched
        // (unless the user changed size).
        if !e.resource_name.is_empty() {
            if let Some(font) = fonts.get(&e.resource_name) {
                if let Some(encoded) = font.encode_exact(&e.new_text, &e.old_text) {
                    let natural = font.text_width_pts(&encoded, e.font_size);
                    if size_changed {
                        setup.push(Operation::new("Tf", vec![
                            Object::Name(e.resource_name.clone().into_bytes()),
                            Object::Real(new_raw_size),
                        ]));
                        restore.push(Operation::new("Tf", vec![
                            Object::Name(e.resource_name.clone().into_bytes()),
                            Object::Real(raw_size),
                        ]));
                    }
                    resolved = Some((encoded, natural, 1));
                }
            }
        }

        // Tier 2/3: switch Tf to a new font resource, restore original after.
        if resolved.is_none() {
            let form_id = e.locations.first()
                .filter(|l| l.stream.starts_with("form:"))
                .and_then(|l| stream_object_id(&doc, page_id, &l.stream));
            match resolve_new_font(
                &mut doc, page_id, form_id, &fonts, e, &mut embed_cache,
                &mut standard_cache, &mut name_counter,
            ) {
                Some((rname, encoded, tier)) => {
                    let natural = natural_width(e, &encoded, tier, &embed_cache);
                    setup.push(Operation::new("Tf", vec![
                        Object::Name(rname.into_bytes()),
                        Object::Real(new_raw_size),
                    ]));
                    if !e.resource_name.is_empty() {
                        restore.push(Operation::new("Tf", vec![
                            Object::Name(e.resource_name.clone().into_bytes()),
                            Object::Real(raw_size),
                        ]));
                    }
                    resolved = Some((encoded, natural, tier));
                }
                None => return ApplyOut::err(format!(
                        "Ei text-er script ({}) er jonno phone-e usable system font pawa jayni —                          garble na kore edit-ta refuse kora holo.", edit_script(e))),
            }
        }

        let (encoded, natural, tier) = resolved.unwrap();
        tiers[i] = tier;

        // Fit original width via Tz, restored after.
        if e.fit_width && e.width > 0.0 && natural > 0.0 {
            let tz = (e.width / natural * 100.0).clamp(40.0, 250.0);
            if (tz - e.orig_tz).abs() > 1.0 {
                setup.push(Operation::new("Tz", vec![Object::Real(tz)]));
                restore.push(Operation::new("Tz", vec![Object::Real(e.orig_tz)]));
            }
        }

        // Color change only if the user actually picked a different color.
        if (e.text_color & 0xFFFFFF) != (e.orig_color & 0xFFFFFF) {
            let (r, g, b) = color_ops(e.text_color);
            setup.push(Operation::new("rg", vec![
                Object::Real(r), Object::Real(g), Object::Real(b)]));
            let (r, g, b) = color_ops(e.orig_color);
            restore.push(Operation::new("rg", vec![
                Object::Real(r), Object::Real(g), Object::Real(b)]));
        }

        // Full new text goes into the first operator overall; every other
        // operator of the block (same or other streams) is emptied.
        let mut first = true;
        for (sid, ops) in by_stream {
            if first {
                planned.entry(sid).or_default().push(PlannedEdit {
                    edit_index: i,
                    ops,
                    setup: std::mem::take(&mut setup),
                    restore: std::mem::take(&mut restore),
                    replacement: Some(encoded.clone()),
                });
                first = false;
            } else {
                planned.entry(sid).or_default().push(PlannedEdit {
                    edit_index: i,
                    ops,
                    setup: vec![],
                    restore: vec![],
                    replacement: None,
                });
            }
        }
    }

    // ---- Rewrite each affected stream in place ----
    for (sid, mut stream_edits) in planned {
        // Descending by first op index so insertions don't shift later targets.
        stream_edits.sort_by_key(|p| std::cmp::Reverse(p.ops.first().cloned().unwrap_or(0)));
        let stream = match doc.objects.get_mut(&sid) {
            Some(Object::Stream(s)) => s,
            _ => return ApplyOut::err("Content stream object missing during rewrite"),
        };
        let data = stream_bytes(stream);
        let mut content = match Content::decode(&data) {
            Ok(c) => c,
            Err(e) => return ApplyOut::err(format!("Content parse failed: {}", e)),
        };
        for plan in &stream_edits {
            let first_op = match plan.ops.first() {
                Some(o) => *o,
                None => continue,
            };
            if first_op >= content.operations.len() {
                return ApplyOut::err("Operator index out of range — PDF structure changed?");
            }
            // Empty the non-first operators of this block first (indices
            // are still original at this point).
            for &op_idx in plan.ops.iter().skip(1) {
                if op_idx < content.operations.len() {
                    set_op_text(&mut content.operations[op_idx], &[]);
                }
            }
            match &plan.replacement {
                Some(bytes) => set_op_text(&mut content.operations[first_op], bytes),
                None => set_op_text(&mut content.operations[first_op], &[]),
            }
            // Restore after, setup before (order keeps indices valid).
            for (j, op) in plan.restore.iter().enumerate() {
                content.operations.insert(first_op + 1 + j, op.clone());
            }
            for (j, op) in plan.setup.iter().enumerate() {
                content.operations.insert(first_op + j, op.clone());
            }
            let _ = plan.edit_index;
        }
        let encoded = match content.encode() {
            Ok(v) => v,
            Err(e) => return ApplyOut::err(format!("Content encode failed: {}", e)),
        };
        stream.set_content(encoded);
        stream.dict.remove(b"Filter");
        stream.dict.remove(b"DecodeParms");
        crate::pdfutil::compress_if_large(stream);
    }

    // ---- Append add-text streams ----
    for (page_idx, mut content) in appended {
        content.push_str("Q\n");
        let page_id = pages[page_idx];
        if let Err(err) = doc.add_page_contents(page_id, content.into_bytes()) {
            return ApplyOut::err(format!("Could not append added text: {}", err));
        }
    }

    match doc.save(out_path) {
        Ok(_) => ApplyOut { ok: true, error: None, tiers },
        Err(e) => ApplyOut::err(format!("Save failed: {}", e)),
    }
}

/// Script that decides the matched font: first non-Latin script with a
/// real share of the new text, else the primary script / Java hint.
fn edit_script(e: &EditIn) -> String {
    let profile = crate::detect::script_profile(&e.new_text);
    for share in &profile {
        if share.script != "Latin" && share.percent >= 15.0 {
            return share.script.to_string();
        }
    }
    if let Some(first) = profile.first() {
        return first.script.to_string();
    }
    if !e.script.is_empty() {
        return e.script.clone();
    }
    "Latin".to_string()
}

fn matched_candidates(e: &EditIn, script: &str) -> Vec<std::path::PathBuf> {
    let serif = e.kind == KIND_SERIF;
    let mut out = fontembed::find_system_fonts_for_script(script, e.bold, e.italic, serif);
    // Legacy kind-based candidates as extra fallback (Latin/Bangla paths).
    let kind = if script == "Bengali" { KIND_BANGLA } else { e.kind };
    if let Some(p) = fontembed::find_system_font(kind, e.bold, e.italic) {
        if !out.contains(&p) {
            out.push(p);
        }
    }
    out
}

fn natural_width(
    e: &EditIn,
    _encoded: &[u8],
    tier: i32,
    embed_cache: &HashMap<String, fontembed::EmbeddedFont>,
) -> f32 {
    if tier == 2 {
        let script = edit_script(e);
        for path in matched_candidates(e, &script) {
            let key = format!("{}|{}", path.display(), e.new_text);
            if let Some(embedded) = embed_cache.get(&key) {
                return embedded.text_width_pts(&e.new_text, e.font_size);
            }
        }
    }
    let base = standard_font_name(e.kind, e.bold, e.italic);
    e.new_text.chars().map(|c| approx_width(base, c)).sum::<f32>() / 1000.0 * e.font_size
}

/// Tier 2 (matched system font for the text's script, embedded) then
/// tier 3 (standard-14, Latin only). For non-Latin text with no usable
/// system font this returns None so the caller refuses with a clear
/// message instead of garbling the text with '?' substitutions.
/// Returns (resource name on the page, encoded bytes, tier).
fn resolve_new_font(
    doc: &mut Document,
    page_id: ObjectId,
    form_id: Option<ObjectId>,
    fonts: &HashMap<String, FontInternal>,
    e: &EditIn,
    embed_cache: &mut HashMap<String, fontembed::EmbeddedFont>,
    standard_cache: &mut HashMap<String, ObjectId>,
    name_counter: &mut usize,
) -> Option<(String, Vec<u8>, i32)> {
    let script = edit_script(e);
    for path in matched_candidates(e, &script) {
        let key = format!("{}|{}", path.display(), e.new_text);
        if !embed_cache.contains_key(&key) {
            let chars: Vec<char> = e.new_text.chars().collect();
            if let Some(embedded) = fontembed::embed_ttf(doc, &path, &chars) {
                embed_cache.insert(key.clone(), embedded);
            }
        }
        if let Some(embedded) = embed_cache.get(&key) {
            if let Some(encoded) = embedded.encode(&e.new_text) {
                let rname = fresh_resource_name(fonts, name_counter);
                let added = match form_id {
                    Some(fid) => add_font_to_form(doc, fid, &rname, embedded.font_id),
                    None => add_font_to_page(doc, page_id, &rname, embedded.font_id),
                };
                if added {
                    return Some((rname, encoded, 2));
                }
            }
        }
    }
    if script != "Latin" {
        return None; // refuse rather than garble non-Latin text
    }
    let base = standard_font_name(e.kind, e.bold, e.italic);
    let font_id = match standard_cache.get(base) {
        Some(id) => *id,
        None => {
            let mut fd = Dictionary::new();
            fd.set("Type", Object::Name(b"Font".to_vec()));
            fd.set("Subtype", Object::Name(b"Type1".to_vec()));
            fd.set("BaseFont", Object::Name(base.as_bytes().to_vec()));
            fd.set("Encoding", Object::Name(b"WinAnsiEncoding".to_vec()));
            let id = doc.add_object(Object::Dictionary(fd));
            standard_cache.insert(base.to_string(), id);
            id
        }
    };
    let latin: String = e.new_text.chars()
        .map(|c| if encoding::winansi_encode_char(c).is_some() { c } else { '?' })
        .collect();
    let encoded = encoding::winansi_encode(&latin).unwrap_or_default();
    let rname = fresh_resource_name(fonts, name_counter);
    let added = match form_id {
        Some(fid) => add_font_to_form(doc, fid, &rname, font_id),
        None => add_font_to_page(doc, page_id, &rname, font_id),
    };
    if added {
        return Some((rname, encoded, 3));
    }
    None
}
