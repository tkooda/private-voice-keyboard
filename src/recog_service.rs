//! Native backend for `VoiceRecognitionService`, the `android.speech.RecognitionService`
//! implementation that lets *other* keyboards/apps (SwiftKey, Gboard, ...) use this app
//! as their offline speech-to-text provider via the system `SpeechRecognizer` API.
//!
//! Unlike the IME / `RecognizeActivity` surfaces (which have their own UI and a manual
//! "tap to stop" control via `voice_session`), a `RecognitionService` has no UI of its
//! own: the calling keyboard expects *us* to decide when the user has finished speaking.
//! So this module adds trailing-silence endpointing on top of the same `engine` model,
//! and finalises automatically (it also honours an explicit `stopListening`/`cancel`).

use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use cpal::traits::{DeviceTrait, HostTrait, StreamTrait};
use jni::objects::{GlobalRef, JClass, JObject};
use jni::JNIEnv;
use std::sync::LazyLock;

use crate::endpoint::{self, Endpointer};
use crate::engine;
use crate::voice_session::{SendStream, MIN_SEGMENT_SAMPLES};

// --- Endpointing tuning ------------------------------------------------------
// Speech detection itself lives in `endpoint`. Finalisation always transcribes
// whatever was captured, so endpointing only affects the auto-stop *timing*,
// never whether text is returned.
//
/// Trailing silence after speech that triggers auto-finalisation.
const SILENCE_MS: u64 = 1500;
/// If no speech is ever detected, finalise after this long anyway.
const NO_SPEECH_TIMEOUT_MS: u64 = 7000;
/// Hard cap on a single utterance (the engine internally chunks long audio).
const MAX_SESSION_MS: u64 = 60000;
/// Throttle interval for `rmsChanged` UI callbacks.
const LEVEL_UPDATE_MS: u64 = 50;

// Mirror of android.speech.SpeechRecognizer error codes we report.
const ERROR_AUDIO: i32 = 3;
const ERROR_SERVER: i32 = 4;
const ERROR_NO_MATCH: i32 = 7;

/// State shared between the audio callback, the endpoint-monitor thread and the
/// finaliser. Deliberately does NOT hold the cpal stream, to avoid an Arc cycle
/// (the stream's callback holds an `Arc<Endpoint>`).
struct Endpoint {
    audio_buffer: Mutex<Vec<f32>>,
    endpointer: Mutex<Endpointer>,
    last_level_sent: Mutex<Instant>,
    finalized: AtomicBool,
    cancelled: AtomicBool,
    started_at: Instant,
    jvm: Arc<jni::JavaVM>,
    target: GlobalRef,
    /// "Transcribe while listening" with a batch model: cut at each pause.
    pause_cuts: bool,
    /// Worker of the pieces cut at pauses, once one was cut. Also guards
    /// `audio_buffer` against a cut and the finaliser taking it at once.
    pieces: Mutex<Option<std::sync::mpsc::Sender<Piece>>>,
}

/// Input to the piece worker: a piece cut at a pause, or the rest of the
/// recording once it ended.
enum Piece {
    Cut(Vec<f32>),
    Rest(Vec<f32>),
}

struct Session {
    shared: Arc<Endpoint>,
    stream: Arc<Mutex<Option<SendStream>>>,
}

static SESSION: LazyLock<Mutex<Option<Session>>> = LazyLock::new(|| Mutex::new(None));

/// The service, from `initNative` until `destroyNative`. The engine loads
/// through it: the load needs a Context, and a session is not one.
static SERVICE: LazyLock<Mutex<Option<GlobalRef>>> = LazyLock::new(|| Mutex::new(None));

// --- JNI callbacks into VoiceRecognitionService -------------------------------

fn call_void(env: &mut JNIEnv, obj: &JObject, method: &str) {
    crate::call_back(env, obj, method, "()V", &[]);
}

fn call_rms(env: &mut JNIEnv, obj: &JObject, rms_db: f32) {
    crate::call_back(env, obj, "onRmsChanged", "(F)V", &[rms_db.into()]);
}

