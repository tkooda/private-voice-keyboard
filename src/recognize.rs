use std::sync::Mutex;

use jni::objects::{JClass, JObject};
use jni::JNIEnv;
use std::sync::LazyLock;

use crate::voice_session::{self, VoiceSessionState};

static RECOG_STATE: LazyLock<Mutex<Option<VoiceSessionState>>> = LazyLock::new(|| Mutex::new(None));

#[no_mangle]
pub unsafe extern "system" fn Java_com_ionecho_privatevoicekeyboard_RecognizeActivity_initNative(
    env: JNIEnv,
    _class: JClass,
    activity: JObject,
) {
    *RECOG_STATE.lock().unwrap_or_else(|poisoned| poisoned.into_inner()) = voice_session::init_session(env, activity);
}

/// Only clears the session if it belongs to `activity`: a finishing popup
/// is often destroyed after the next one was already created, and must not
/// tear down the new popup's recording.
#[no_mangle]
pub unsafe extern "system" fn Java_com_ionecho_privatevoicekeyboard_RecognizeActivity_cleanupNative(
    env: JNIEnv,
    _class: JClass,
    activity: JObject,
) {
    let mut guard = RECOG_STATE.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
    if guard
        .as_ref()
        .is_some_and(|s| env.is_same_object(&s.target_ref, &activity).unwrap_or(false))
    {
        *guard = None;
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_ionecho_privatevoicekeyboard_RecognizeActivity_startRecording(
    env: JNIEnv,
    _class: JClass,
    auto_stop_ms: jni::sys::jint,
    pause_cuts: jni::sys::jboolean,
) {
    let mut guard = RECOG_STATE.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
    if let Some(state) = guard.as_mut() {
        let auto_stop_ms = auto_stop_ms.max(0) as u64;
        voice_session::start_recording(env, state, auto_stop_ms, true, pause_cuts != 0);
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_ionecho_privatevoicekeyboard_RecognizeActivity_stopRecording(
    env: JNIEnv,
    _class: JClass,
) {
    let mut guard = RECOG_STATE.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
    if let Some(state) = guard.as_mut() {
        voice_session::stop_recording(env, state);
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_ionecho_privatevoicekeyboard_RecognizeActivity_cancelRecording(
    env: JNIEnv,
    _class: JClass,
) {
    let mut guard = RECOG_STATE.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
    if let Some(state) = guard.as_mut() {
        crate::voice_session::cancel_recording(env, state);
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_ionecho_privatevoicekeyboard_RecognizeActivity_cutSegment(
    _env: JNIEnv,
    _class: JClass,
) -> jni::sys::jboolean {
    let mut guard = RECOG_STATE.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
    let cut = guard.as_mut().is_some_and(voice_session::cut_segment);
    cut as jni::sys::jboolean
}
