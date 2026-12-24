//! Loads and serves the speech-to-text engine (transcribe.cpp, GGUF models).
//!
//! The engine is a process-wide singleton behind `Arc<Mutex<..>>`: a
//! transcribe.cpp session may only be used by one thread at a time, which the
//! mutex guarantees. Model selection is read from marker files in filesDir
//! (written by `MainActivity`): the selected imported GGUF. With none
//! selected, the engine stays unloaded.

use std::sync::LazyLock;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Condvar, Mutex};
use std::time::SystemTime;

use jni::objects::{GlobalRef, JObject};
use jni::JNIEnv;

use crate::assets;

/// File in filesDir naming the imported GGUF (a file under `models/`) to
/// use. Absent or empty = none selected.
const ACTIVE_MODEL_FILE: &str = "active_model";
/// File in filesDir with an optional language hint - a locale like `en-US`
/// or `auto`. Absent or empty = let the model autodetect.
const MODEL_LANGUAGE_FILE: &str = "model_language";
/// File in filesDir with the typed language of the active model (the app
/// mirrors it from `models/<model file>.translate`): the code of the language
/// to translate to, e.g. `en`. Absent or empty = transcribe in the spoken
/// language. The old content `1` of the former Translate to English switch
/// means `en`. Ignored by models without translation support.
const MODEL_TRANSLATE_FILE: &str = "model_translate";

/// Longest audio passed to the model in one run (60 s). Offline conformer
/// models use full self-attention, whose cost grows quadratically with input
/// length - an unbounded recording would exhaust memory on a phone.
/// Longer input is split at quiet points and the texts joined.
const MAX_RUN_SAMPLES: usize = 60 * 16_000;
/// When splitting, search this far back from the hard boundary for the
/// quietest point so words aren't cut mid-syllable.
const SPLIT_SEARCH_SAMPLES: usize = 10 * 16_000;

/// Length of the next piece of `samples` to transcribe in one model run:
/// everything if it fits, otherwise up to the quietest point near the limit.
pub fn next_run_len(samples: &[f32]) -> usize {
    if samples.len() <= MAX_RUN_SAMPLES {
        samples.len()
    } else {
        crate::audio::find_quietest_split(
            samples,
            MAX_RUN_SAMPLES - SPLIT_SEARCH_SAMPLES,
            MAX_RUN_SAMPLES,
        )
    }
}

/// A loaded transcribe.cpp session plus the options applied to every run.
pub struct Engine {
    session: transcribe_cpp::Session,
    /// The language of the text, for [`crate::script::filter`]: the Spoken
    /// language setting, or the target of a translation; `None` = Auto.
    /// Unlike `language`, a rejected hint does not change it.
    text_language: Option<String>,
    language: Option<String>,
    task: transcribe_cpp::Task,
    /// Target language of a translation; `None` when the model lists no
    /// targets or does not list the typed language.
    target_language: Option<String>,
    /// Family-specific decode options attached to every run; `None` for
    /// models that don't take the whisper run extension.
    run_ext: Option<transcribe_cpp::RunExtension>,
    /// Status reported once loading succeeded; carries a warning when the
    /// translate setting can't do what the user expects with this model.
    ready_status: &'static str,
}