fn call_error(env: &mut JNIEnv, obj: &JObject, code: i32) {
    crate::call_back(env, obj, "onError", "(I)V", &[code.into()]);
}

/// Why the session gave no text, for the status line or toast (`onNoText(int)`).
fn call_no_text(env: &mut JNIEnv, obj: &JObject, why: engine::NoText) {
    crate::call_back(env, obj, "onNoText", "(I)V", &[(why as i32).into()]);
}

/// The text of a piece cut at a pause (`onSegmentTranscribed(String)`).
fn call_piece(env: &mut JNIEnv, obj: &JObject, text: &str) {
    if let Ok(jtxt) = env.new_string(text) {
        crate::call_back(
            env,
            obj,
            "onSegmentTranscribed",
            "(Ljava/lang/String;)V",
            &[(&jtxt).into()],
        );
    }
}

fn call_results(env: &mut JNIEnv, obj: &JObject, text: &str) {
    if let Ok(jtxt) = env.new_string(text) {
        crate::call_back(
            env,
            obj,
            "onResults",
            "(Ljava/lang/String;)V",
            &[(&jtxt).into()],
        );
    }
}

// --- JNI entry points ---------------------------------------------------------

/// Called from `onCreate`. Warms up the model in the background so the first
/// recognition after a cold bind is as fast as possible.
#[no_mangle]
pub unsafe extern "system" fn Java_com_ionecho_privatevoicekeyboard_VoiceRecognitionService_initNative(
    env: JNIEnv,
    _class: JClass,
    service: JObject,
) {
    android_logger::init_once(
        android_logger::Config::default().with_max_level(log::LevelFilter::Info),
    );

    let jvm = match env.get_java_vm() {
        Ok(vm) => Arc::new(vm),
        Err(_) => return,
    };
    let target_ref = match env.new_global_ref(&service) {
        Ok(r) => r,
        Err(_) => return,
    };
    *SERVICE
        .lock()
        .unwrap_or_else(|poisoned| poisoned.into_inner()) = Some(target_ref.clone());

    std::thread::spawn(move || {
        let _ = engine::ensure_loaded_from_thread(&jvm, &target_ref);
    });
}

/// Called from `onStartListening`. Begins microphone capture and arms the
/// silence-based endpoint monitor. With `pause_cuts` and a batch model, each
/// pause cuts a piece that is transcribed while the user speaks on; its text
/// comes via `onSegmentTranscribed(String)`, and `onResults` gets the rest.
#[no_mangle]
pub unsafe extern "system" fn Java_com_ionecho_privatevoicekeyboard_VoiceRecognitionService_startListening(
    mut env: JNIEnv,
    _class: JClass,
    service: JObject,
    pause_cuts: jni::sys::jboolean,
) {
    let jvm = match env.get_java_vm() {
        Ok(vm) => Arc::new(vm),
        Err(_) => return,
    };
    let target = match env.new_global_ref(&service) {
        Ok(r) => r,
        Err(_) => return,
    };

    // Tear down any session that is still around (e.g. the keyboard called
    // startListening twice without cancel) so its monitor/finaliser can never
    // deliver stale results to this new session.
    {
        let mut guard = SESSION.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        if let Some(old) = guard.take() {
            old.shared.cancelled.store(true, Ordering::SeqCst);
            old.shared.finalized.store(true, Ordering::SeqCst);
            *old.stream.lock().unwrap() = None;
        }
    }

    let now = Instant::now();
    let shared = Arc::new(Endpoint {
        audio_buffer: Mutex::new(Vec::new()),
        endpointer: Mutex::new(Endpointer::new()),
        last_level_sent: Mutex::new(now),
        finalized: AtomicBool::new(false),
        cancelled: AtomicBool::new(false),
        started_at: now,
        jvm: jvm.clone(),
        target,
        pause_cuts: pause_cuts != 0 && !engine::streaming_available(),
        pieces: Mutex::new(None),
    });
    let stream_holder: Arc<Mutex<Option<SendStream>>> = Arc::new(Mutex::new(None));

    // Tell the keyboard we're ready to receive speech.
    call_void(&mut env, shared.target.as_obj(), "onReadyForSpeech");

    // Open the microphone (16 kHz mono, matching the model + voice_session).
    let host = cpal::default_host();
    let device = match host.default_input_device() {
        Some(d) => d,
        None => {
            call_error(&mut env, shared.target.as_obj(), ERROR_AUDIO);
            return;
        }
    };
    let config = cpal::StreamConfig {
        channels: 1,
        sample_rate: cpal::SampleRate(16000),
        buffer_size: cpal::BufferSize::Default,
    };

    let cb_shared = shared.clone();
    let stream = device.build_input_stream(
        &config,
        move |data: &[f32], _: &_| audio_callback(&cb_shared, data),
        |e| log::error!("RecognitionService stream error: {}", e),
        None,
    );

    match stream {
        Ok(s) => {
            s.play().ok();
            *stream_holder.lock().unwrap() = Some(SendStream(s));
        }
        Err(e) => {
            log::error!("Failed to open microphone: {}", e);
            call_error(&mut env, shared.target.as_obj(), ERROR_AUDIO);
            return;
        }
    }

    // Endpoint monitor.
    let mon_shared = shared.clone();
    let mon_stream = stream_holder.clone();
    std::thread::spawn(move || endpoint_monitor(mon_shared, mon_stream));

    *SESSION.lock().unwrap_or_else(|poisoned| poisoned.into_inner()) = Some(Session {
        shared,
        stream: stream_holder,
    });
}

