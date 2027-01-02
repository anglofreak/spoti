use crate::{config::*, wire::pb};

type Ranges = &'static [(char, char)];
fn within(ranges: Ranges, c: char) -> bool {
    ranges.iter().any(|(from, to)| (*from..=*to).contains(&c))
}
/// Control characters, direction marks and characters without a shape of their own.
const HIDDEN: Ranges = &[
    ('\0', '\u{1f}'),
    ('\u{7f}', '\u{9f}'),
    ('\u{ad}', '\u{ad}'),
    ('\u{34f}', '\u{34f}'),
    ('\u{61c}', '\u{61c}'),
    ('\u{115f}', '\u{1160}'),
    ('\u{17b4}', '\u{17b5}'),
    ('\u{180b}', '\u{180f}'),
    ('\u{200b}', '\u{200b}'),
    ('\u{200e}', '\u{200f}'),
    ('\u{202a}', '\u{202e}'),
    ('\u{2060}', '\u{206f}'),
    ('\u{2800}', '\u{2800}'),
    ('\u{3164}', '\u{3164}'),
    ('\u{fdd0}', '\u{fdef}'),
    ('\u{fe00}', '\u{fe0e}'),
    ('\u{feff}', '\u{feff}'),
    ('\u{ffa0}', '\u{ffa0}'),
    ('\u{fff0}', '\u{fffc}'),
    ('\u{1bca0}', '\u{1bca3}'),
    ('\u{1d173}', '\u{1d17a}'),
    ('\u{e0000}', '\u{e0fff}'),
];
/// Marks that are drawn above or below the letter before them.
const MARKS: Ranges = &[
    ('\u{300}', '\u{36f}'),
    ('\u{483}', '\u{489}'),
    ('\u{591}', '\u{5bd}'),
    ('\u{5bf}', '\u{5bf}'),
    ('\u{5c1}', '\u{5c2}'),
    ('\u{5c4}', '\u{5c5}'),
    ('\u{5c7}', '\u{5c7}'),
    ('\u{610}', '\u{61a}'),
    ('\u{64b}', '\u{65f}'),
    ('\u{670}', '\u{670}'),
    ('\u{6d6}', '\u{6dc}'),
    ('\u{6df}', '\u{6e4}'),
    ('\u{6e7}', '\u{6e8}'),
    ('\u{6ea}', '\u{6ed}'),
    ('\u{e31}', '\u{e31}'),
    ('\u{e34}', '\u{e3a}'),
    ('\u{e47}', '\u{e4e}'),
    ('\u{eb1}', '\u{eb1}'),
    ('\u{eb4}', '\u{ebc}'),
    ('\u{ec8}', '\u{ece}'),
    ('\u{1ab0}', '\u{1aff}'),
    ('\u{1dc0}', '\u{1dff}'),
    ('\u{20d0}', '\u{20ff}'),
    ('\u{302a}', '\u{302f}'),
    ('\u{3099}', '\u{309a}'),
    ('\u{fe20}', '\u{fe2f}'),
];
/// More marks on one letter would reach into the lines above and below.
const MAX_MARKS: usize = 3;

fn is_hidden(c: char) -> bool {
    within(HIDDEN, c) || u32::from(c) & 0xfffe == 0xfffe
}
/// Characters that join or separate their neighbours. Some scripts and emoji need them.
fn is_joiner(c: char) -> bool {
    matches!(c, '\u{200c}' | '\u{200d}')
}
/// In the older spelling of Malayalam, which many keyboards write, this pair makes one letter that
/// often ends a name.
fn is_final_letter(before: char, c: char) -> bool {
    (before, c) == ('\u{d4d}', '\u{200d}')
}

/// Makes a text safe to show in one line: no control, direction or invisible characters, single
/// spaces, few marks on a letter, cut at a character. PROTOCOL.md describes the rules, and
/// simulator/rules.mjs is the same in JavaScript.
fn clean(input: &str, max_bytes: usize, max_chars: usize) -> String {
    let mut out = String::with_capacity(input.len().min(max_bytes));
    let mut last = ' ';
    let mut chars = 0;
    let mut marks = 0;
    let mut joiner = None;
    for c in input.chars() {
        // One more than allowed is enough to know where to cut.
        if out.len() > max_bytes || chars > max_chars {
            break;
        }
        let c = if c.is_whitespace() { ' ' } else { c };
        if c == ' ' {
            joiner = None;
            marks = 0;
            if last == ' ' {
                continue;
            }
        } else if is_joiner(c) && !(joiner.is_none() && is_final_letter(last, c)) {
            if last >= '\u{600}' && !is_joiner(last) && joiner.is_none() {
                joiner = Some(c);
            }
            continue;
        } else if c == '\u{fe0f}' {
            // Asks for the coloured form of the symbol before it.
            if last < '\u{2000}' || is_joiner(last) || last == c || joiner.is_some() {
                continue;
            }
        } else if !c.is_ascii_graphic() && is_hidden(c) {
            continue;
        } else {
            marks = if within(MARKS, c) { marks + 1 } else { 0 };
            if marks > MAX_MARKS {
                continue;
            }
            if let Some(joiner) = joiner.take().filter(|_| c >= '\u{600}') {
                out.push(joiner);
                chars += 1;
            }
        }
        out.push(c);
        chars += 1;
        last = c;
    }
    let end = out
        .char_indices()
        .nth(max_chars)
        .map_or(out.len(), |(at, _)| at);
    let end = out.floor_char_boundary(end.min(max_bytes));
    // The cut can expose a space or a joiner, and a stored value must survive being cleaned again.
    out.truncate(end);
    while let Some(c) = out.pop() {
        let before = out.chars().next_back().unwrap_or(' ');
        if c != ' ' && (!is_joiner(c) || is_final_letter(before, c)) {
            out.push(c);
            break;
        }
    }
    out
}
pub fn sanitize_string(input: &str, max_bytes: usize) -> String {
    clean(input, max_bytes, usize::MAX)
}
pub fn clean_name(name: &str) -> String {
    clean(name, MAX_USERNAME_LENGTH, MAX_USERNAME_CHARS)
}