impl Engine {
    fn load(
        model_path: &Path,
        language: Option<String>,
        translate: Option<String>,
        threads: i32,
    ) -> Result<Engine, String> {
        if !model_path.is_file() {
            return Err(format!("model file not found: {}", model_path.display()));
        }
        let model = transcribe_cpp::Model::load(model_path).map_err(|e| e.to_string())?;
        let caps = model.capabilities().ok();
        // Translation is gated on the model's capabilities: models without it
        // (e.g. Parakeet) silently keep transcribing, so the setting can stay
        // on while switching models.
        let supports_translate = caps.as_ref().is_some_and(|c| c.supports_translate);
        let task = if translate.is_some() && supports_translate {
            transcribe_cpp::Task::Translate
        } else {
            if translate.is_some() {
                log::info!("translate requested but unsupported by this model; transcribing");
            }
            transcribe_cpp::Task::Transcribe
        };
        // The target goes to the model only when the model lists it: an
        // unlisted one fails every run as unsupported, and the retry in `run`
        // would then drop the language hint instead. A model that lists no
        // targets (Whisper) translates to English without one.
        let target_language = translate
            .as_ref()
            .filter(|t| {
                task == transcribe_cpp::Task::Translate
                    && caps
                        .as_ref()
                        .is_some_and(|c| c.translate_target_languages.contains(*t))
            })
            .cloned();
        // Silently doing something other than what the translate switch says
        // looks like a bug (still-untranslated text), so say it in the
        // status. Whisper Turbo is special-cased: it advertises translation
        // but was distilled without translation data - verified on-device to
        // keep transcribing German as German with task=Translate.
        let ready_status = if translate.is_some() && task == transcribe_cpp::Task::Transcribe {
            "Ready (this model can't translate)"
        } else if translate.is_some() && model.variant().contains("turbo") {
            "Ready (note: Whisper Turbo translates poorly; use another Whisper)"
        } else {
            "Ready"
        };
        let run_ext = run_extension(&model);

        log::info!(
            "engine: {} threads, task {:?}, target {:?}, single-pass decode: {}",
            threads,
            task,
            target_language,
            run_ext.is_some()
        );
        let options = transcribe_cpp::SessionOptions {
            n_threads: threads,
            ..Default::default()
        };
        let session = model.session_with(&options).map_err(|e| e.to_string())?;
        let text_language = if task == transcribe_cpp::Task::Translate {
            target_language.clone()
        } else {
            language.clone()
        };
        Ok(Engine {
            session,
            text_language,
            language,
            task,
            target_language,
            run_ext,
            ready_status,
        })
    }

    /// Transcribes 16 kHz mono f32 samples to text. Input longer than
    /// [`MAX_RUN_SAMPLES`] is transcribed in quiet-point chunks.
    pub fn transcribe(&mut self, samples: Vec<f32>) -> Result<String, String> {
        if samples.len() <= MAX_RUN_SAMPLES {
            return self.run(&samples);
        }

        let mut text = String::new();
        let mut rest: &[f32] = &samples;
        while !rest.is_empty() {
            let take = next_run_len(rest);
            let piece = self.run(&rest[..take])?;
            let piece = piece.trim();
            if !piece.is_empty() {
                if !text.is_empty() {
                    text.push(' ');
                }
                text.push_str(piece);
            }
            rest = &rest[take..];
        }
        Ok(text)
    }

    /// One model run. A rejected language hint is degraded instead of
    /// failing the transcription: `de-DE` retries as `de`, then as no hint
    /// (each model knows a different set of tags - e.g. Parakeet v3 takes
    /// locales/short codes, English-only models take none). The degraded
    /// value is kept so later runs skip the rejected attempts.
    fn run(&mut self, samples: &[f32]) -> Result<String, String> {
        loop {
            let opts = transcribe_cpp::RunOptions {
                language: self.language.clone(),
                task: self.task,
                target_language: self.target_language.clone(),
                family: self.run_ext.clone(),
                ..Default::default()
            };
            match self.session.run(samples, &opts) {
                Ok(t) => return Ok(t.text),
                // Some model families stop a decode that hit its length
                // budget or started repeating itself; the text up to that
                // point is still the best answer, so keep it.
                Err(transcribe_cpp::Error::OutputTruncated { message, partial })
                | Err(transcribe_cpp::Error::OutputRepetition { message, partial }) => {
                    log::warn!("decode stopped early ({}); using the partial text", message);
                    return Ok(partial.map(|t| t.text).unwrap_or_default());
                }
                Err(transcribe_cpp::Error::Unsupported(msg)) if self.language.is_some() => {
                    let lang = self.language.take().unwrap();
                    self.language = lang.split_once('-').map(|(primary, _)| primary.to_string());
                    log::warn!(
                        "language hint '{}' rejected ({}); retrying with {:?}",
                        lang,
                        msg,
                        self.language
                    );
                }
                Err(e) => return Err(e.to_string()),
            }
        }
    }
}