/// Called from `onStopListening`: the keyboard asked us to finish now. Finalise
/// with whatever we've captured so far.
#[no_mangle]
pub unsafe extern "system" fn Java_com_ionecho_privatevoicekeyboard_VoiceRecognitionService_stopListening(
    _env: JNIEnv,
    _class: JClass,
) {
    let session = SESSION.lock().unwrap_or_else(|poisoned| poisoned.into_inner()).as_ref().map(|s| (s.shared.clone(), s.stream.clone()));
    if let Some((shared, stream)) = session {
        std::thread::spawn(move || finalize(shared, stream));
    }
}

/// Called from `onCancel`: discard everything, return nothing.
#[no_mangle]
pub unsafe extern "system" fn Java_com_ionecho_privatevoicekeyboard_VoiceRecognitionService_cancelNative(
    _env: JNIEnv,
    _class: JClass,
) {
    let mut guard = SESSION.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
    if let Some(session) = guard.as_ref() {
        session.shared.cancelled.store(true, Ordering::SeqCst);
        session.shared.finalized.store(true, Ordering::SeqCst);
        *session.stream.lock().unwrap() = None;
    }
    *guard = None;
}

/// Called from `onDestroy`.
#[no_mangle]
pub unsafe extern "system" fn Java_com_ionecho_privatevoicekeyboard_VoiceRecognitionService_destroyNative(
    env: JNIEnv,
    class: JClass,
) {
    Java_com_ionecho_privatevoicekeyboard_VoiceRecognitionService_cancelNative(env, class);
    *SERVICE
        .lock()
        .unwrap_or_else(|poisoned| poisoned.into_inner()) = None;
}

// --- Audio + endpointing ------------------------------------------------------

fn audio_callback(shared: &Arc<Endpoint>, data: &[f32]) {
    if shared.finalized.load(Ordering::SeqCst) {
        return;
    }

    shared.audio_buffer.lock().unwrap().extend_from_slice(data);

    // RMS -> smoothed level in 0..1 (same scaling as voice_session).
    let mut sum = 0.0f32;
    for &x in data {
        sum += x * x;
    }
    let rms = (sum / (data.len().max(1) as f32)).sqrt();
    let level = (rms * 6.0).clamp(0.0, 1.0);

    // The audio thread stays attached for its life (attach_current_thread_permanently):
    // attaching and detaching per callback costs time on the real-time thread.
    // First detected speech -> notify beginningOfSpeech exactly once.
    if shared.endpointer.lock().unwrap().push(data) {
        if let Ok(mut env) = shared.jvm.attach_current_thread_permanently() {
            call_void(&mut env, shared.target.as_obj(), "onBeginningOfSpeech");
        }
    }

    // Throttled mic-level updates for the keyboard's waveform UI.
    let mut last = shared.last_level_sent.lock().unwrap();
    if last.elapsed() >= Duration::from_millis(LEVEL_UPDATE_MS) {
        *last = Instant::now();
        drop(last);
        if let Ok(mut env) = shared.jvm.attach_current_thread_permanently() {
            call_rms(&mut env, shared.target.as_obj(), level * 10.0);
        }
    }
}

