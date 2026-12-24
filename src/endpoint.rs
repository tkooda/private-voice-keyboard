//! Energy-based speech endpointing, shared by the voice popup's auto-stop and
//! the RecognitionService, and trimming of quiet stretches around finished
//! recordings before they are transcribed.
//!
//! Works on fixed 20 ms frames (callback buffer sizes differ between devices)
//! and compares each frame's energy to an adaptive noise floor: a low
//! percentile of the last two seconds. Because the floor follows the quiet
//! parts of whatever is recorded, it adapts to loud steady background noise
//! (fan, car, cafe) as well as to quiet or loud microphones, instead of
//! relying on absolute thresholds that some devices never cross. Time is
//! measured in audio samples, so the result doesn't depend on thread timing.

use std::collections::VecDeque;

const SAMPLE_RATE: u64 = 16_000;
/// 20 ms frames.
const FRAME: usize = 320;
/// Noise floor window: the last 2 s of frames.
const FLOOR_FRAMES: usize = 100;
/// Percentile of the window used as the floor (robust to dropout frames).
const FLOOR_PERCENTILE: f32 = 0.1;
/// A frame is voiced this far above the noise floor.
const SPEECH_DB: f32 = 10.0;
/// ...and above this absolute level (ignores near-silent hiss).
const MIN_SPEECH_DB: f32 = -55.0;
/// Consecutive voiced frames (60 ms) that count as speech, not a click.
const MIN_VOICED_RUN: u32 = 3;
/// Frames below this are digital silence (many devices deliver zeros while
/// the input stream warms up); they would drag the noise floor far below the
/// real background, so they are skipped.
const DIGITAL_SILENCE_DB: f32 = -90.0;

/// Audio kept before the first and after the last speech when trimming.
const TRIM_MARGIN: usize = 16_000;
/// Quiet stretches shorter than this are left alone.
const MIN_TRIM: usize = 2 * 16_000;

/// The part of a finished recording worth transcribing. Long quiet stretches
/// before the first and after the last speech are cut, keeping a margin:
/// after ~10 s of quiet the model drops or garbles a short phrase, and it
/// invents sentences in long trailing silence (the user paused before
/// speaking, or forgot to stop). Unlike the live endpointer, the noise floor
/// is taken over the whole recording, so speech right at the start still
/// stands out. Empty if the recording is digital silence only; the whole
/// recording if no speech is found (very quiet speech is left to the model).
pub fn speech_range(samples: &[f32]) -> std::ops::Range<usize> {
    let mut prev: Option<f32> = None;
    let smoothed: Vec<Option<f32>> = samples
        .chunks(FRAME)
        .map(|frame| {
            let energy = frame.iter().map(|x| x * x).sum::<f32>() / frame.len() as f32;
            let db = 10.0 * (energy + 1e-10).log10();
            if db < DIGITAL_SILENCE_DB {
                prev = None;
                return None;
            }
            let s = prev.map_or(db, |p| 0.5 * p + 0.5 * db);
            prev = Some(s);
            Some(s)
        })
        .collect();

    let mut live: Vec<f32> = smoothed.iter().flatten().copied().collect();
    if live.is_empty() {
        return 0..0;
    }
    live.sort_by(|a, b| a.total_cmp(b));
    let floor = live[((live.len() - 1) as f32 * FLOOR_PERCENTILE) as usize];

    let (mut first, mut last, mut run) = (None, 0, 0);
    for (i, s) in smoothed.iter().enumerate() {
        let voiced = s.is_some_and(|s| s > floor + SPEECH_DB && s > MIN_SPEECH_DB);
        run = if voiced { run + 1 } else { 0 };
        if run >= MIN_VOICED_RUN as usize {
            first.get_or_insert(i + 1 - run);
            last = i + 1;
        }
    }
    let Some(first) = first else {
        return 0..samples.len();
    };
    let mut start = (first * FRAME).saturating_sub(TRIM_MARGIN);
    let mut end = (last * FRAME + TRIM_MARGIN).min(samples.len());
    if start < MIN_TRIM {
        start = 0;
    }
    if samples.len() - end < MIN_TRIM {
        end = samples.len();
    }
    start..end
}

