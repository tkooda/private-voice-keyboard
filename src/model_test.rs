//! The model test: loads one model file, transcribes each clip of the test
//! audio once with it and reports the model's details and the measured run
//! to `ModelTester` (`onModelTestProgress`, then one `onModelTestResult`).

use std::sync::atomic::{AtomicBool, AtomicI64, Ordering};
use std::sync::{mpsc, Arc, Mutex};
use std::time::{Duration, Instant};

use jni::objects::{GlobalRef, JClass, JFloatArray, JIntArray, JObject, JString};
use jni::sys::{jboolean, jint, jlong};
use jni::{JNIEnv, JavaVM};
use std::sync::LazyLock;
use transcribe_cpp::CancelToken;

use crate::engine;

/// Samples of the 16 kHz clip fed to a streaming model per call (100 ms).
const CHUNK: usize = 1_600;
/// How often the resident memory is sampled during a test.
const RSS_INTERVAL: Duration = Duration::from_millis(50);
/// Error of a test refused while a transcription still holds the active
/// model, which unloading would not free. Like "a model test is already
/// running", it says nothing about the tested model.
const MODEL_IN_USE: &str = "the active model is in use";

/// True from an accepted test until its result is reported.
static RUNNING: AtomicBool = AtomicBool::new(false);
/// Held by a test until its thread ends, so a test started meanwhile waits
/// for it instead of loading its model next to it.
static TEST_LOCK: Mutex<()> = Mutex::new(());
/// Set by `cancelModelTestNative` for the running test: checked after the
/// model loads, between the chunks of a streaming run and installed on the
/// session of a batch run.
static CANCEL: LazyLock<CancelToken> = LazyLock::new(CancelToken::new);
/// The id that ModelJobs gave the running test; 0 before the first.
static TEST_ID: AtomicI64 = AtomicI64::new(0);
/// The highest test id that `cancelModelTestNative` was called for: a test
/// stopped before its native call starts stops at once.
static CANCELLED_ID: AtomicI64 = AtomicI64::new(0);

/// Tests the model file `model_path` with the clips in `samples` (16 kHz
/// mono, one after another; `clip_lengths` holds the number of samples of
/// each) on its own thread. One test at a time: a call while a test runs gets
/// an error result at once. `id` is the id of the test for
/// `cancelModelTestNative`, higher than the ids of the tests before.
#[no_mangle]
pub unsafe extern "system" fn Java_com_ionecho_privatevoicekeyboard_ModelTester_testModelNative(
    mut env: JNIEnv,
    activity: JObject,
    id: jlong,
    model_path: JString,
    samples: JFloatArray,
    clip_lengths: JIntArray,
) {
    android_logger::init_once(
        android_logger::Config::default().with_max_level(log::LevelFilter::Info),
    );
    let path: String = env
        .get_string(&model_path)
        .map(Into::into)
        .unwrap_or_default();
    if RUNNING.swap(true, Ordering::SeqCst) {
        report_result(
            &mut env,
            &activity,
            &path,
            "",
            "a model test is already running",
        );
        return;
    }
    CANCEL.reset();
    // A stop of this test may come before this call: cancelModelTestNative
    // marks CANCELLED_ID before it reads TEST_ID.
    TEST_ID.store(id, Ordering::SeqCst);
    if CANCELLED_ID.load(Ordering::SeqCst) >= id {
        CANCEL.cancel();
    }

    let len = env.get_array_length(&samples).unwrap_or(0).max(0) as usize;
    let mut clip = vec![0.0f32; len];
    let mut lengths =
        vec![0 as jint; env.get_array_length(&clip_lengths).unwrap_or(0).max(0) as usize];
    let read = env.get_float_array_region(&samples, 0, &mut clip).is_ok()
        && env
            .get_int_array_region(&clip_lengths, 0, &mut lengths)
            .is_ok();
    let clips = split_clips(len, &lengths);
    let error = if !read || clips.is_empty() {
        "no test audio"
    } else {
        let spawned = match (env.get_java_vm(), env.new_global_ref(&activity)) {
            (Ok(vm), Ok(activity_ref)) => {
                let path = path.clone();
                std::thread::Builder::new()
                    .name("model-test".to_string())
                    .spawn(move || test_thread(Arc::new(vm), activity_ref, path, clip, clips))
                    .is_ok()
            }
            _ => false,
        };
        if spawned {
            return;
        }
        "could not start the model test"
    };
    let _ = env.exception_clear();
    RUNNING.store(false, Ordering::SeqCst);
    report_result(&mut env, &activity, &path, "", error);
}