fn endpoint_monitor(shared: Arc<Endpoint>, stream: Arc<Mutex<Option<SendStream>>>) {
    loop {
        std::thread::sleep(Duration::from_millis(100));

        if shared.cancelled.load(Ordering::SeqCst) || shared.finalized.load(Ordering::SeqCst) {
            return;
        }

        let elapsed = shared.started_at.elapsed();
        let (speech, silence_ms, cut) = {
            let mut ep = shared.endpointer.lock().unwrap();
            let cut =
                shared.pause_cuts && endpoint::pause_cut(ep.speech_ms_since_cut(), ep.silence_ms());
            if cut {
                // Once per pause, even if no piece is cut.
                ep.mark_cut();
            }
            (ep.speech_started(), ep.silence_ms(), cut)
        };
        if cut {
            cut_piece(&shared);
        }

        let done = (speech && silence_ms >= SILENCE_MS)
            || elapsed >= Duration::from_millis(MAX_SESSION_MS)
            || (!speech && elapsed >= Duration::from_millis(NO_SPEECH_TIMEOUT_MS));

        if done {
            finalize(shared, stream);
            return;
        }
    }
}

/// Stop capture, run the model on the buffered audio and deliver results/error.
/// Idempotent: only the first caller (monitor or explicit stop) does the work.
fn finalize(shared: Arc<Endpoint>, stream: Arc<Mutex<Option<SendStream>>>) {
    if shared
        .finalized
        .compare_exchange(false, true, Ordering::SeqCst, Ordering::SeqCst)
        .is_err()
    {
        return; // already finalised/cancelled
    }

    // Stop the microphone (also drops the audio callback's Arc<Endpoint>).
    *stream.lock().unwrap() = None;

    let (buffer, pieces) = {
        let mut pieces = shared.pieces.lock().unwrap();
        let buffer = std::mem::take(&mut *shared.audio_buffer.lock().unwrap());
        (buffer, pieces.take())
    };
    let speech = shared.endpointer.lock().unwrap().speech_started();

    let mut env = match shared.jvm.attach_current_thread() {
        Ok(e) => e,
        Err(_) => return,
    };

    if speech {
        call_void(&mut env, shared.target.as_obj(), "onEndOfSpeech");
    }

    // Pieces were cut: the rest goes after them, and their worker delivers.
    if let Some(tx) = pieces {
        let _ = tx.send(Piece::Rest(buffer));
        return;
    }
    deliver(&shared, &mut env, buffer, false);
}

/// Whether the engine is loaded and current, loading it if needed.
fn ensure_engine(shared: &Endpoint) -> bool {
    if engine::is_current() {
        return true;
    }
    // Loaded through the service (a Context); the session still gets the error.
    // Cloned in its own statement: the lock must not be held during the load,
    // or initNative and destroyNative block the main thread until it ends.
    let service = SERVICE
        .lock()
        .unwrap_or_else(|poisoned| poisoned.into_inner())
        .clone();
    service.is_some_and(|s| engine::ensure_loaded_from_thread(&shared.jvm, &s).is_ok())
}