pub fn valid_track_id(id: &str) -> bool {
    !id.is_empty()
        && id.len() <= MAX_TRACK_ID_LENGTH
        && !id
            .chars()
            .any(|c| !c.is_ascii_graphic() && (is_hidden(c) || is_joiner(c)))
}

/// Only pictures of Spotify's picture server. With any other address, a host could learn the
/// internet addresses of the guests, whose apps load it.
pub(crate) fn allowed_picture(address: String) -> String {
    let allowed = address
        .strip_prefix("https://i.scdn.co/image/")
        .is_some_and(|id| {
            (32..=64).contains(&id.len())
                && id.bytes().all(|b| matches!(b, b'0'..=b'9' | b'a'..=b'f'))
        });
    if allowed { address } else { String::new() }
}
/// The kind of a sound file, such as `audio/mp4`.
pub(crate) fn valid_mime(mime: &str) -> bool {
    mime.len() <= 64
        && mime.strip_prefix("audio/").is_some_and(|kind| {
            !kind.is_empty()
                && kind
                    .bytes()
                    .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'.' | b'-' | b'+'))
        })
}
fn valid_isrc(isrc: String) -> String {
    let valid = isrc.len() == 12
        && isrc
            .bytes()
            .all(|b| b.is_ascii_uppercase() || b.is_ascii_digit());
    if valid { isrc } else { String::new() }
}
fn valid_user_id(id: String) -> String {
    let valid = id.len() <= MAX_USER_ID_LENGTH
        && id
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'_' | b'-'));
    if valid { id } else { String::new() }
}

/// Bounds every field, or returns `None` when the track has no usable ID.
pub fn sanitize_track(track: pb::TrackInfo) -> Option<pb::TrackInfo> {
    if !valid_track_id(&track.id) {
        return None;
    }
    let mut title = sanitize_string(&track.title, MAX_TRACK_TITLE_LENGTH);
    if title.is_empty() {
        title = sanitize_string(&track.id, MAX_TRACK_TITLE_LENGTH);
    }
    Some(pb::TrackInfo {
        title,
        artist: sanitize_string(&track.artist, MAX_TRACK_ARTIST_LENGTH),
        album: sanitize_string(&track.album, MAX_TRACK_ARTIST_LENGTH),
        duration: track.duration.clamp(0, MAX_TRACK_DURATION),
        thumbnail: allowed_picture(track.thumbnail),
        suggested_by: clean_name(&track.suggested_by),
        isrc: valid_isrc(track.isrc),
        explicit: if matches!(track.explicit, 1 | 2) {
            track.explicit
        } else {
            0
        },
        added_by: valid_user_id(track.added_by),
        id: track.id,
    })
}