/// The family-specific decode options of every run of `model` (dictation
/// and the model test); `None` for models that don't take the whisper run
/// extension.
pub(crate) fn run_extension(model: &transcribe_cpp::Model) -> Option<transcribe_cpp::RunExtension> {
    // Whisper's stock recipe re-decodes a chunk at up to five higher
    // temperatures when its quality gates fail, so one noisy chunk can
    // cost several full decodes. For an interactive app a single greedy
    // pass is the better trade: worst case is a worse line of text, not
    // a multiplied wait. temperature_inc = 0 turns the retry ladder off;
    // models that don't take the whisper run extension are unaffected.
    if model.accepts_ext(
        transcribe_cpp::ExtSlot::Run,
        transcribe_cpp::sys::TRANSCRIBE_EXT_KIND_WHISPER_RUN,
    ) {
        Some(transcribe_cpp::RunExtension::Whisper(
            transcribe_cpp::WhisperRunOptions {
                temperature_inc: Some(0.0),
                ..Default::default()
            },
        ))
    } else {
        None
    }
}

/// Holds the loaded engine singleton.
static GLOBAL_ENGINE: LazyLock<Mutex<Option<Arc<Mutex<Engine>>>>> =
    LazyLock::new(|| Mutex::new(None));

/// The settings the loaded engine was built from, and where they live.
/// Comparing against the files on disk before transcribing makes any user of
/// the engine pick up a changed model or language, whichever screen changed
/// it, instead of keeping the old one until the process dies.
static LOADED_CONFIG: LazyLock<Mutex<Option<(PathBuf, EngineConfig)>>> =
    LazyLock::new(|| Mutex::new(None));

#[derive(Debug, Clone, PartialEq)]
struct EngineConfig {
    active_model: Option<String>,
    /// Size and mtime of the imported model file, so re-importing a file
    /// under the same name also reloads.
    model_stamp: Option<(u64, Option<SystemTime>)>,
    language: Option<String>,
    /// The typed language: the code to translate to; `None` = transcribe.
    translate: Option<String>,
}

impl EngineConfig {
    fn read(files_dir: &Path) -> EngineConfig {
        let active_model = read_config(&files_dir.join(ACTIVE_MODEL_FILE));
        let model_stamp = active_model.as_ref().and_then(|name| {
            let meta = std::fs::metadata(files_dir.join("models").join(name)).ok()?;
            Some((meta.len(), meta.modified().ok()))
        });
        EngineConfig {
            active_model,
            model_stamp,
            // Absent/empty or "auto" = no hint (the model's automatic mode).
            // A tag the model doesn't know is degraded per run (Engine::run).
            language: read_config(&files_dir.join(MODEL_LANGUAGE_FILE))
                .filter(|l| !l.eq_ignore_ascii_case("auto")),
            // Absent/empty = no translation; "1" (the former switch) = "en".
            translate: read_config(&files_dir.join(MODEL_TRANSLATE_FILE)).map(|t| {
                if t == "1" {
                    "en".to_string()
                } else {
                    t
                }
            }),
        }
    }
}

/// True if the model settings changed since the engine was loaded.
fn config_is_stale() -> bool {
    match &*LOADED_CONFIG.lock().unwrap() {
        Some((dir, loaded)) => EngineConfig::read(dir) != *loaded,
        None => false,
    }
}

/// Drops the engine if its settings are outdated, so the next load picks up
/// the current ones. Re-checked under the load lock, so concurrent callers
/// don't throw away a load that already uses the new settings.
fn reset_if_stale() {
    let (lock, cvar) = &*LOAD_STATE;
    let mut state = lock.lock().unwrap();
    while *state == LoadState::Loading || *state == LoadState::Testing {
        state = cvar.wait(state).unwrap();
    }
    if config_is_stale() {
        let mut engine = GLOBAL_ENGINE.lock().unwrap();
        // A transcription still holds the engine: dropping it now would load
        // the new model beside it. Keep it; a later call reloads.
        if engine.as_ref().is_some_and(|e| Arc::strong_count(e) > 1) {
            log::info!("model settings changed; reload deferred, engine in use");
            return;
        }
        log::info!("model settings changed; reloading the engine");
        *engine = None;
        *state = LoadState::Idle;
    }
}

/// True if the engine is loaded and matches the current settings.
pub fn is_current() -> bool {
    is_engine_loaded() && !config_is_stale()
}