/// Whether a finished recording holds any sound loud enough to be speech:
/// MIN_VOICED_RUN smoothed frames in a row above MIN_SPEECH_DB. Unlike
/// [`speech_range`] there is no noise floor, so quiet speech in a quiet room
/// still passes; a recording without it is silence and is not transcribed
/// (multilingual models write Chinese for silence).
pub fn has_speech_energy(samples: &[f32]) -> bool {
    let (mut prev, mut run) = (None::<f32>, 0);
    for frame in samples.chunks(FRAME) {
        let energy = frame.iter().map(|x| x * x).sum::<f32>() / frame.len() as f32;
        let db = 10.0 * (energy + 1e-10).log10();
        let s = prev.map_or(db, |p| 0.5 * p + 0.5 * db);
        prev = Some(s);
        run = if s > MIN_SPEECH_DB { run + 1 } else { 0 };
        if run >= MIN_VOICED_RUN {
            return true;
        }
    }
    false
}

/// "Transcribe while listening": a batch recording is cut at a pause of at
/// least CUT_PAUSE_MS that follows at least CUT_MIN_SPEECH_MS of speech since
/// the last cut, so a cut never falls inside speech and pieces are not tiny.
const CUT_MIN_SPEECH_MS: u64 = 2000;
const CUT_PAUSE_MS: u64 = 600;

/// Whether to cut the recording now: `speech_ms` of speech came since the
/// last cut ([`Endpointer::speech_ms_since_cut`]), followed by `silence_ms`
/// of quiet ([`Endpointer::silence_ms`]).
pub fn pause_cut(speech_ms: u64, silence_ms: u64) -> bool {
    speech_ms >= CUT_MIN_SPEECH_MS && silence_ms >= CUT_PAUSE_MS
}

/// A recording is held in RAM until it ends (about 230 MB an hour), so one
/// without speech for this long is stopped and transcribed.
const NO_SPEECH_STOP_MS: u64 = 10 * 60 * 1000;

/// Whether to stop the recording now: `silence_ms` of quiet came since the
/// last speech, or since the start if none ([`Endpointer::silence_ms`]).
pub fn long_silence(silence_ms: u64) -> bool {
    silence_ms >= NO_SPEECH_STOP_MS
}

pub struct Endpointer {
    partial: Vec<f32>,
    /// Smoothed frame energies (dB) of the floor window.
    history: VecDeque<f32>,
    smoothed: Option<f32>,
    voiced_run: u32,
    speech_started: bool,
    frames: u64,
    last_voice_frame: u64,
    /// The first speech frame since the last [`Endpointer::mark_cut`].
    first_voice_since_cut: Option<u64>,
}

impl Endpointer {
    pub fn new() -> Self {
        Endpointer {
            partial: Vec::with_capacity(FRAME),
            history: VecDeque::with_capacity(FLOOR_FRAMES + 1),
            smoothed: None,
            voiced_run: 0,
            speech_started: false,
            frames: 0,
            last_voice_frame: 0,
            first_voice_since_cut: None,
        }
    }

    /// Feeds 16 kHz samples. Returns true when this call detected the start
    /// of speech (only once per endpointer).
    pub fn push(&mut self, samples: &[f32]) -> bool {
        let was_started = self.speech_started;
        let mut rest = samples;
        while !rest.is_empty() {
            let take = (FRAME - self.partial.len()).min(rest.len());
            self.partial.extend_from_slice(&rest[..take]);
            rest = &rest[take..];
            if self.partial.len() == FRAME {
                let energy = self.partial.iter().map(|x| x * x).sum::<f32>() / FRAME as f32;
                self.partial.clear();
                self.frame(10.0 * (energy + 1e-10).log10());
            }
        }
        !was_started && self.speech_started
    }

    fn frame(&mut self, db: f32) {
        self.frames += 1;
        if db < DIGITAL_SILENCE_DB {
            self.voiced_run = 0;
            self.smoothed = None;
            return;
        }
        // Light smoothing so single noisy frames don't decide anything.
        let s = match self.smoothed {
            Some(prev) => 0.5 * prev + 0.5 * db,
            None => db,
        };
        self.smoothed = Some(s);

        let floor = self.floor().unwrap_or(s);
        let voiced = s > floor + SPEECH_DB && s > MIN_SPEECH_DB;
        self.voiced_run = if voiced { self.voiced_run + 1 } else { 0 };
        if self.voiced_run >= MIN_VOICED_RUN {
            self.speech_started = true;
            self.last_voice_frame = self.frames;
            self.first_voice_since_cut.get_or_insert(self.frames);
        }

        self.history.push_back(s);
        if self.history.len() > FLOOR_FRAMES {
            self.history.pop_front();
        }
    }

