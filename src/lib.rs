pub mod assets;
pub mod audio;
pub mod endpoint;
pub mod engine;
pub mod ime;
pub mod main_activity;
pub mod model_test;
pub mod models;
pub mod recog_service;
pub mod recognize;
pub mod script;
pub mod speed;
pub mod voice_session;

/// Calls back a Java method by name and clears any exception it leaves
/// pending (a missing method, or one the callback threw). On a native thread,
/// a pending exception kills the app when the thread detaches.
pub(crate) fn call_back(
    env: &mut jni::JNIEnv,
    obj: &jni::objects::JObject,
    name: &str,
    sig: &str,
    args: &[jni::objects::JValue],
) {
    if let Err(e) = env.call_method(obj, name, sig, args) {
        log::error!("{} failed: {}", name, e);
        let _ = env.exception_clear();
    }
}