/// Asks the model test `id` to stop, also when its native call has not
/// started yet; it then reports what it measured so far, with stopped=1.
#[no_mangle]
pub unsafe extern "system" fn Java_com_ionecho_privatevoicekeyboard_ModelTester_cancelModelTestNative(
    _env: JNIEnv,
    _activity: JObject,
    id: jlong,
) {
    CANCELLED_ID.fetch_max(id, Ordering::SeqCst);
    if TEST_ID.load(Ordering::SeqCst) == id {
        CANCEL.cancel();
    }
}

/// Loads the active model on its own thread, unless it is loaded; one that
/// a test holds loads after the test. ModelJobs calls it when no test runs
/// or waits any more, so the tests of a queue do not load it between them.
/// `context`: the application, whose files the engine reads and which gets
/// its status (`onStatusUpdate`).
#[no_mangle]
pub unsafe extern "system" fn Java_com_ionecho_privatevoicekeyboard_ModelTester_loadActiveModelNative(
    env: JNIEnv,
    _tester: JObject,
    context: JObject,
) {
    let (Ok(vm), Ok(context_ref)) = (env.get_java_vm(), env.new_global_ref(&context)) else {
        return;
    };
    let _ = std::thread::Builder::new()
        .name("model-reload".to_string())
        .spawn(move || {
            let _ = engine::ensure_loaded_from_thread(&Arc::new(vm), &context_ref);
        });
}

/// Whether the engine has a model loaded; a test unloads it first, so the
/// memory gate of ModelJobs counts it as free.
#[no_mangle]
pub extern "system" fn Java_com_ionecho_privatevoicekeyboard_ModelTester_activeModelLoadedNative(
    _env: JNIEnv,
    _class: JClass,
) -> jboolean {
    engine::is_engine_loaded() as jboolean
}

/// Runs the test and reports its result.
fn test_thread(
    vm: Arc<JavaVM>,
    activity_ref: GlobalRef,
    path: String,
    clip: Vec<f32>,
    clips: Vec<(usize, usize)>,
) {
    let _one_test = TEST_LOCK
        .lock()
        .unwrap_or_else(|poisoned| poisoned.into_inner());
    let mut env = match vm.attach_current_thread() {
        Ok(env) => env,
        Err(e) => {
            log::error!(
                "model test of {}: cannot attach to the JVM, no result: {}",
                path,
                e
            );
            RUNNING.store(false, Ordering::SeqCst);
            return;
        }
    };
    let activity = activity_ref.as_obj();
    // Nice +2 (THREAD_PRIORITY_LESS_FAVORABLE) for the test and the compute
    // threads it starts, which inherit it; set back after the test.
    let nice = unsafe { libc::getpriority(libc::PRIO_PROCESS, 0) };
    unsafe { libc::setpriority(libc::PRIO_PROCESS, 0, nice + 2) };
    let outcome = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        run_test(&path, &clip, &clips, |percent| {
            report_progress(&mut env, activity, &path, percent)
        })
    }))
    .unwrap_or_else(|_| Err("the model test failed unexpectedly".to_string()));
    unsafe { libc::setpriority(libc::PRIO_PROCESS, 0, nice) };
    // The tested model is unloaded: loads of the active model go ahead.
    engine::end_model_test();
    // Cleared before the result, so its receiver can start the next test.
    RUNNING.store(false, Ordering::SeqCst);
    match &outcome {
        Ok(info) => report_result(&mut env, activity, &path, info, ""),
        Err(e) => {
            log::warn!("model test of {} failed: {}", path, e);
            report_result(&mut env, activity, &path, "", e);
        }
    }
}

/// The (start, end) sample ranges of the clips of `lengths` within `total`
/// samples; clips past the end are cut, empty ones left out.
fn split_clips(total: usize, lengths: &[jint]) -> Vec<(usize, usize)> {
    let mut clips = Vec::new();
    let mut start = 0;
    for &n in lengths {
        let end = (start + n.max(0) as usize).min(total);
        if end > start {
            clips.push((start, end));
        }
        start = end;
    }
    clips
}

