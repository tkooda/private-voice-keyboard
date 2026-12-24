//! Drops the letters of the final text that are in a writing system the
//! Spoken language setting does not use. Some multilingual models (SenseVoice,
//! Whisper) write Chinese for silence or noise even with a language hint.
//! Latin letters, digits, punctuation and scripts not listed here are kept.

#[derive(Clone, Copy, PartialEq)]
enum Script {
    Latin,
    Greek,
    Cyrillic,
    Hebrew,
    Arabic,
    Devanagari,
    Thai,
    Hangul,
    Kana,
    /// Han ideographs, and the CJK punctuation and full-width forms.
    Han,
    /// Digits, punctuation, spaces and scripts not listed: never dropped.
    Other,
}

fn script(c: char) -> Script {
    match c as u32 {
        0x41..=0x5A | 0x61..=0x7A | 0xC0..=0x24F | 0x1E00..=0x1EFF => Script::Latin,
        0x370..=0x3FF | 0x1F00..=0x1FFF => Script::Greek,
        0x400..=0x52F => Script::Cyrillic,
        0x590..=0x5FF => Script::Hebrew,
        0x600..=0x6FF | 0x750..=0x77F | 0xFB50..=0xFDFF | 0xFE70..=0xFEFF => Script::Arabic,
        0x900..=0x97F => Script::Devanagari,
        0xE00..=0xE7F => Script::Thai,
        0x1100..=0x11FF | 0x3130..=0x318F | 0xAC00..=0xD7AF => Script::Hangul,
        0x3040..=0x30FF | 0x31F0..=0x31FF | 0xFF66..=0xFF9F => Script::Kana,
        0x2E80..=0x2FDF
        | 0x3000..=0x303F
        | 0x3400..=0x4DBF
        | 0x4E00..=0x9FFF
        | 0xF900..=0xFAFF
        | 0xFF00..=0xFF65
        | 0x20000..=0x3FFFF => Script::Han,
        _ => Script::Other,
    }
}

/// The scripts of a language besides Latin; None for a language not listed.
fn scripts(language: &str) -> Option<&'static [Script]> {
    use Script::*;
    Some(match language {
        "af" | "az" | "bs" | "ca" | "cs" | "cy" | "da" | "de" | "en" | "eo" | "es" | "et"
        | "eu" | "fi" | "fil" | "fr" | "ga" | "gl" | "hr" | "ht" | "hu" | "id" | "is" | "it"
        | "jw" | "jv" | "la" | "lb" | "lt" | "lv" | "mi" | "ms" | "mt" | "nb" | "nl" | "nn"
        | "no" | "oc" | "pl" | "pt" | "ro" | "sk" | "sl" | "sq" | "sv" | "sw" | "tl" | "tr"
        | "uz" | "vi" | "yo" | "zu" => &[],
        "be" | "bg" | "kk" | "ky" | "mk" | "mn" | "ru" | "sr" | "tg" | "tt" | "uk" => &[Cyrillic],
        "el" => &[Greek],
        "he" | "yi" => &[Hebrew],
        "ar" | "fa" | "ps" | "sd" | "ur" => &[Arabic],
        "hi" | "mr" | "ne" | "sa" => &[Devanagari],
        "th" => &[Thai],
        "zh" | "yue" => &[Han],
        "ja" => &[Han, Kana],
        "ko" => &[Hangul, Han],
        _ => return None,
    })
}

/// `text` without the letters of a script that `language` (a setting value
/// such as "en-US"; None, "" or "auto" = Auto) does not use, with the spaces
/// left by them collapsed. Empty when no letter or digit remains. Unchanged
/// for Auto, a language not listed, or a text with nothing to drop.
pub fn filter(text: &str, language: Option<&str>) -> String {
    let primary = language
        .unwrap_or("")
        .trim()
        .split(['-', '_'])
        .next()
        .unwrap_or("")
        .to_ascii_lowercase();
    let Some(own) = scripts(&primary) else {
        return text.to_string();
    };
    let keep =
        |c: char| matches!(script(c), Script::Latin | Script::Other) || own.contains(&script(c));
    if text.chars().all(keep) {
        return text.to_string();
    }
    let kept: String = text.chars().filter(|&c| keep(c)).collect();
    if !kept.chars().any(char::is_alphanumeric) {
        return String::new();
    }
    kept.split_whitespace().collect::<Vec<_>>().join(" ")
}

