use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use cpal::traits::{DeviceTrait, HostTrait, StreamTrait};
use jni::objects::{GlobalRef, JObject};
use jni::JNIEnv;

use crate::endpoint::{self, Endpointer};
use crate::engine;
use crate::script;

// --- Optional auto-stop endpointing ------------------------------------------
/// If no speech is ever detected, auto-stop after this long (or after the
/// silence time, when that is longer).
const AUTO_STOP_NO_SPEECH_MS: u64 = 8000;

pub struct SendStream(#[allow(dead_code)] pub cpal::Stream);
unsafe impl Send for SendStream {}

/// Input to the live-dictation worker.
enum LiveMsg {
    Audio(Vec<f32>),
    /// Recording ended; carries the whole recording for the batch fallback.
    Finish(Vec<f32>),
}

/// A shorter cut leaves the audio for the next segment.
pub(crate) const MIN_SEGMENT_SAMPLES: usize = 16_000 / 4;

/// Input to the segment worker: a segment cut while recording goes on, or
/// the rest of the recording once it ended.
enum SegmentJob {
    Segment(Vec<f32>),
    Final(Vec<f32>),
}

/// Segment worker of the current batch recording: it transcribes the cut
/// segments one at a time, in order. Once `canceled`, it reports nothing.
struct Segments {
    tx: std::sync::mpsc::Sender<SegmentJob>,
    canceled: Arc<AtomicBool>,
}

pub struct VoiceSessionState {
    pub stream: Option<SendStream>,
    pub audio_buffer: Arc<Mutex<Vec<f32>>>,
    pub jvm: Arc<jni::JavaVM>,
    pub target_ref: GlobalRef,
    pub last_level_sent: Arc<Mutex<std::time::Instant>>,
    /// True while the current recording runs; flipped off on stop/cancel so
    /// the auto-stop monitor (if any) exits.
    pub session_active: Arc<AtomicBool>,
    /// Live-dictation worker of the current recording, if any. It ends once
    /// this and the recording's stream are dropped.
    live: Option<std::sync::mpsc::Sender<LiveMsg>>,
    /// Segment worker of the current recording, once a segment was cut.
    segments: Option<Segments>,
    /// Endpointer of the current recording's pause cuts, if they are on.
    cut_endpoint: Option<Arc<Mutex<Endpointer>>>,
}

impl Drop for VoiceSessionState {
    /// Ends the auto-stop monitor of the current recording, if any: once the
    /// session is dropped (cleanupNative, or the next initNative), its
    /// monitor must not call onAutoStop any more.
    fn drop(&mut self) {
        self.session_active.store(false, Ordering::SeqCst);
        drop_segments(self);
    }
}

fn notify_status(env: &mut JNIEnv, obj: &JObject, msg: &str) {
    if let Ok(jmsg) = env.new_string(msg) {
        crate::call_back(
            env,
            obj,
            "onStatusUpdate",
            "(Ljava/lang/String;)V",
            &[(&jmsg).into()],
        );
    }
}

fn notify_level(env: &mut JNIEnv, obj: &JObject, level: f32) {
    crate::call_back(env, obj, "onAudioLevel", "(F)V", &[level.into()]);
}

fn notify_partial(env: &mut JNIEnv, obj: &JObject, text: &str) {
    if let Ok(jtxt) = env.new_string(text) {
        crate::call_back(
            env,
            obj,
            "onPartialText",
            "(Ljava/lang/String;)V",
            &[(&jtxt).into()],
        );
        // The worker thread stays attached for the whole recording.
        let _ = env.delete_local_ref(jtxt);
    }
}

fn notify_segment(env: &mut JNIEnv, obj: &JObject, text: Option<&str>) {
    let jtxt = match text {
        Some(text) => match env.new_string(text) {
            Ok(j) => JObject::from(j),
            Err(_) => JObject::null(),
        },
        None => JObject::null(),
    };
    crate::call_back(
        env,
        obj,
        "onSegmentTranscribed",
        "(Ljava/lang/String;)V",
        &[(&jtxt).into()],
    );
    // The worker thread stays attached for the whole recording.
    let _ = env.delete_local_ref(jtxt);
}

fn notify_text(env: &mut JNIEnv, obj: &JObject, text: &str) {
    if let Ok(jtxt) = env.new_string(text) {
        crate::call_back(
            env,
            obj,
            "onTextTranscribed",
            "(Ljava/lang/String;)V",
            &[(&jtxt).into()],
        );
    }
}

/// Reports why a recording gave no text, for the status line or toast (`onNoText(int)`).
fn notify_no_text(env: &mut JNIEnv, obj: &JObject, why: engine::NoText) {
    crate::call_back(env, obj, "onNoText", "(I)V", &[(why as i32).into()]);
}

/// Reports the final result of a recording. `heard`: segments of it gave
/// text already, so an empty end is no reason to show one.
fn notify_result(
    env: &mut JNIEnv,
    obj: &JObject,
    res: Result<engine::Transcript, String>,
    heard: bool,
) {
    match res {
        Ok(t) => {
            notify_status(env, obj, "Ready");
            if let Some(why) = t.empty.filter(|_| !heard) {
                notify_no_text(env, obj, why);
            }
            notify_text(env, obj, &t.text);
        }
        Err(e) => {
            if !heard {
                notify_no_text(env, obj, engine::NoText::Failed);
            }
            notify_status(env, obj, &format!("Error: {}", e));
        }
    }
}

/// None if the JVM refuses a reference (the native calls then do nothing).
pub fn init_session(env: JNIEnv, target: JObject) -> Option<VoiceSessionState> {
    android_logger::init_once(
        android_logger::Config::default().with_max_level(log::LevelFilter::Info),
    );

    let vm_arc = Arc::new(env.get_java_vm().ok()?);
    let target_ref = env.new_global_ref(&target).ok()?;

    let state = VoiceSessionState {
        stream: None,
        audio_buffer: Arc::new(Mutex::new(Vec::new())),
        jvm: vm_arc.clone(),
        target_ref: target_ref.clone(),
        last_level_sent: Arc::new(Mutex::new(std::time::Instant::now())),
        session_active: Arc::new(AtomicBool::new(false)),
        live: None,
        segments: None,
        cut_endpoint: None,
    };

    // Load engine in background
    let vm_clone = vm_arc.clone();
    let target_ref_clone = target_ref.clone();

    std::thread::spawn(move || {
        let _ = engine::ensure_loaded_from_thread(&vm_clone, &target_ref_clone);
    });

    Some(state)
}

/// Begin microphone capture. With `auto_stop_ms` above 0, a monitor thread
/// watches for that much trailing silence after speech (or a no-speech
/// timeout) and invokes the Java-side `onAutoStop()` callback, which is
/// expected to stop the recording the same way a manual tap would. It also
/// does so after a long time without speech ([`endpoint::long_silence`]).
///
/// With `live_partials` and a streaming model, the text so far is also
/// reported via the Java-side `onPartialText(String)` callback while recording.
///
/// With `pause_cuts` and a batch model, the monitor calls the Java-side
/// `onPauseCut()` at each pause ([`endpoint::pause_cut`]), which is expected
/// to cut a segment as a key press does.
pub fn start_recording(
    mut env: JNIEnv,
    state: &mut VoiceSessionState,
    auto_stop_ms: u64,
    live_partials: bool,
    pause_cuts: bool,
) {
    let host = cpal::default_host();
    let device = match host.default_input_device() {
        Some(d) => d,
        None => {
            notify_status(
                &mut env,
                state.target_ref.as_obj(),
                "Error: no microphone available. Check permissions.",
            );
            return;
        }
    };

    let config = cpal::StreamConfig {
        channels: 1,
        sample_rate: cpal::SampleRate(16000),
        buffer_size: cpal::BufferSize::Default,
    };

    state.audio_buffer.lock().unwrap().clear();
    drop_segments(state);
    let buffer_clone = state.audio_buffer.clone();

    // End any previous session's monitor, then arm a fresh flag.
    state.session_active.store(false, Ordering::SeqCst);
    let session_active = Arc::new(AtomicBool::new(true));
    state.session_active = session_active.clone();

    // Take the engine here, not in the worker: a held engine cannot be
    // unloaded (a model test or switch) before the worker starts.
    let live_tx = if live_partials && engine::streaming_available() {
        engine::get_engine().map(|eng| spawn_live_worker(state, eng))
    } else {
        None
    };
    state.live = live_tx.clone();

    let pause_cuts = pause_cuts && live_tx.is_none();
    // Always on: a recording without speech for long is stopped (long_silence).
    let endpoint = Arc::new(Mutex::new(Endpointer::new()));
    state.cut_endpoint = Some(endpoint.clone()).filter(|_| pause_cuts);

    let jvm = state.jvm.clone();
    let target_ref = state.target_ref.clone();
    let last_sent = state.last_level_sent.clone();
    let endpoint_cb = endpoint.clone();
    let err_jvm = state.jvm.clone();
    let err_target = state.target_ref.clone();
    let err_active = session_active.clone();

    let stream = device.build_input_stream(
        &config,
        move |data: &[f32], _: &_| {
            buffer_clone.lock().unwrap().extend_from_slice(data);
            if let Some(tx) = &live_tx {
                let _ = tx.send(LiveMsg::Audio(data.to_vec()));
            }

            // compute RMS
            let mut sum = 0.0f32;
            for &x in data {
                sum += x * x;
            }
            let rms = (sum / (data.len().max(1) as f32)).sqrt();
            let level = (rms * 6.0).clamp(0.0, 1.0);

            endpoint_cb.lock().unwrap().push(data);

            // throttle updates
            let mut last = last_sent.lock().unwrap();
            if last.elapsed() >= std::time::Duration::from_millis(50) {
                *last = std::time::Instant::now();

                // Attached once for the audio thread's life, not per callback.
                if let Ok(mut env) = jvm.attach_current_thread_permanently() {
                    let obj = target_ref.as_obj();
                    notify_level(&mut env, obj, level);
                }
            }
        },
        move |e| {
            log::error!("Stream err: {}", e);
            // The mic gives no more audio: stop as the auto-stop does, so the
            // recording so far is transcribed and the mic look ends.
            if err_active.swap(false, Ordering::SeqCst) {
                if let Ok(mut env) = err_jvm.attach_current_thread() {
                    crate::call_back(&mut env, err_target.as_obj(), "onAutoStop", "()V", &[]);
                }
            }
        },
        None,
    );

    match stream {
        Ok(s) => {
            s.play().ok();
            state.stream = Some(SendStream(s));
            notify_status(&mut env, state.target_ref.as_obj(), "Listening...");

            // Settings changed in the app since this process loaded the
            // model: reload while the user speaks rather than after.
            if engine::is_engine_loaded() && !engine::is_current() {
                let jvm = state.jvm.clone();
                let target_ref = state.target_ref.clone();
                std::thread::spawn(move || {
                    let _ = engine::ensure_loaded_from_thread(&jvm, &target_ref);
                });
            }

            {
                let ep = endpoint;
                let jvm = state.jvm.clone();
                let target_ref = state.target_ref.clone();
                let started_at = Instant::now();
                let no_speech_ms = AUTO_STOP_NO_SPEECH_MS.max(auto_stop_ms);
                std::thread::spawn(move || loop {
                    std::thread::sleep(Duration::from_millis(100));
                    if !session_active.load(Ordering::SeqCst) {
                        return;
                    }
                    let (speech, silence_ms, cut) = {
                        let mut ep = ep.lock().unwrap();
                        let cut = pause_cuts
                            && endpoint::pause_cut(ep.speech_ms_since_cut(), ep.silence_ms());
                        if cut {
                            // Once per pause, even if no segment is cut.
                            ep.mark_cut();
                        }
                        (ep.speech_started(), ep.silence_ms(), cut)
                    };
                    if cut {
                        if let Ok(mut env) = jvm.attach_current_thread() {
                            crate::call_back(
                                &mut env,
                                target_ref.as_obj(),
                                "onPauseCut",
                                "()V",
                                &[],
                            );
                        }
                    }
                    let auto_stop = (speech && silence_ms >= auto_stop_ms)
                        || (!speech && started_at.elapsed() >= Duration::from_millis(no_speech_ms));
                    let done =
                        endpoint::long_silence(silence_ms) || (auto_stop_ms > 0 && auto_stop);
                    if done {
                        // Claim the session so a simultaneous manual stop and
                        // this monitor can't both fire.
                        if session_active.swap(false, Ordering::SeqCst) {
                            if let Ok(mut env) = jvm.attach_current_thread() {
                                crate::call_back(
                                    &mut env,
                                    target_ref.as_obj(),
                                    "onAutoStop",
                                    "()V",
                                    &[],
                                );
                            }
                        }
                        return;
                    }
                });
            }
        }
        Err(e) => {
            state.live = None;
            notify_status(
                &mut env,
                state.target_ref.as_obj(),
                &format!("Error: failed to open microphone: {}", e),
            );
        }
    }
}

pub fn stop_recording(mut env: JNIEnv, state: &mut VoiceSessionState) {
    // Drop the stream to stop recording; end the auto-stop monitor if running.
    state.session_active.store(false, Ordering::SeqCst);
    state.stream = None;

    let buffer = std::mem::take(&mut *state.audio_buffer.lock().unwrap());

    // Segments were cut: the rest goes after them, even if it is empty.
    if let Some(segments) = state.segments.take() {
        notify_status(&mut env, state.target_ref.as_obj(), "Transcribing...");
        let _ = segments.tx.send(SegmentJob::Final(buffer));
        return;
    }

    // Guard against empty buffer (mic permission denied, instant stop, etc.)
    if buffer.is_empty() {
        state.live = None;
        notify_status(
            &mut env,
            state.target_ref.as_obj(),
            "Error: no audio recorded. Check microphone permissions.",
        );
        return;
    }

    let jvm = state.jvm.clone();
    let target_ref = state.target_ref.clone();

    notify_status(&mut env, target_ref.as_obj(), "Transcribing...");

    // The live worker reports the final text itself.
    if let Some(tx) = state.live.take() {
        let _ = tx.send(LiveMsg::Finish(buffer));
        return;
    }

    std::thread::spawn(move || {
        let mut env = match jvm.attach_current_thread() {
            Ok(e) => e,
            Err(_) => return,
        };
        let obj = target_ref.as_obj();

        // Wait for the engine if it is still loading, or reload it if the
        // model settings changed since it was loaded; an error is reported.
        if let Ok(eng_arc) = engine::loaded_engine(&jvm, &target_ref) {
            let res = engine::transcribe_speech(&eng_arc, buffer);
            notify_result(&mut env, obj, res, false);
        }
    });
}

pub fn cancel_recording(mut env: JNIEnv, state: &mut VoiceSessionState) {
    state.live = None;
    drop_segments(state);
    state.session_active.store(false, Ordering::SeqCst);
    state.stream = None;
    state.audio_buffer.lock().unwrap().clear();
    notify_status(&mut env, state.target_ref.as_obj(), "Canceled");
}

/// Starts the live-dictation worker for one recording. It feeds the audio to
/// a stream and reports the text so far whenever it changes. If streaming
/// fails, the recording is transcribed in one pass once it ends instead.
fn spawn_live_worker(
    state: &VoiceSessionState,
    eng: Arc<Mutex<engine::Engine>>,
) -> std::sync::mpsc::Sender<LiveMsg> {
    let (tx, rx) = std::sync::mpsc::channel::<LiveMsg>();
    let jvm = state.jvm.clone();
    let target_ref = state.target_ref.clone();
    std::thread::spawn(move || {
        let mut env = match jvm.attach_current_thread() {
            Ok(e) => e,
            Err(_) => return,
        };
        let obj = target_ref.as_obj();

        // The whole recording once it ended, for the one-pass fallback.
        let mut all = None;
        let language = engine::text_language(&eng);
        let language = language.as_deref();
        let streamed = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
            engine::stream_shared(&eng, |stream| {
                let mut pending: Vec<f32> = Vec::new();
                while all.is_none() {
                    // Take everything queued so a slow feed catches up at once.
                    // A closed channel means the recording was canceled.
                    for msg in std::iter::once(rx.recv().ok()?).chain(rx.try_iter()) {
                        match msg {
                            LiveMsg::Audio(a) => pending.extend_from_slice(&a),
                            LiveMsg::Finish(a) => all = Some(a),
                        }
                    }
                    if pending.is_empty() {
                        continue;
                    }
                    let update = stream
                        .feed(&pending)
                        .map_err(|e| {
                            log::warn!("stream feed failed ({}); transcribing in one pass", e)
                        })
                        .ok()?;
                    pending.clear();
                    if update.committed_changed || update.tentative_changed {
                        let text = script::filter(stream.text().display().trim(), language);
                        notify_partial(&mut env, obj, &text);
                    }
                }
                stream
                    .finalize()
                    .map_err(|e| {
                        log::warn!("stream finalize failed ({}); transcribing in one pass", e)
                    })
                    .ok()?;
                Some(stream.text().display().trim().to_string())
            })
        }))
        .unwrap_or_else(|_| Err("stream panicked".to_string()))
        .unwrap_or_else(|e| {
            log::warn!("could not stream ({}); transcribing in one pass", e);
            None
        });

        let res = match streamed {
            // A silent recording gives no text, as in engine::transcribe_speech.
            Some(_) if all.as_ref().is_some_and(|a| !endpoint::has_speech_energy(a)) => {
                Ok(engine::Transcript::silence())
            }
            Some(text) => Ok(engine::Transcript::filtered(&text, language)),
            None => {
                // Wait for the recording to end, then transcribe it in one pass.
                let all = match all {
                    Some(all) => all,
                    None => loop {
                        match rx.recv() {
                            Ok(LiveMsg::Audio(_)) => continue,
                            Ok(LiveMsg::Finish(all)) => break all,
                            Err(_) => return,
                        }
                    },
                };
                engine::transcribe_speech(&eng, all)
            }
        };
        notify_result(&mut env, obj, res, false);
    });

    tx
}

