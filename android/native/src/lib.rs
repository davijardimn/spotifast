#[path = "../../../src/lyrics/text.rs"]
pub mod lyrics;

use jni::{
    JNIEnv,
    objects::{JClass, JString},
    sys::jstring,
};

#[unsafe(no_mangle)]
pub extern "system" fn Java_me_paolino_spotifast_PlayerActivity_parseLyrics(
    mut env: JNIEnv,
    _: JClass,
    input: JString,
) -> jstring {
    let result = (|| {
        let input: String = env.get_string(&input)?.into();
        let json = serde_json::to_string(&lyrics::from_text(&input)).expect("serializable lyrics");
        env.new_string(json)
    })();
    result.map_or(std::ptr::null_mut(), |s| s.into_raw())
}

#[cfg(test)]
mod tests {
    use super::lyrics::from_text;

    #[test]
    fn follows_repeated_and_unsorted_lines() {
        let lyrics = from_text("[00:12.5][00:01]Refrão\n[00:04]Verso").unwrap();
        assert_eq!(lyrics.active_line(0), None);
        assert_eq!(lyrics.active_line(4000), Some(1));
        assert_eq!(lyrics.lines[2].text, "Refrão");
    }

    #[test]
    fn oversized_stamp_does_not_wrap() {
        assert!(!from_text("[4294967295:59]line").unwrap().synced);
    }
}

#[cfg(target_os = "android")]
mod stream;

#[path = "../../../src/link.rs"]
pub mod link;

#[unsafe(no_mangle)]
pub extern "system" fn Java_me_paolino_spotifast_PlayerActivity_canonicalLink(
    mut env: JNIEnv,
    _: JClass,
    input: JString,
) -> jstring {
    let result = env
        .get_string(&input)
        .ok()
        .and_then(|s| link::parse(&String::from(s)));
    result
        .and_then(|uri| env.new_string(uri).ok())
        .map_or(std::ptr::null_mut(), |s| s.into_raw())
}

#[cfg(target_os = "android")]
#[path = "../../../src/eq.rs"]
pub mod eq;
#[path = "../../../src/limiter.rs"]
pub mod limiter;