/// Unloads the active model, loads the model at `path`, transcribes each
/// `clips` range of `clip` once (no language hint, task transcribe) and
/// returns the info lines that ModelInfo.java parses; the text holds the
/// transcripts of the clips separated by tabs, clip_ms the run time in ms
/// of each clip, comma-separated. `progress` gets the percent
/// of the audio done, -1 when not known (batch model); its first call marks
/// the start of the run.
/// Fails with [`MODEL_IN_USE`], and changes nothing, while a transcription
/// holds the active model.
fn run_test(
    path: &str,
    clip: &[f32],
    clips: &[(usize, usize)],
    mut progress: impl FnMut(i32),
) -> Result<String, String> {
    engine::check_cpu_features()?;
    // Stopped before it began: nothing measured, the active model stays.
    if CANCEL.is_cancelled() {
        return Ok("stopped=1\n".to_string());
    }
    // Model weights are read into memory, not mapped, and the keyboard
    // shares this process: the active model must go before another loads,
    // and loads again only after the test (end_model_test).
    if !engine::begin_model_test() {
        return Err(MODEL_IN_USE.to_string());
    }

    let baseline = rss_kb();
    let (stop_sampler, stop) = mpsc::channel::<()>();
    let sampler = std::thread::Builder::new()
        .spawn(move || peak_rss_kb(stop))
        .ok();

    let model = transcribe_cpp::Model::load(path).map_err(|e| e.to_string())?;
    let caps = model.capabilities().map_err(|e| e.to_string())?;
    let total: usize = clips.iter().map(|(start, end)| end - start).sum();
    let audio_ms = total as i64 * 1000 / 16_000;
    let mut texts = Vec::new();
    // The run time in ms of each clip run, in order.
    let mut clip_ms = Vec::new();
    let threads = engine::performance_core_count();

    let (done_ms, stopped, run_ms) = 'run: {
        // Stopped while the model loaded: no run.
        if CANCEL.is_cancelled() {
            break 'run (0, true, 0);
        }
        let options = transcribe_cpp::SessionOptions {
            n_threads: threads,
            ..Default::default()
        };
        let mut session = model.session_with(&options).map_err(|e| e.to_string())?;
        // The decode options of dictation. Only Whisper takes a run extension,
        // and Whisper does not stream, so a stream runs as in stream_shared.
        let run = transcribe_cpp::RunOptions {
            family: engine::run_extension(&model),
            ..Default::default()
        };
        if caps.supports_streaming {
            progress(0);
            let started = Instant::now();
            let mut fed: i64 = 0;
            let mut done_ms = 0;
            let mut percent = 0;
            let mut stopped = false;
            for &(start, end) in clips {
                let clip_started = Instant::now();
                let mut stream = session
                    .stream(&run, &Default::default())
                    .map_err(|e| e.to_string())?;
                for chunk in clip[start..end].chunks(CHUNK) {
                    if CANCEL.is_cancelled() {
                        stopped = true;
                        break;
                    }
                    let update = stream.feed(chunk).map_err(|e| e.to_string())?;
                    fed += chunk.len() as i64;
                    // Audio the model still buffers is not processed yet.
                    done_ms = (fed * 1000 / 16_000 - update.buffered_ms).clamp(0, audio_ms);
                    let p = (done_ms * 100 / audio_ms.max(1)) as i32;
                    if p != percent {
                        percent = p;
                        progress(p);
                    }
                }
                if !stopped {
                    stream.finalize().map_err(|e| e.to_string())?;
                }
                texts.push(stream.text().display());
                clip_ms.push(clip_started.elapsed().as_millis().max(1));
                if stopped {
                    break;
                }
            }
            if !stopped {
                done_ms = audio_ms;
            }
            (done_ms, stopped, started.elapsed().as_millis())
        } else {
            session.set_cancel_token(&CANCEL);
            progress(-1);
            let started = Instant::now();
            let mut stopped = false;
            for &(start, end) in clips {
                // A stop between two clips: the next run would only start to abort.
                if CANCEL.is_cancelled() {
                    stopped = true;
                    break;
                }
                let clip_started = Instant::now();
                let result = session.run(&clip[start..end], &run);
                clip_ms.push(clip_started.elapsed().as_millis().max(1));
                match result {
                    Ok(t) => texts.push(t.text),
                    // As in Engine::run: a decode stopped at its length budget or for
                    // repeating itself still gives the text up to that point.
                    Err(transcribe_cpp::Error::OutputTruncated { partial, .. })
                    | Err(transcribe_cpp::Error::OutputRepetition { partial, .. }) => {
                        texts.push(partial.map(|t| t.text).unwrap_or_default())
                    }
                    Err(transcribe_cpp::Error::Aborted { partial, .. }) => {
                        texts.push(partial.map(|t| t.text).unwrap_or_default());
                        stopped = true;
                        break;
                    }
                    Err(e) => return Err(e.to_string()),
                }
            }
            let run_ms = started.elapsed().as_millis();
            (if stopped { 0 } else { audio_ms }, stopped, run_ms)
        }
    };
    let text = texts
        .iter()
        .map(|t| one_line(t))
        .collect::<Vec<_>>()
        .join("\t");

    drop(stop_sampler);
    let peak = sampler
        .and_then(|s| s.join().ok())
        .unwrap_or(0)
        .max(rss_kb());
    Ok(format!(
        "arch={}\nvariant={}\nstreaming={}\nlang_detect={}\ntranslate={}\nlanguages={}\n\
         translate_targets={}\naudio_ms={}\ndone_ms={}\nrun_ms={}\nmem_kb={}\nstopped={}\n\
         text={}\nthreads={}\nclip_ms={}\n",
        one_line(&model.arch()),
        one_line(&model.variant()),
        u8::from(caps.supports_streaming),
        u8::from(caps.supports_language_detect),
        u8::from(caps.supports_translate),
        list(&caps.languages),
        list(&caps.translate_target_languages),
        audio_ms,
        done_ms,
        // ModelInfo needs run_ms above 0.
        run_ms.max(1),
        peak.saturating_sub(baseline),
        u8::from(stopped),
        text,
        threads,
        clip_ms
            .iter()
            .map(|ms| ms.to_string())
            .collect::<Vec<_>>()
            .join(","),
    ))
}