/// Batch models only: hands the audio recorded since the last cut to the
/// segment worker, while the recording goes on into a new segment. Its text
/// comes via the Java-side `onSegmentTranscribed(String)` callback (null on
/// an error). False if nothing was cut: no batch recording runs, or too
/// little audio came since the last cut.
pub fn cut_segment(state: &mut VoiceSessionState) -> bool {
    if state.stream.is_none() || state.live.is_some() {
        return false;
    }
    let segment = {
        let mut buffer = state.audio_buffer.lock().unwrap();
        if buffer.len() < MIN_SEGMENT_SAMPLES {
            return false;
        }
        std::mem::take(&mut *buffer)
    };
    if let Some(ep) = &state.cut_endpoint {
        ep.lock().unwrap().mark_cut();
    }
    if state.segments.is_none() {
        state.segments = Some(spawn_segment_worker(state));
    }
    state
        .segments
        .as_ref()
        .is_some_and(|s| s.tx.send(SegmentJob::Segment(segment)).is_ok())
}

/// Ends the segment worker of the current recording without its results.
fn drop_segments(state: &mut VoiceSessionState) {
    if let Some(segments) = state.segments.take() {
        segments.canceled.store(true, Ordering::SeqCst);
    }
}

/// Starts the segment worker of one recording. The final job reports the
/// text the way a recording without segments does.
fn spawn_segment_worker(state: &VoiceSessionState) -> Segments {
    let (tx, rx) = std::sync::mpsc::channel::<SegmentJob>();
    let canceled = Arc::new(AtomicBool::new(false));
    let worker_canceled = canceled.clone();
    let jvm = state.jvm.clone();
    let target_ref = state.target_ref.clone();
    std::thread::spawn(move || {
        let mut env = match jvm.attach_current_thread() {
            Ok(e) => e,
            Err(_) => return,
        };
        let obj = target_ref.as_obj();
        // Some segment gave text: no reason shown if the rest gives none.
        let mut heard = false;
        // A closed channel without a final job means the recording was canceled.
        for job in rx {
            if worker_canceled.load(Ordering::SeqCst) {
                return;
            }
            let (samples, last) = match job {
                SegmentJob::Segment(s) => (s, false),
                SegmentJob::Final(s) => (s, true),
            };
            // Wait for the engine as a recording without segments does; a
            // failed load has reported its error.
            let loaded = engine::loaded_engine(&jvm, &target_ref);
            if loaded.is_err() && last {
                return;
            }
            let res = loaded.and_then(|eng_arc| engine::transcribe_speech(&eng_arc, samples));
            if worker_canceled.load(Ordering::SeqCst) {
                return;
            }
            if !last {
                if let Err(e) = &res {
                    log::warn!("segment not transcribed: {}", e);
                }
                let text = res.as_ref().ok().map(|t| t.text.as_str());
                heard |= text.is_some_and(|t| !t.trim().is_empty());
                notify_segment(&mut env, obj, text);
                continue;
            }
            notify_result(&mut env, obj, res, heard);
            return;
        }
    });
    Segments { tx, canceled }
}