/// Loading coordination state + condvar for waiters.
static LOAD_STATE: LazyLock<(Mutex<LoadState>, Condvar)> =
    LazyLock::new(|| (Mutex::new(LoadState::Idle), Condvar::new()));

#[derive(Debug, Clone, PartialEq)]
enum LoadState {
    /// No load in progress
    Idle,
    /// A thread is currently loading the model
    Loading,
    /// Loading completed successfully
    Done,
    /// Loading failed
    Failed(String),
    /// A model test unloaded the model and holds the memory: no load until
    /// the test has ended
    Testing,
}

pub fn get_engine() -> Option<Arc<Mutex<Engine>>> {
    GLOBAL_ENGINE.lock().unwrap().clone()
}

/// Why a recording gave no text. The app shows it in its status line (or a toast where it has none); the codes
/// match `Dictation.noTextMessage` in Java.
#[derive(Clone, Copy, Debug, PartialEq)]
pub enum NoText {
    /// The silence gate ([`crate::endpoint::has_speech_energy`]) rejected the audio.
    Silence = 1,
    /// The model gave no text.
    Model = 2,
    /// [`crate::script::filter`] removed all of the text.
    Filtered = 3,
    /// Transcribing failed.
    Failed = 4,
}

/// The text of a transcription; `empty` says why there is none.
pub struct Transcript {
    pub text: String,
    pub empty: Option<NoText>,
}

impl Transcript {
    pub fn silence() -> Self {
        Transcript { text: String::new(), empty: Some(NoText::Silence) }
    }

    /// `raw` from the model, after [`crate::script::filter`].
    pub fn filtered(raw: &str, language: Option<&str>) -> Self {
        let text = crate::script::filter(raw, language);
        Transcript { empty: crate::script::no_text(raw, &text), text }
    }
}

/// Transcribes a recording for someone waiting on the result (voice input): long quiet stretches
/// before and after the speech are left out (see
/// [`crate::endpoint::speech_range`]). Silence gives no text
/// ([`crate::endpoint::has_speech_energy`]), and letters of a script the
/// language does not use are dropped ([`crate::script::filter`]).
pub fn transcribe_speech(engine: &Arc<Mutex<Engine>>, samples: Vec<f32>) -> Result<Transcript, String> {
    if !crate::endpoint::has_speech_energy(&samples) {
        log::info!("only silence recorded; nothing to transcribe");
        return Ok(Transcript::silence());
    }
    let speech = crate::endpoint::speech_range(&samples);
    if speech.is_empty() {
        log::info!("only digital silence recorded; nothing to transcribe");
        return Ok(Transcript::silence());
    }
    let samples = if speech.len() < samples.len() {
        log::info!(
            "transcribing {:.1}-{:.1}s of {:.1}s (quiet start/end left out)",
            speech.start as f64 / 16_000.0,
            speech.end as f64 / 16_000.0,
            samples.len() as f64 / 16_000.0
        );
        samples[speech].to_vec()
    } else {
        samples
    };
    transcribe_guarded(engine, samples)
}

/// The language of the text of `engine`, for [`crate::script::filter`].
pub fn text_language(engine: &Arc<Mutex<Engine>>) -> Option<String> {
    let guard = engine.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
    guard.text_language.clone()
}