/// Advances a reported position by the time it spent in transit.
pub fn compensate_action_transit(
    position: i64,
    captured_at_server_time: i64,
    now_ms: i64,
    rtt_ms: i64,
) -> i64 {
    let elapsed = if captured_at_server_time > 0 {
        now_ms.saturating_sub(captured_at_server_time)
    } else {
        rtt_ms / 2
    };
    if (1..=MAX_ACTION_TRANSIT_COMPENSATION.as_millis() as i64).contains(&elapsed) {
        position.saturating_add(elapsed)
    } else {
        position
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sanitizer_drops_controls_and_respects_byte_limits() {
        for (input, budget, expected) in [
            ("  hello\0\u{1} world  ", 50, "hello world"),
            ("hello\tworld\n\nnext\r", 50, "hello world next"),
            ("ééé", 5, "éé"),
            ("😀x", 3, ""),
            ("\u{85}\u{a0}hello\u{3000}", 50, "hello"),
            ("hello  world", 6, "hello"),
            ("x", 0, ""),
        ] {
            let cleaned = sanitize_string(input, budget);
            assert_eq!(cleaned, expected);
            assert_eq!(sanitize_string(&cleaned, budget), cleaned);
        }
    }

    /// Real names of people, as keyboards write them, in many scripts.
    #[test]
    fn nobodys_name_is_damaged() {
        for name in [
            "Jürgen Groß",
            "Siobhán O'Brien-Ní Dhomhnaill",
            "Đặng Thị Hồng Nhung",
            "Nguye\u{302}\u{303}n",
            "Þórður Ægisson",
            "Łukasz Żółć",
            "İpek Işık",
            "Οδυσσέας Ελύτης",
            "Наталія Ґеґечкорі",
            "გიორგი",
            "Հովհաննես",
            "יִצְחָק",
            "עבד אל-רחמן",
            "مُحَمَّد",
            "عبد الرحمن",
            "علی\u{200c}رضا",
            "گل\u{200c}آقا",
            "प्रियंका श्रीवास्तव",
            "राजेन्द्र\u{200c}सिंह",
            "শ্রেয়া ঘোষ",
            "ਗੁਰਪ੍ਰੀਤ",
            "தமிழ்ச்செல்வன்",
            "శ్రీనివాస్",
            "ಕೃಷ್ಣ",
            "രാജൻ",
            "രാജന്\u{200d}",
            "രാജന്\u{200d}, അനില്\u{200d}",
            "ශ්\u{200d}රී ලාල්",
            "กิ่งแก้ว ณ เชียงใหม่",
            "ນ້ຳຝົນ",
            "မြင့်မြင့်ခိုင်",
            "សុខា",
            "བསྟན་འཛིན",
            "김민준",
            "\u{1100}\u{1175}\u{11b7}",
            "山田 太郎",
            "𠮷田さん",
            "か\u{3099}く",
            "王小明",
            "አበበ",
            "J.R.R. (Tim) 3rd",
            "👍🏽 Mia",
            "👩🏽\u{200d}🚀",
            "👨\u{200d}👩\u{200d}👧\u{200d}👦",
            "🏳\u{fe0f}\u{200d}🌈",
            "❤\u{fe0f}\u{200d}🔥",
            "🇺🇦🇩🇪",
            "¯\\_(ツ)_/¯",
        ] {
            assert_eq!(clean_name(name), name, "{name:?}");
        }
        // The other places of this character stay as they were.
        for (name, expected) in [
            ("\u{d4d}\u{200d}\u{200d}\u{200c}", "\u{d4d}\u{200d}"),
            ("\u{d4d}\u{200c}\u{200d}", "\u{d4d}"),
            ("ന\u{200d}", "ന"),
            ("Anna\u{200d}", "Anna"),
        ] {
            assert_eq!(clean_name(name), expected, "{name:?}");
        }
    }

    #[test]
    fn cleaning_twice_changes_nothing() {
        // Characters that decide about their neighbours, in every order.
        let pieces = [
            "a", " ", "\u{200d}", "\u{200c}", "\u{fe0f}", "\u{301}", "\u{e47}", "ก", "😀",
            "\u{202e}", "\n", "\u{d4d}",
        ];
        let mut seed = 7_u32;
        for _ in 0..20_000 {
            let text = (0..10)
                .map(|_| {
                    seed = seed.wrapping_mul(1_664_525).wrapping_add(1_013_904_223);
                    pieces[(seed >> 16) as usize % pieces.len()]
                })
                .collect::<String>();
            for (bytes, chars) in [(200, 30), (9, 30), (200, 4)] {
                let once = clean(&text, bytes, chars);
                assert!(once.len() <= bytes && once.chars().count() <= chars);
                assert_eq!(clean(&once, bytes, chars), once, "{text:?}");
            }
        }
    }

    #[test]
    fn track_fields_are_bounded_and_ids_stay_opaque() {
        for id in ["", "a\0b", "a\nb", "a\u{7f}b", &"x".repeat(201)] {
            assert!(!valid_track_id(id));
        }
        assert!(valid_track_id(" x "));
        assert!(valid_track_id(&"é".repeat(100)));
        let track = |duration| pb::TrackInfo {
            id: " x ".into(),
            title: " \0 ".into(),
            artist: "é".repeat(150),
            album: "a".repeat(250),
            thumbnail: "x".repeat(3000),
            suggested_by: "s".repeat(60),
            duration,
            ..Default::default()
        };
        let clean = sanitize_track(track(-1)).unwrap();
        assert_eq!((clean.id.as_str(), clean.title.as_str()), (" x ", "x"));
        assert_eq!(clean.duration, 0);
        assert_eq!(
            [
                &clean.artist,
                &clean.album,
                &clean.thumbnail,
                &clean.suggested_by
            ]
            .map(String::len),
            [200, 200, 0, 30]
        );
        let clean = sanitize_track(track(i64::MAX)).unwrap();
        assert_eq!(clean.duration, MAX_TRACK_DURATION);
    }

    #[test]
    fn transit_compensation_ignores_implausible_delays() {
        for (capture, now, rtt, expected) in [
            (0, 100, 101, 1050),
            (100, 30100, 2, 31000),
            (100, 30101, 100, 1000),
            (200, 100, 100, 1000),
            (0, 100, -1, 1000),
            (0, 100, 60000, 31000),
        ] {
            assert_eq!(compensate_action_transit(1000, capture, now, rtt), expected);
        }
        assert_eq!(
            compensate_action_transit(i64::MAX - 1, 0, 100, 100),
            i64::MAX
        );
    }
}