    fn floor(&self) -> Option<f32> {
        if self.history.is_empty() {
            return None;
        }
        let mut sorted: Vec<f32> = self.history.iter().copied().collect();
        sorted.sort_by(|a, b| a.total_cmp(b));
        let idx = ((sorted.len() - 1) as f32 * FLOOR_PERCENTILE) as usize;
        Some(sorted[idx])
    }

    pub fn speech_started(&self) -> bool {
        self.speech_started
    }

    /// Milliseconds of audio since the last speech (since the start if none).
    pub fn silence_ms(&self) -> u64 {
        (self.frames - self.last_voice_frame) * FRAME as u64 * 1000 / SAMPLE_RATE
    }

    /// The recording was cut here: speech from now on is the next piece.
    pub fn mark_cut(&mut self) {
        self.first_voice_since_cut = None;
    }

    /// Milliseconds from the first to the last speech since the last cut.
    pub fn speech_ms_since_cut(&self) -> u64 {
        self.first_voice_since_cut.map_or(0, |first| {
            (self.last_voice_frame - first) * FRAME as u64 * 1000 / SAMPLE_RATE
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// `ms` of a 200 Hz tone at amplitude `amp`.
    fn tone(ms: usize, amp: f32) -> Vec<f32> {
        (0..ms * 16)
            .map(|i| amp * (i as f32 * 200.0 * std::f32::consts::TAU / 16_000.0).sin())
            .collect()
    }

    #[test]
    fn silence_has_no_speech_energy() {
        assert!(!has_speech_energy(&[]));
        assert!(!has_speech_energy(&vec![0.0; 32_000]));
        // Room hiss near -66 dB.
        assert!(!has_speech_energy(&tone(2000, 0.0007)));
    }

    #[test]
    fn quiet_speech_has_speech_energy() {
        // About -43 dB for 100 ms within 2 s of silence.
        let mut samples = vec![0.0; 16_000];
        samples.extend(tone(100, 0.01));
        samples.extend(vec![0.0; 16_000]);
        assert!(has_speech_energy(&samples));
    }

    #[test]
    fn pause_cut_needs_speech_then_a_pause() {
        assert!(!pause_cut(0, 10_000));
        assert!(!pause_cut(1999, 600));
        assert!(!pause_cut(5000, 599));
        assert!(pause_cut(2000, 600));
        assert!(pause_cut(30_000, 1000));
    }

    #[test]
    fn speech_since_cut_restarts_at_a_cut() {
        let mut ep = Endpointer::new();
        ep.push(&vec![0.0005; 16_000]);
        // Words with short gaps, so the noise floor stays at the room level.
        for _ in 0..7 {
            ep.push(&tone(300, 0.1));
            ep.push(&vec![0.0005; 1600]);
        }
        ep.push(&vec![0.0005; 16_000]);
        assert!(ep.speech_ms_since_cut() >= 2000);
        assert!(ep.silence_ms() >= 600);
        ep.mark_cut();
        assert_eq!(ep.speech_ms_since_cut(), 0);
    }

    #[test]
    fn ten_minutes_without_speech_stop_the_recording() {
        let mut ep = Endpointer::new();
        ep.push(&vec![0.0005; 16_000]);
        for _ in 0..3 {
            ep.push(&tone(300, 0.1));
            ep.push(&vec![0.0005; 1600]);
        }
        // Nine minutes of room noise after the speech, then one more.
        ep.push(&vec![0.0005; 9 * 60 * 16_000]);
        assert!(!long_silence(ep.silence_ms()));
        ep.push(&vec![0.0005; 60 * 16_000]);
        assert!(long_silence(ep.silence_ms()));
        // Speech again restarts the count.
        ep.push(&tone(300, 0.1));
        assert!(!long_silence(ep.silence_ms()));
    }

    #[test]
    fn a_click_is_not_speech() {
        // One loud 20 ms frame: the smoothed level drops under the limit at once.
        let mut samples = vec![0.0; 16_000];
        samples.extend(tone(20, 0.01));
        samples.extend(vec![0.0; 16_000]);
        assert!(!has_speech_energy(&samples));
    }
}