/// Opens a streaming run and hands it to `f`, holding the engine meanwhile.
pub fn stream_shared<R>(
    engine: &Arc<Mutex<Engine>>,
    f: impl FnOnce(&mut transcribe_cpp::Stream<'_>) -> R,
) -> Result<R, String> {
    let mut guard = engine.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
    let opts = transcribe_cpp::RunOptions {
        language: guard.language.clone(),
        task: guard.task,
        target_language: guard.target_language.clone(),
        ..Default::default()
    };
    let mut stream = guard.session.stream(&opts, &Default::default()).map_err(|e| e.to_string())?;
    Ok(f(&mut stream))
}

/// True if the engine is loaded, current and can stream. A busy engine
/// counts as no.
pub fn streaming_available() -> bool {
    is_current()
        && get_engine()
            .and_then(|e| {
                let g = e.try_lock().ok()?;
                g.session.model().capabilities().ok().map(|c| c.supports_streaming)
            })
            .unwrap_or(false)
}

/// Runs a transcription on the shared engine. Two layers of hardening keep a
/// single bad run from freezing every later one (the symptom would be an IME
/// stuck at "Processing" until its process dies, since notify callbacks stop
/// coming): a panic anywhere in the engine stack is caught and surfaced as a
/// normal error, and a lock poisoned by an earlier panic is recovered instead
/// of propagating the poison forever.
fn transcribe_guarded(engine: &Arc<Mutex<Engine>>, samples: Vec<f32>) -> Result<Transcript, String> {
    let audio_secs = samples.len() as f64 / 16_000.0;
    let started = std::time::Instant::now();
    let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let mut guard = engine.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let text = guard.transcribe(samples)?;
        Ok(Transcript::filtered(&text, guard.text_language.as_deref()))
    }))
    .unwrap_or_else(|_| {
        log::error!("transcription panicked; reporting as error");
        Err("transcription failed unexpectedly, please try again".to_string())
    });
    log::info!(
        "transcribed {:.1}s audio in {:.2}s",
        audio_secs,
        started.elapsed().as_secs_f64()
    );
    result
}

pub fn is_engine_loaded() -> bool {
    GLOBAL_ENGINE.lock().unwrap().is_some()
}

/// Drops the loaded engine and clears the load state so the next
/// `ensure_loaded*` call reloads with the current model selection. Waits for
/// an in-flight load or model test to finish first, so a reload can't race a
/// load of the previous selection. Call from a background thread.
pub fn reset() {
    let (lock, cvar) = &*LOAD_STATE;
    loop {
        let mut state = lock.lock().unwrap();
        while *state == LoadState::Loading || *state == LoadState::Testing {
            state = cvar.wait(state).unwrap();
        }
        let mut engine = GLOBAL_ENGINE.lock().unwrap();
        // Wait while a transcription still holds the engine, so the new
        // model never loads beside the old one.
        if engine.as_ref().is_some_and(|e| Arc::strong_count(e) > 1) {
            drop(engine);
            drop(state);
            std::thread::sleep(std::time::Duration::from_millis(200));
            continue;
        }
        *engine = None;
        *state = LoadState::Idle;
        return;
    }
}

/// Unloads the engine for a model test and keeps every load waiting until
/// [`end_model_test`], so two models are never loaded together. Waits for an
/// in-flight load to finish first. False, with nothing changed, while a
/// transcription still holds the engine: unloading would not free it. Call
/// from a background thread.
pub(crate) fn begin_model_test() -> bool {
    let (lock, cvar) = &*LOAD_STATE;
    let mut state = lock.lock().unwrap();
    while *state == LoadState::Loading {
        state = cvar.wait(state).unwrap();
    }
    let mut engine = GLOBAL_ENGINE.lock().unwrap();
    // get_engine hands the engine out only under this lock: a count above
    // one means a transcription still has it, and none can take it now.
    if engine.as_ref().is_some_and(|e| Arc::strong_count(e) > 1) {
        return false;
    }
    *engine = None;
    *state = LoadState::Testing;
    true
}

