//! Character encoding helpers: WinAnsi, ToUnicode CMaps, glyph names.

use std::collections::HashMap;

/// WinAnsiEncoding code points for 0x80..=0x9F (0 = undefined).
const WINANSI_HIGH: [u32; 32] = [
    0x20AC, 0, 0x201A, 0x0192, 0x201E, 0x2026, 0x2020, 0x2021, // 80-87
    0x02C6, 0x2030, 0x0160, 0x2039, 0x0152, 0, 0x017D, 0, // 88-8F
    0, 0x2018, 0x2019, 0x201C, 0x201D, 0x2022, 0x2013, 0x2014, // 90-97
    0x02DC, 0x2122, 0x0161, 0x203A, 0x0153, 0, 0x017E, 0x0178, // 98-9F
];

pub fn winansi_decode_byte(b: u8) -> Option<char> {
    match b {
        0x00..=0x7F => Some(b as char),
        0x80..=0x9F => {
            let cp = WINANSI_HIGH[(b - 0x80) as usize];
            if cp == 0 { None } else { char::from_u32(cp) }
        }
        _ => Some(b as char), // 0xA0..=0xFF == Latin-1
    }
}

pub fn winansi_encode_char(c: char) -> Option<u8> {
    let cp = c as u32;
    if cp < 0x80 || (0xA0..=0xFF).contains(&cp) {
        return Some(cp as u8);
    }
    for (i, &v) in WINANSI_HIGH.iter().enumerate() {
        if v == cp {
            return Some(0x80 + i as u8);
        }
    }
    None
}

pub fn winansi_encode(s: &str) -> Option<Vec<u8>> {
    s.chars().map(winansi_encode_char).collect()
}

/// Parse a ToUnicode CMap stream into code -> unicode string.
pub fn parse_tounicode(data: &[u8]) -> HashMap<u32, String> {
    let text = String::from_utf8_lossy(data);
    let mut map = HashMap::new();
    let tokens = tokenize_cmap(&text);
    let mut i = 0;
    while i < tokens.len() {
        match tokens[i].as_str() {
            "beginbfchar" => {
                i += 1;
                while i + 1 < tokens.len() && tokens[i] != "endbfchar" {
                    if let (Some(src), Some(dst)) =
                        (parse_hex_code(&tokens[i]), parse_hex_unicode(&tokens[i + 1]))
                    {
                        map.insert(src, dst);
                    }
                    i += 2;
                }
            }
            "beginbfrange" => {
                i += 1;
                while i + 2 < tokens.len() && tokens[i] != "endbfrange" {
                    let lo = parse_hex_code(&tokens[i]);
                    let hi = parse_hex_code(&tokens[i + 1]);
                    if tokens[i + 2] == "[" {
                        // Array form: <lo> <hi> [<d1> <d2> ...]
                        let mut j = i + 3;
                        let mut code = lo.unwrap_or(0);
                        while j < tokens.len() && tokens[j] != "]" {
                            if let Some(dst) = parse_hex_unicode(&tokens[j]) {
                                map.insert(code, dst);
                            }
                            code += 1;
                            j += 1;
                        }
                        i = j + 1;
                        continue;
                    }
                    let dst = parse_hex_unicode(&tokens[i + 2]);
                    if let (Some(lo), Some(hi), Some(dst)) = (lo, hi, dst) {
                        // Destination increments in its last code unit.
                        let base: Vec<char> = dst.chars().collect();
                        if let Some((&last, head)) = base.split_last() {
                            for code in lo..=hi.min(lo + 0xFFFF) {
                                let c = char::from_u32(last as u32 + (code - lo))
                                    .unwrap_or('\u{FFFD}');
                                let mut s: String = head.iter().collect();
                                s.push(c);
                                map.insert(code, s);
                            }
                        }
                    }
                    i += 3;
                }
            }
            _ => i += 1,
        }
    }
    map
}

fn tokenize_cmap(text: &str) -> Vec<String> {
    let mut out = Vec::new();
    let bytes = text.as_bytes();
    let mut i = 0;
    while i < bytes.len() {
        let c = bytes[i] as char;
        if c == '<' && i + 1 < bytes.len() && bytes[i + 1] != b'<' {
            let start = i;
            while i < bytes.len() && bytes[i] != b'>' {
                i += 1;
            }
            i = (i + 1).min(bytes.len());
            out.push(text[start..i].to_string());
        } else if c == '[' || c == ']' {
            out.push(c.to_string());
            i += 1;
        } else if c.is_whitespace() {
            i += 1;
        } else if c == '%' {
            while i < bytes.len() && bytes[i] != b'\n' {
                i += 1;
            }
        } else {
            let start = i;
            while i < bytes.len() && !(bytes[i] as char).is_whitespace()
                && bytes[i] != b'[' && bytes[i] != b']' && bytes[i] != b'<'
            {
                i += 1;
            }
            if start == i {
                i += 1;
            } else {
                out.push(text[start..i].to_string());
            }
        }
    }
    out
}

fn parse_hex_code(tok: &str) -> Option<u32> {
    let inner = tok.strip_prefix('<')?.strip_suffix('>')?;
    u32::from_str_radix(inner.trim(), 16).ok()
}