/// Transcribes the rest of the recording and delivers the results or error.
/// `heard`: pieces cut before it gave text, so the results are their text
/// even if the rest gives none.
fn deliver(shared: &Arc<Endpoint>, env: &mut JNIEnv, buffer: Vec<f32>, heard: bool) {
    let target = shared.target.as_obj();
    let fail = |env: &mut JNIEnv, code: i32| {
        if heard {
            call_results(env, target, "");
        } else {
            call_error(env, target, code);
        }
    };

    // ~0.2s minimum of audio to bother transcribing.
    if buffer.len() < 3200 {
        fail(env, ERROR_NO_MATCH);
        clear_session(shared);
        return;
    }

    if !ensure_engine(shared) {
        fail(env, ERROR_SERVER);
        clear_session(shared);
        return;
    }

    match engine::get_engine() {
        Some(eng_arc) => {
            let res = engine::transcribe_speech(&eng_arc, buffer);
            // The client may have cancelled (and started a new session)
            // while this ran; its result must not be delivered anymore.
            if shared.cancelled.load(Ordering::SeqCst) {
                clear_session(shared);
                return;
            }
            match res {
                Ok(t) if heard || !t.text.trim().is_empty() => call_results(env, target, &t.text),
                Ok(t) => {
                    call_no_text(env, target, t.empty.unwrap_or(engine::NoText::Model));
                    call_error(env, target, ERROR_NO_MATCH)
                }
                Err(e) => {
                    log::error!("Transcription failed: {}", e);
                    if !heard {
                        call_no_text(env, target, engine::NoText::Failed);
                    }
                    fail(env, ERROR_SERVER);
                }
            }
        }
        None => fail(env, ERROR_SERVER),
    }

    clear_session(shared);
}

/// Hands the audio since the last cut to the piece worker, unless it is too
/// short or the session already ended.
fn cut_piece(shared: &Arc<Endpoint>) {
    let mut pieces = shared.pieces.lock().unwrap();
    if shared.finalized.load(Ordering::SeqCst) {
        return;
    }
    let piece = {
        let mut buffer = shared.audio_buffer.lock().unwrap();
        if buffer.len() < MIN_SEGMENT_SAMPLES {
            return;
        }
        std::mem::take(&mut *buffer)
    };
    let tx = pieces.get_or_insert_with(|| spawn_piece_worker(shared));
    let _ = tx.send(Piece::Cut(piece));
}

/// Starts the worker that transcribes the pieces of one session in order,
/// then the rest. It holds the session weakly, so it ends with it.
fn spawn_piece_worker(shared: &Arc<Endpoint>) -> std::sync::mpsc::Sender<Piece> {
    let (tx, rx) = std::sync::mpsc::channel::<Piece>();
    let session = Arc::downgrade(shared);
    std::thread::spawn(move || {
        // Some piece gave text: the session has results even if the rest has none.
        let mut heard = false;
        for job in rx {
            let Some(shared) = session.upgrade() else {
                return;
            };
            if shared.cancelled.load(Ordering::SeqCst) {
                return;
            }
            let mut env = match shared.jvm.attach_current_thread() {
                Ok(e) => e,
                Err(_) => return,
            };
            let samples = match job {
                Piece::Cut(samples) => samples,
                Piece::Rest(rest) => {
                    deliver(&shared, &mut env, rest, heard);
                    return;
                }
            };
            let res = if ensure_engine(&shared) {
                engine::get_engine().map(|eng| engine::transcribe_speech(&eng, samples))
            } else {
                None
            };
            if shared.cancelled.load(Ordering::SeqCst) {
                return;
            }
            match res {
                Some(Ok(t)) if !t.text.trim().is_empty() => {
                    heard = true;
                    call_piece(&mut env, shared.target.as_obj(), &t.text);
                }
                Some(Err(e)) => log::warn!("piece not transcribed: {}", e),
                _ => {}
            }
        }
    });
    tx
}

/// Clear the global session, but only if it is still *this* session - a newer
/// `startListening` may already have installed a fresh one.
fn clear_session(shared: &Arc<Endpoint>) {
    let mut guard = SESSION.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
    if let Some(s) = guard.as_ref() {
        if Arc::ptr_eq(&s.shared, shared) {
            *guard = None;
        }
    }
}