/// Ends a model test once its model is unloaded: waiting loads go ahead. Does
/// nothing when no test began.
pub(crate) fn end_model_test() {
    let (lock, cvar) = &*LOAD_STATE;
    let mut state = lock.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
    if *state == LoadState::Testing {
        *state = LoadState::Idle;
        cvar.notify_all();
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

/// The loaded, current engine for a transcription, loading it as
/// [`ensure_loaded_from_thread`] does. A model test may unload it between
/// that load and [`get_engine`]: then it loads again after the test. An
/// error has been reported to the target.
pub fn loaded_engine(
    jvm: &Arc<jni::JavaVM>,
    target_ref: &GlobalRef,
) -> Result<Arc<Mutex<Engine>>, String> {
    for _ in 0..3 {
        if !is_current() {
            ensure_loaded_from_thread(jvm, target_ref)?;
        }
        if let Some(engine) = get_engine() {
            return Ok(engine);
        }
    }
    let msg = "model not loaded".to_string();
    if let Ok(mut env) = jvm.attach_current_thread() {
        notify_status(&mut env, target_ref.as_obj(), &format!("Error: {}", msg));
    }
    Err(msg)
}

/// Ensures the engine is loaded. Safe to call from multiple threads concurrently.
///
/// - If already loaded, returns immediately.
/// - If another thread is loading, waits for it to finish.
/// - If a model test runs, waits for it to end, then loads.
/// - If no one is loading, this thread takes ownership of loading.
/// - If a previous load failed, retries.
///
/// Reports status via the target's `onStatusUpdate` JNI callback.
pub fn ensure_loaded_from_thread(
    jvm: &Arc<jni::JavaVM>,
    target_ref: &GlobalRef,
) -> Result<(), String> {
    let notify = |msg: &str| {
        if let Ok(mut env) = jvm.attach_current_thread() {
            notify_status(&mut env, target_ref.as_obj(), msg);
        }
    };

    if config_is_stale() {
        reset_if_stale();
    }

    // Fast path: already loaded
    if is_engine_loaded() {
        notify("Ready");
        return Ok(());
    }

    let (lock, cvar) = &*LOAD_STATE;
    let mut state = lock.lock().unwrap();

    // Re-check under lock
    if is_engine_loaded() {
        notify("Ready");
        return Ok(());
    }

    match &*state {
        LoadState::Testing => {
            // A model test holds the memory: load only after it has ended
            notify("Waiting for model...");
            while *state == LoadState::Testing {
                state = cvar.wait(state).unwrap();
            }
            drop(state);
            ensure_loaded_from_thread(jvm, target_ref)
        }
        LoadState::Loading => {
            // Another thread is loading - wait for it
            notify("Waiting for model...");
            while *state == LoadState::Loading {
                state = cvar.wait(state).unwrap();
            }
            if *state == LoadState::Testing {
                // A model test unloaded it at once: load it after the test
                drop(state);
                return ensure_loaded_from_thread(jvm, target_ref);
            }
            drop(state);

            if is_engine_loaded() {
                notify("Ready");
                Ok(())
            } else {
                let msg = "Model failed to load".to_string();
                notify(&format!("Error: {}", msg));
                Err(msg)
            }
        }
        LoadState::Done => {
            notify("Ready");
            Ok(())
        }
        LoadState::Idle | LoadState::Failed(_) => {
            // We take ownership of loading (retry on previous failure)
            *state = LoadState::Loading;
            drop(state);

            let result = if let Ok(mut env) = jvm.attach_current_thread() {
                // A panic must still end the load: waiters loop while Loading.
                std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
                    do_load(&mut env, target_ref.as_obj())
                }))
                .unwrap_or_else(|_| {
                    log::error!("model load panicked; reporting as error");
                    let msg = "model failed to load".to_string();
                    notify_status(&mut env, target_ref.as_obj(), &format!("Error: {}", msg));
                    Err(msg)
                })
            } else {
                Err("Failed to attach JNI thread".to_string())
            };

            let mut state = lock.lock().unwrap();
            match &result {
                Ok(()) => *state = LoadState::Done,
                Err(msg) => *state = LoadState::Failed(msg.clone()),
            }
            cvar.notify_all();
            result
        }
    }
}

/// Inference thread count: the number of performance cores, capped at 4.
///
/// Phone SoCs are heterogeneous: fast cores paired with slow efficiency
/// cores. ggml synchronizes all threads after each operation, so a thread
/// on a slow core stalls the whole pool, and using every core is slower
/// than using only the fast ones. Cores are classified by their maximum
/// frequency from sysfs: within 70% of the fastest core counts as fast.
/// The count is capped at 4 because grabbing every fast core leaves none
/// for the rest of the system (audio pipeline, the app playing the sound),
/// and any preempted worker stalls the pool at the next op barrier; past
/// 4 threads the matmuls are memory-bound on phone-class SoCs anyway, and
/// more threads mainly build up heat. If sysfs is unreadable, falls back
/// to a conservative 4.
pub(crate) fn performance_core_count() -> i32 {
    let mut freqs: Vec<u64> = Vec::new();
    for i in 0..64 {
        let path = format!("/sys/devices/system/cpu/cpu{i}/cpufreq/cpuinfo_max_freq");
        match std::fs::read_to_string(&path) {
            Ok(s) => match s.trim().parse::<u64>() {
                Ok(f) => freqs.push(f),
                Err(_) => break,
            },
            Err(_) => break,
        }
    }
    match freqs.iter().max() {
        Some(&max) if max > 0 => {
            let fast = freqs.iter().filter(|&&f| f * 10 >= max * 7).count();
            let threads = fast.clamp(1, 4);
            log::info!(
                "cpu clusters {:?} kHz -> {} performance cores -> {} threads",
                freqs,
                fast,
                threads
            );
            threads as i32
        }
        _ => std::thread::available_parallelism()
            .map(|n| n.get())
            .unwrap_or(4)
            .min(4) as i32,
    }
}