fn parse_hex_unicode(tok: &str) -> Option<String> {
    let inner = tok.strip_prefix('<')?.strip_suffix('>')?;
    let inner = inner.trim();
    if inner.is_empty() || inner.len() % 2 != 0 {
        return None;
    }
    let bytes: Option<Vec<u8>> = (0..inner.len())
        .step_by(2)
        .map(|i| u8::from_str_radix(&inner[i..i + 2], 16).ok())
        .collect();
    let bytes = bytes?;
    if bytes.len() % 2 == 0 && bytes.len() >= 2 {
        // UTF-16BE
        let units: Vec<u16> = bytes
            .chunks(2)
            .map(|c| ((c[0] as u16) << 8) | c[1] as u16)
            .collect();
        if let Ok(s) = String::from_utf16(&units) {
            return Some(s);
        }
    }
    Some(bytes.iter().map(|&b| b as char).collect())
}

/// Build a ToUnicode CMap stream body for glyph-id -> unicode mappings.
pub fn build_tounicode(pairs: &[(u16, char)]) -> Vec<u8> {
    let mut s = String::new();
    s.push_str("/CIDInit /ProcSet findresource begin\n12 dict begin\nbegincmap\n");
    s.push_str("/CIDSystemInfo << /Registry (Adobe) /Ordering (UCS) /Supplement 0 >> def\n");
    s.push_str("/CMapName /Adobe-Identity-UCS def\n/CMapType 2 def\n");
    s.push_str("1 begincodespacerange\n<0000> <FFFF>\nendcodespacerange\n");
    for chunk in pairs.chunks(100) {
        s.push_str(&format!("{} beginbfchar\n", chunk.len()));
        for (gid, ch) in chunk {
            let mut buf = [0u16; 2];
            let units = ch.encode_utf16(&mut buf);
            let hex: String = units.iter().map(|u| format!("{:04X}", u)).collect();
            s.push_str(&format!("<{:04X}> <{}>\n", gid, hex));
        }
        s.push_str("endbfchar\n");
    }
    s.push_str("endcmap\nCMapName currentdict /CMap defineresource pop\nend\nend\n");
    s.into_bytes()
}

/// Unicode for a glyph name from a Differences array (best effort).
pub fn glyph_name_unicode(name: &str) -> Option<char> {
    let base = name.split('.').next().unwrap_or(name);
    if base.len() == 1 {
        return base.chars().next();
    }
    if let Some(hex) = base.strip_prefix("uni") {
        if hex.len() == 4 {
            if let Ok(cp) = u32::from_str_radix(hex, 16) {
                return char::from_u32(cp);
            }
        }
    }
    if let Some(hex) = base.strip_prefix('u') {
        if (4..=6).contains(&hex.len()) {
            if let Ok(cp) = u32::from_str_radix(hex, 16) {
                return char::from_u32(cp);
            }
        }
    }
    let cp = match base {
        "space" => 0x20, "exclam" => 0x21, "quotedbl" => 0x22, "numbersign" => 0x23,
        "dollar" => 0x24, "percent" => 0x25, "ampersand" => 0x26, "quotesingle" => 0x27,
        "parenleft" => 0x28, "parenright" => 0x29, "asterisk" => 0x2A, "plus" => 0x2B,
        "comma" => 0x2C, "hyphen" | "minus" => 0x2D, "period" => 0x2E, "slash" => 0x2F,
        "zero" => 0x30, "one" => 0x31, "two" => 0x32, "three" => 0x33, "four" => 0x34,
        "five" => 0x35, "six" => 0x36, "seven" => 0x37, "eight" => 0x38, "nine" => 0x39,
        "colon" => 0x3A, "semicolon" => 0x3B, "less" => 0x3C, "equal" => 0x3D,
        "greater" => 0x3E, "question" => 0x3F, "at" => 0x40,
        "bracketleft" => 0x5B, "backslash" => 0x5C, "bracketright" => 0x5D,
        "asciicircum" => 0x5E, "underscore" => 0x5F, "grave" => 0x60,
        "braceleft" => 0x7B, "bar" => 0x7C, "braceright" => 0x7D, "asciitilde" => 0x7E,
        "bullet" => 0x2022, "endash" => 0x2013, "emdash" => 0x2014,
        "quoteleft" => 0x2018, "quoteright" => 0x2019,
        "quotedblleft" => 0x201C, "quotedblright" => 0x201D,
        "ellipsis" => 0x2026, "Euro" => 0x20AC, "sterling" => 0xA3, "yen" => 0xA5,
        "copyright" => 0xA9, "registered" => 0xAE, "trademark" => 0x2122,
        "degree" => 0xB0, "plusminus" => 0xB1, "multiply" => 0xD7, "divide" => 0xF7,
        "fi" => 0xFB01, "fl" => 0xFB02,
        _ => return None,
    };
    char::from_u32(cp)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn winansi_roundtrip() {
        for c in "Hello, World! 123 — “quote” €".chars() {
            let b = winansi_encode_char(c).expect("encodable");
            assert_eq!(winansi_decode_byte(b), Some(c));
        }
        assert!(winansi_encode_char('অ').is_none());
    }

    #[test]
    fn tounicode_parse_and_build() {
        let cmap = b"1 begincodespacerange <0000> <FFFF> endcodespacerange \
            2 beginbfchar <0001> <0041> <0002> <09AE> endbfchar \
            1 beginbfrange <0010> <0012> <0061> endbfrange";
        let m = parse_tounicode(cmap);
        assert_eq!(m.get(&1).map(|s| s.as_str()), Some("A"));
        assert_eq!(m.get(&2).map(|s| s.as_str()), Some("ম"));
        assert_eq!(m.get(&0x11).map(|s| s.as_str()), Some("b"));

        let built = build_tounicode(&[(5, 'Z'), (9, 'ন')]);
        let m2 = parse_tounicode(&built);
        assert_eq!(m2.get(&5).map(|s| s.as_str()), Some("Z"));
        assert_eq!(m2.get(&9).map(|s| s.as_str()), Some("ন"));
    }
}
