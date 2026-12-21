//! FontPDF Editor Rust core.
//!
//! All PDF intelligence lives here: text/font extraction, the three
//! font-preservation tiers, edit application, sample generation.
//! Exposed to the C++ JNI bridge through a small C ABI returning JSON.

pub mod apply;
pub mod detect;
pub mod encoding;
pub mod extract;
pub mod fontembed;
pub mod model;
pub mod pdfutil;
pub mod sample;

use std::ffi::{CStr, CString};
use std::os::raw::c_char;
use std::panic;

pub const VERSION: &str = "fontpdf-core 2.1.0 (Rust)";

fn json_string<T: serde::Serialize>(value: &T) -> *mut c_char {
    let s = serde_json::to_string(value)
        .unwrap_or_else(|_| "{\"ok\":false,\"error\":\"json encode failed\"}".to_string());
    CString::new(s).map(|c| c.into_raw()).unwrap_or(std::ptr::null_mut())
}

unsafe fn read_cstr(ptr: *const c_char) -> Option<String> {
    if ptr.is_null() {
        return None;
    }
    CStr::from_ptr(ptr).to_str().ok().map(|s| s.to_string())
}

/// Extract pages/blocks/fonts as JSON. Caller frees with fontpdf_free_string.
#[no_mangle]
pub extern "C" fn fontpdf_extract(pdf_path: *const c_char) -> *mut c_char {
    let result = panic::catch_unwind(|| {
        let path = match unsafe { read_cstr(pdf_path) } {
            Some(p) => p,
            None => return model::ExtractOut::err("Invalid path"),
        };
        extract::extract_document(&path)
    });
    match result {
        Ok(out) => json_string(&out),
        Err(_) => json_string(&model::ExtractOut::err("Rust core panic during extract")),
    }
}

/// Apply edits JSON to in_path, write out_path. Returns JSON with tiers used.
#[no_mangle]
pub extern "C" fn fontpdf_apply(
    in_path: *const c_char,
    out_path: *const c_char,
    edits_json: *const c_char,
) -> *mut c_char {
    let result = panic::catch_unwind(|| {
        let (inp, outp, json) = match unsafe {
            (read_cstr(in_path), read_cstr(out_path), read_cstr(edits_json))
        } {
            (Some(a), Some(b), Some(c)) => (a, b, c),
            _ => return model::ApplyOut::err("Invalid arguments"),
        };
        let parsed: model::EditsIn = match serde_json::from_str(&json) {
            Ok(p) => p,
            Err(e) => return model::ApplyOut::err(format!("Edits JSON parse failed: {}", e)),
        };
        apply::apply_edits(&inp, &outp, &parsed.edits)
    });
    match result {
        Ok(out) => json_string(&out),
        Err(_) => json_string(&model::ApplyOut::err("Rust core panic during apply")),
    }
}

/// Generate the sample PDF at out_path. Returns JSON {ok,error?}.
#[no_mangle]
pub extern "C" fn fontpdf_make_sample(out_path: *const c_char) -> *mut c_char {
    let result = panic::catch_unwind(|| {
        let path = match unsafe { read_cstr(out_path) } {
            Some(p) => p,
            None => return model::ApplyOut::err("Invalid path"),
        };
        match sample::make_sample(&path) {
            Ok(()) => model::ApplyOut { ok: true, error: None, tiers: vec![] },
            Err(e) => model::ApplyOut::err(e),
        }
    });
    match result {
        Ok(out) => json_string(&out),
        Err(_) => json_string(&model::ApplyOut::err("Rust core panic during sample")),
    }
}