/// `s` on one line: runs of whitespace, line breaks included, become one space.
fn one_line(s: &str) -> String {
    s.split_whitespace().collect::<Vec<_>>().join(" ")
}

/// `items` as one comma-separated line.
fn list(items: &[String]) -> String {
    items
        .iter()
        .map(|s| one_line(s))
        .collect::<Vec<_>>()
        .join(",")
}

/// Resident memory of this process in kB (VmRSS in /proc/self/status); 0
/// when unreadable.
fn rss_kb() -> u64 {
    std::fs::read_to_string("/proc/self/status")
        .ok()
        .and_then(|status| {
            let line = status.lines().find(|l| l.starts_with("VmRSS:"))?;
            line.split_whitespace().nth(1)?.parse().ok()
        })
        .unwrap_or(0)
}

/// The highest [`rss_kb`], sampled every [`RSS_INTERVAL`] until the sender of
/// `stop` is dropped.
fn peak_rss_kb(stop: mpsc::Receiver<()>) -> u64 {
    let mut peak = rss_kb();
    while let Err(mpsc::RecvTimeoutError::Timeout) = stop.recv_timeout(RSS_INTERVAL) {
        peak = peak.max(rss_kb());
    }
    peak
}

/// Calls `ModelTester.onModelTestProgress(modelPath, percent)`.
fn report_progress(env: &mut JNIEnv, activity: &JObject, path: &str, percent: i32) {
    let called = env.new_string(path).and_then(|jpath| {
        let called = env.call_method(
            activity,
            "onModelTestProgress",
            "(Ljava/lang/String;I)V",
            &[(&jpath).into(), percent.into()],
        );
        // The test thread stays attached for the whole test.
        let _ = env.delete_local_ref(jpath);
        called
    });
    if called.is_err() {
        // A Java exception left pending would break the next JNI call.
        let _ = env.exception_clear();
    }
}

/// Calls `ModelTester.onModelTestResult(modelPath, info, error)`: the info
/// lines of a finished test, or a non-empty error.
fn report_result(env: &mut JNIEnv, activity: &JObject, path: &str, info: &str, error: &str) {
    let called = (|| {
        let jpath = env.new_string(path)?;
        let jinfo = env.new_string(info)?;
        let jerror = env.new_string(error)?;
        env.call_method(
            activity,
            "onModelTestResult",
            "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)V",
            &[(&jpath).into(), (&jinfo).into(), (&jerror).into()],
        )
    })();
    if called.is_err() {
        let _ = env.exception_clear();
    }
}