/// CPU features this build's ggml kernels require (see GGML_CPU_ARM_ARCH in
/// the gradle build): dot-product and half-precision SIMD, present on arm64
/// cores since ~2018. Without this check, an older CPU would crash with an
/// illegal instruction mid-inference instead of showing an error.
#[cfg(target_arch = "aarch64")]
pub(crate) fn check_cpu_features() -> Result<(), String> {
    const HWCAP_ASIMHP: libc::c_ulong = 1 << 10; // FEAT_FP16 (asimdhp)
    const HWCAP_ASIMDDP: libc::c_ulong = 1 << 20; // FEAT_DotProd (asimddp)
    let hwcap = unsafe { libc::getauxval(libc::AT_HWCAP) };
    if hwcap & HWCAP_ASIMDDP == 0 || hwcap & HWCAP_ASIMHP == 0 {
        return Err(
            "this device's CPU is too old for this app version (needs arm64 \
             dotprod/fp16, available on phones from ~2018 on)"
                .to_string(),
        );
    }
    Ok(())
}

#[cfg(not(target_arch = "aarch64"))]
pub(crate) fn check_cpu_features() -> Result<(), String> {
    Ok(())
}

/// Reads a single-value config file (trimmed); `None` if absent or empty.
fn read_config(path: &Path) -> Option<String> {
    let s = std::fs::read_to_string(path).ok()?;
    let s = s.trim();
    if s.is_empty() {
        None
    } else {
        Some(s.to_string())
    }
}

/// Status reported when there is nothing to load: no imported model is
/// selected. The app matches this exact
/// text (`ModelStore.NO_MODEL_STATUS`) to show its translated hint instead.
const NO_MODEL_STATUS: &str = "Error: no speech model installed";

/// Performs the model load: the selected imported GGUF, or a
/// no-model status if none is selected.
fn do_load(env: &mut JNIEnv, context: &JObject) -> Result<(), String> {
    if let Err(msg) = check_cpu_features() {
        notify_status(env, context, &format!("Error: {}", msg));
        return Err(msg);
    }

    let files_dir = assets::files_dir(env, context).map_err(|e| {
        let msg = format!("Failed to resolve filesDir: {}", e);
        notify_status(env, context, &format!("Error: {}", msg));
        msg
    })?;
    let config = EngineConfig::read(&files_dir);
    let language = config.language.clone();
    let translate = config.translate.clone();
    let threads = performance_core_count();

    let name = match config.active_model.clone() {
        Some(name) => name,
        None => {
            notify_status(env, context, NO_MODEL_STATUS);
            return Err(NO_MODEL_STATUS.trim_start_matches("Error: ").to_string());
        }
    };

    let path = files_dir.join("models").join(&name);
    notify_status(env, context, &format!("Loading model {}...", name));
    match Engine::load(&path, language, translate, threads) {
        Ok(engine) => {
            let status = engine.ready_status;
            *GLOBAL_ENGINE.lock().unwrap() = Some(Arc::new(Mutex::new(engine)));
            *LOADED_CONFIG.lock().unwrap() = Some((files_dir, config));
            notify_status(env, context, status);
            Ok(())
        }
        Err(e) => {
            log::error!("Model {} failed to load: {}", path.display(), e);
            let msg = format!("Error loading {}: {}", name, e);
            notify_status(env, context, &msg);
            Err(msg)
        }
    }
}