/// Why no text is left of the model text `raw` once [`filter`] made
/// `filtered` of it; None while text is left.
pub fn no_text(raw: &str, filtered: &str) -> Option<crate::engine::NoText> {
    if !filtered.trim().is_empty() {
        None
    } else if raw.trim().is_empty() {
        Some(crate::engine::NoText::Model)
    } else {
        Some(crate::engine::NoText::Filtered)
    }
}

#[cfg(test)]
mod tests {
    use super::{filter, no_text};
    use crate::engine::NoText;

    #[test]
    fn no_text_names_who_left_no_text() {
        assert_eq!(no_text("Hello", "Hello"), None);
        assert_eq!(no_text("", ""), Some(NoText::Model));
        assert_eq!(no_text(" \n", ""), Some(NoText::Model));
        assert_eq!(no_text("\u{6211}", ""), Some(NoText::Filtered));
    }

    const NIHAO: &str = "\u{4f60}\u{597d}";
    const SHIJIE: &str = "\u{4e16}\u{754c}";
    const KANA: &str = "\u{3053}\u{3093}\u{306b}\u{3061}\u{306f}";
    const HANGUL: &str = "\u{c548}\u{b155}";
    const PRIVET: &str = "\u{41f}\u{440}\u{438}\u{432}\u{435}\u{442}";
    const GREEK: &str = "\u{393}\u{3b5}\u{3b9}\u{3ac}";

    #[test]
    fn auto_and_unlisted_languages_keep_everything() {
        let text = format!("{NIHAO} hello");
        assert_eq!(filter(&text, None), text);
        assert_eq!(filter(&text, Some("")), text);
        assert_eq!(filter(&text, Some("auto")), text);
        assert_eq!(filter(&text, Some("xx")), text);
    }

    #[test]
    fn latin_languages_drop_other_scripts() {
        assert_eq!(filter("\u{6211}\u{3002}", Some("en")), "");
        assert_eq!(filter("\u{55ef}", Some("de-DE")), "");
        assert_eq!(
            filter(&format!("Hello {NIHAO} world."), Some("en-US")),
            "Hello world."
        );
        assert_eq!(filter(&format!("{KANA} {HANGUL}"), Some("fr")), "");
        assert_eq!(filter(PRIVET, Some("en")), "");
        let german = "Gr\u{fc}\u{df}e, 1 Stra\u{df}e!";
        assert_eq!(filter(german, Some("de")), german);
        let spanish = "\u{bf}Qu\u{e9} tal?";
        assert_eq!(filter(spanish, Some("es_ES")), spanish);
        // Text with nothing to drop keeps its spacing.
        assert_eq!(filter("a  b\nc", Some("en")), "a  b\nc");
    }

    #[test]
    fn other_languages_keep_their_own_script_and_latin() {
        assert_eq!(
            filter(&format!("{PRIVET}, 1 {NIHAO}"), Some("ru")),
            format!("{PRIVET}, 1")
        );
        assert_eq!(
            filter(&format!("{PRIVET} OK"), Some("ru")),
            format!("{PRIVET} OK")
        );
        let chinese = format!("{NIHAO}\u{ff0c}{SHIJIE}\u{3002}");
        assert_eq!(filter(&chinese, Some("zh")), chinese);
        let japanese = format!("{KANA}{SHIJIE}");
        assert_eq!(filter(&japanese, Some("ja")), japanese);
        assert_eq!(
            filter(&format!("{HANGUL} {SHIJIE} {PRIVET}"), Some("ko")),
            format!("{HANGUL} {SHIJIE}")
        );
        assert_eq!(filter(&format!("{GREEK} {NIHAO}"), Some("el")), GREEK);
    }
}