#[no_mangle]
pub extern "C" fn fontpdf_version() -> *mut c_char {
    CString::new(VERSION).map(|c| c.into_raw()).unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "C" fn fontpdf_free_string(ptr: *mut c_char) {
    if !ptr.is_null() {
        unsafe {
            let _ = CString::from_raw(ptr);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use model::*;

    fn temp_path(name: &str) -> String {
        let dir = std::env::temp_dir().join("fontpdf-core-tests");
        std::fs::create_dir_all(&dir).unwrap();
        dir.join(name).to_string_lossy().into_owned()
    }

    fn find_block<'a>(out: &'a ExtractOut, needle: &str) -> Option<&'a Block> {
        out.pages.iter().flat_map(|p| p.blocks.iter()).find(|b| b.text.contains(needle))
    }

    #[test]
    fn sample_extracts_known_text_and_fonts() {
        let path = temp_path("sample.pdf");
        sample::make_sample(&path).expect("sample");
        let out = extract::extract_document(&path);
        assert!(out.ok, "extract failed: {:?}", out.error);
        assert_eq!(out.pages.len(), 2);
        let name = find_block(&out, "Nayem Hossain").expect("name block");
        assert!(name.font_name.contains("Helvetica"), "font: {}", name.font_name);
        assert!((name.font_size - 12.0).abs() < 0.6, "size {}", name.font_size);
        assert!(name.x > 40.0 && name.baseline_y > 100.0);
        let serif = find_block(&out, "Serif line").expect("serif block");
        assert!(serif.font_name.contains("Times"), "font: {}", serif.font_name);
        assert_eq!(serif.kind, KIND_SERIF);
        assert!(out.fonts.iter().any(|f| f.name.contains("Courier")));
    }

    #[test]
    fn exact_tier_edit_reuses_original_font() {
        let path = temp_path("sample2.pdf");
        let out_path = temp_path("sample2-edited.pdf");
        sample::make_sample(&path).expect("sample");
        let out = extract::extract_document(&path);
        let block = find_block(&out, "Amount due").expect("amount block").clone();
        let edit = EditIn {
            edit_type: 0,
            page: block.page,
            old_text: block.text.clone(),
            new_text: "Amount due: 2500 taka only.".into(),
            x: block.x,
            baseline_y: block.baseline_y,
            width: block.width,
            height: block.height,
            font_size: block.font_size,
            font_name: block.font_name.clone(),
            resource_name: block.resource_name.clone(),
            kind: block.kind,
            bold: block.bold,
            italic: block.italic,
            fit_width: true,
            text_color: 0xFF000000u32 as i32 as i64,
            bg_color: 0xFFFFFFFFu32 as i32 as i64,
            locations: block.locations.clone(),
            orig_font_size: block.font_size,
            raw_font_size: block.raw_font_size,
            orig_tz: block.orig_tz,
            orig_color: 0xFF000000u32 as i32 as i64,
            script: String::new(),
        };
        let applied = apply::apply_edits(&path, &out_path, &[edit]);
        assert!(applied.ok, "apply failed: {:?}", applied.error);
        assert_eq!(applied.tiers, vec![1], "expected exact tier");
        let re = extract::extract_document(&out_path);
        let edited = find_block(&re, "2500 taka").expect("edited block");
        assert!(edited.font_name.contains("Helvetica"));
    }

    #[test]
    fn unencodable_chars_fall_back_and_reextract() {
        let path = temp_path("sample3.pdf");
        let out_path = temp_path("sample3-edited.pdf");
        sample::make_sample(&path).expect("sample");
        let out = extract::extract_document(&path);
        // Embedded line if a system font existed at sample time; otherwise
        // use a standard line and add Bangla (unencodable in WinAnsi).
        let (block, new_text) = match find_block(&out, "Embedded font line") {
            Some(b) => (b.clone(), "Embedded font line: QWERTY 98765.".to_string()),
            None => {
                let b = find_block(&out, "Amount due").expect("amount").clone();
                (b, "Amount due: \u{09E7}\u{09EB}\u{09E6}\u{09E6} taka.".to_string())
            }
        };
        let edit = EditIn {
            edit_type: 0,
            page: block.page,
            old_text: block.text.clone(),
            new_text: new_text.clone(),
            x: block.x,
            baseline_y: block.baseline_y,
            width: block.width,
            height: block.height,
            font_size: block.font_size,
            font_name: block.font_name.clone(),
            resource_name: block.resource_name.clone(),
            kind: block.kind,
            bold: block.bold,
            italic: block.italic,
            fit_width: false,
            text_color: 0xFF000000u32 as i32 as i64,
            bg_color: 0xFFFFFFFFu32 as i32 as i64,
            locations: block.locations.clone(),
            orig_font_size: block.font_size,
            raw_font_size: block.raw_font_size,
            orig_tz: block.orig_tz,
            orig_color: 0xFF000000u32 as i32 as i64,
            script: String::new(),
        };
        let applied = apply::apply_edits(&path, &out_path, &[edit]);
        assert!(applied.ok, "apply failed: {:?}", applied.error);
        assert!(applied.tiers[0] >= 2, "expected fallback tier, got {}", applied.tiers[0]);
        let re = extract::extract_document(&out_path);
        assert!(re.ok);
        // The new text (or its Latin part) must be extractable again.
        let needle = if new_text.contains("QWERTY") { "QWERTY" } else { "Amount due" };
        assert!(find_block(&re, needle).is_some(),
                "re-extract missing '{}'; blocks: {:?}",
                needle,
                re.pages[0].blocks.iter().map(|b| b.text.clone()).collect::<Vec<_>>());
    }

    #[test]
    fn in_place_edit_no_cover_background_unchanged() {
        // Build a PDF with a colored background rect behind the text.
        let path = temp_path("bg.pdf");
        let out_path = temp_path("bg-edited.pdf");
        {
            use lopdf::{Dictionary, Document, Object, Stream};
            let mut doc = Document::with_version("1.5");
            let pages_id = doc.new_object_id();
            let mut fd = Dictionary::new();
            fd.set("Type", Object::Name(b"Font".to_vec()));
            fd.set("Subtype", Object::Name(b"Type1".to_vec()));
            fd.set("BaseFont", Object::Name(b"Helvetica".to_vec()));
            fd.set("Encoding", Object::Name(b"WinAnsiEncoding".to_vec()));
            let font_id = doc.add_object(Object::Dictionary(fd));
            let mut font_dict = Dictionary::new();
            font_dict.set("F1", Object::Reference(font_id));
            let mut resources = Dictionary::new();
            resources.set("Font", Object::Dictionary(font_dict));
            // Red background rect + white text on top of it.
            let content = "1 0 0 rg 40 700 400 40 re f\n\
                           BT /F1 16 Tf 1 1 1 rg 1 0 0 1 56 714 Tm (Secret Title Here) Tj ET\n";
            let stream = Stream::new(Dictionary::new(), content.as_bytes().to_vec());
            let content_id = doc.add_object(Object::Stream(stream));
            let mut page = Dictionary::new();
            page.set("Type", Object::Name(b"Page".to_vec()));
            page.set("Parent", Object::Reference(pages_id));
            page.set("MediaBox", Object::Array(vec![
                Object::Integer(0), Object::Integer(0),
                Object::Real(595.28), Object::Real(841.89)]));
            page.set("Contents", Object::Reference(content_id));
            page.set("Resources", Object::Dictionary(resources));
            let page_id = doc.add_object(Object::Dictionary(page));
            let mut pages = Dictionary::new();
            pages.set("Type", Object::Name(b"Pages".to_vec()));
            pages.set("Kids", Object::Array(vec![Object::Reference(page_id)]));
            pages.set("Count", Object::Integer(1));
            doc.objects.insert(pages_id, Object::Dictionary(pages));
            let mut catalog = Dictionary::new();
            catalog.set("Type", Object::Name(b"Catalog".to_vec()));
            catalog.set("Pages", Object::Reference(pages_id));
            let catalog_id = doc.add_object(Object::Dictionary(catalog));
            doc.trailer.set("Root", Object::Reference(catalog_id));
            doc.save(&path).expect("save bg pdf");
        }

        let out = extract::extract_document(&path);
        assert!(out.ok, "extract failed: {:?}", out.error);
        let block = find_block(&out, "Secret Title")
            .unwrap_or_else(|| {
                let doc = lopdf::Document::load(&path).expect("reload bg");
                let page_id = *doc.get_pages().values().next().unwrap();
                let streams = extract::page_content_streams(&doc, page_id);
                let ops: Vec<String> = streams.iter().flat_map(|(_, d)| {
                    lopdf::content::Content::decode(d)
                        .map(|c| c.operations.iter().map(|o| o.operator.clone()).collect::<Vec<_>>())
                        .unwrap_or_else(|e| vec![format!("decode-err:{}", e)])
                }).collect();
                let page_obj = format!("{:?}", doc.objects.get(&page_id));
                let all_objs: Vec<String> = doc.objects.iter().map(|(id, o)| {
                    let kind = match o {
                        lopdf::Object::Stream(st) => format!("stream len={} dict={:?}", st.content.len(), st.dict),
                        lopdf::Object::Dictionary(_) => "dict".into(),
                        other => format!("{:?}", std::mem::discriminant(other)),
                    };
                    format!("{:?}:{}", id, kind)
                }).collect();
                panic!("title block missing; pages={} fonts={:?} streams={} ops={:?} raw={:?} page={} objs={:?}",
                    out.pages.len(),
                    out.fonts.iter().map(|f| f.name.clone()).collect::<Vec<_>>(),
                    streams.len(), ops,
                    streams.first().map(|(_, d)| String::from_utf8_lossy(d).into_owned()),
                    page_obj, all_objs)
            })
            .clone();
        assert!(!block.locations.is_empty(), "block must carry operator locations");
        let edit = EditIn {
            edit_type: 0,
            page: block.page,
            old_text: block.text.clone(),
            new_text: "Public Title Now".into(),
            x: block.x,
            baseline_y: block.baseline_y,
            width: block.width,
            height: block.height,
            font_size: block.font_size,
            font_name: block.font_name.clone(),
            resource_name: block.resource_name.clone(),
            kind: block.kind,
            bold: block.bold,
            italic: block.italic,
            fit_width: true,
            text_color: 0xFFFFFFFFu32 as i32 as i64,
            bg_color: 0xFFFF0000u32 as i32 as i64,
            locations: block.locations.clone(),
            orig_font_size: block.font_size,
            raw_font_size: block.raw_font_size,
            orig_tz: block.orig_tz,
            orig_color: 0xFFFFFFFFu32 as i32 as i64,
            script: String::new(),
        };
        let applied = apply::apply_edits(&path, &out_path, &[edit]);
        assert!(applied.ok, "apply failed: {:?}", applied.error);
        assert_eq!(applied.tiers, vec![1]);

        // Re-extract: new text present, old text gone.
        let re = extract::extract_document(&out_path);
        assert!(find_block(&re, "Public Title Now").is_some());
        assert!(find_block(&re, "Secret").is_none(), "old text must be gone");

        // Content stream: background rect op unchanged, exactly one rect
        // (the original background) — no cover rect added by us.
        let doc = lopdf::Document::load(&out_path).expect("reload");
        let page_id = *doc.get_pages().values().next().unwrap();
        let streams = extract::page_content_streams(&doc, page_id);
        assert_eq!(streams.len(), 1, "no appended stream for in-place edit");
        let content = lopdf::content::Content::decode(&streams[0].1).expect("decode");
        let rects: Vec<_> = content.operations.iter()
            .filter(|op| op.operator == "re").collect();
        assert_eq!(rects.len(), 1, "exactly the original background rect, no cover");
        let nums: Vec<f32> = rects[0].operands.iter()
            .filter_map(|o| crate::pdfutil::num(o)).collect();
        assert_eq!(nums, vec![40.0, 700.0, 400.0, 40.0], "background rect unchanged");
        let fills = content.operations.iter().filter(|op| op.operator == "f").count();
        assert_eq!(fills, 1);
    }

    #[test]
    fn delete_empties_operator_no_cover() {
        let path = temp_path("sample-del.pdf");
        let out_path = temp_path("sample-del-edited.pdf");
        sample::make_sample(&path).expect("sample");
        let out = extract::extract_document(&path);
        let block = find_block(&out, "Amount due").expect("amount").clone();
        let edit = EditIn {
            edit_type: 1,
            page: block.page,
            old_text: block.text.clone(),
            new_text: String::new(),
            x: block.x,
            baseline_y: block.baseline_y,
            width: block.width,
            height: block.height,
            font_size: block.font_size,
            font_name: block.font_name.clone(),
            resource_name: block.resource_name.clone(),
            kind: block.kind,
            bold: block.bold,
            italic: block.italic,
            fit_width: false,
            text_color: 0,
            bg_color: 0,
            locations: block.locations.clone(),
            orig_font_size: block.font_size,
            raw_font_size: block.raw_font_size,
            orig_tz: block.orig_tz,
            orig_color: 0,
            script: String::new(),
        };
        let applied = apply::apply_edits(&path, &out_path, &[edit]);
        assert!(applied.ok, "delete failed: {:?}", applied.error);
        let re = extract::extract_document(&out_path);
        assert!(find_block(&re, "Amount due").is_none(), "deleted text must be gone");
        // Sample has exactly one rect (footer rule); delete adds none.
        let doc = lopdf::Document::load(&out_path).expect("reload");
        let page_id = *doc.get_pages().values().next().unwrap();
        let streams = extract::page_content_streams(&doc, page_id);
        let rect_count: usize = streams.iter().map(|(_, data)| {
            lopdf::content::Content::decode(data)
                .map(|c| c.operations.iter().filter(|op| op.operator == "re").count())
                .unwrap_or(0)
        }).sum();
        assert_eq!(rect_count, 1, "only the original footer rect");
    }

    #[test]
    fn edit_without_locations_is_refused() {
        let path = temp_path("sample-noloc.pdf");
        let out_path = temp_path("sample-noloc-edited.pdf");
        sample::make_sample(&path).expect("sample");
        let edit = EditIn {
            edit_type: 0, page: 0,
            old_text: "x".into(), new_text: "y".into(),
            x: 56.0, baseline_y: 700.0, width: 100.0, height: 12.0,
            font_size: 12.0, font_name: "Helvetica".into(),
            resource_name: "F1".into(), kind: 0, bold: false, italic: false,
            fit_width: false, text_color: 0, bg_color: 0,
            locations: vec![], orig_font_size: 12.0, raw_font_size: 12.0,
            orig_tz: 100.0, orig_color: 0,
            script: String::new(),
        };
        let applied = apply::apply_edits(&path, &out_path, &[edit]);
        assert!(!applied.ok, "must refuse instead of painting a background box");
    }

    #[test]
    fn detection_report_on_sample() {
        let path = temp_path("sample-detect.pdf");
        sample::make_sample(&path).expect("sample");
        let out = extract::extract_document(&path);
        assert!(out.ok, "extract failed: {:?}", out.error);
        // English detected at document level.
        assert!(out.languages.iter().any(|l| l.language == "English"),
                "languages: {:?}", out.languages.iter().map(|l| &l.language).collect::<Vec<_>>());
        // Helvetica identified exactly with coverage + encoding info.
        let helv = out.fonts.iter().find(|f| f.exact_name == "Helvetica")
            .expect("Helvetica detection");
        assert_eq!(helv.confidence_kind, "exact-name");
        assert!(helv.glyph_count > 50, "glyphs {}", helv.glyph_count);
        assert!(!helv.encoding.is_empty());
        assert!(helv.scripts.contains(&"Latin".to_string()));
        assert!(!helv.used_on_pages.is_empty());
        // Blocks carry script/language/exact font.
        let name = find_block(&out, "Nayem Hossain").expect("name block");
        assert_eq!(name.script, "Latin");
        assert_eq!(name.font_exact_name, "Helvetica");
        assert!(!name.coverage_chars.is_empty());
    }
}
