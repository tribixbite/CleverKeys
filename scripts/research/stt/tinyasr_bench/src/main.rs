//! Benchmark driver for tinyasr (github.com/dkaraush/tinyasr), written for the CleverKeys STT
//! engine comparison (docs/research/2026-12-29-tinyasr-benchmark.md).
//!
//! Two modes, matching the library's two recognition paths:
//!
//! - `file`:   `tinyasr::Transcription`, the full-context pass over a finished recording (batch).
//! - `stream`: `tinyasr::Session`, live audio. Audio is pushed in `--chunk-ms` pieces as fast as the
//!             machine allows; real time is SIMULATED rather than slept: chunk i "arrives" at its
//!             end time a_i, processing starts at max(a_i, previous done) and ends `compute` later.
//!             The lag of a push is its done time minus a_i. This is valid because the session uses
//!             its clock only to time its own re-decodes (session.rs: `gap = 2 x secs`), never to
//!             compare against the audio position.
//!
//! One JSON object per line on `--out`: first a `{"kind":"run",...}` header (settings, load time,
//! RSS), then one `{"kind":"clip",...}` per clip, then `{"kind":"end",...}` with the peak RSS.
//!
//!   tinyasr-bench --asr en.tzf --vad silero_vad.onnx --lang en --mode stream --chunk-ms 100 \
//!       --threads 1 --beam 4 --list clips.tsv --out result.jsonl
//!
//! `clips.tsv`: `<id>\t<path to 16 kHz mono PCM16 WAV>` per line.

use std::fmt::Write as _;
use std::io::Write as _;
use std::time::Instant;

use tinyasr::{Event, Models, Options, Session, Transcription, Word};

/// Command-line settings (see the module doc).
struct Args {
    asr: String,
    vad: String,
    para: Option<String>,
    lang: String,
    mode: String,
    threads: usize,
    beam: usize,
    chunk_ms: usize,
    low_cpu: bool,
    repeat: usize,
    list: String,
    out: String,
}

fn parse_args() -> Args {
    let mut a = Args {
        asr: String::new(),
        vad: String::new(),
        para: None,
        lang: "en".into(),
        mode: "file".into(),
        threads: 1,
        beam: tinyasr::DEFAULT_BEAM,
        chunk_ms: 100,
        low_cpu: false,
        repeat: 1,
        list: String::new(),
        out: String::new(),
    };
    let mut it = std::env::args().skip(1);
    while let Some(k) = it.next() {
        let mut val = || it.next().unwrap_or_else(|| die(&format!("{k}: value missing")));
        match k.as_str() {
            "--asr" => a.asr = val(),
            "--vad" => a.vad = val(),
            "--para" => a.para = Some(val()),
            "--lang" => a.lang = val(),
            "--mode" => a.mode = val(),
            "--threads" => a.threads = num(&val()),
            "--beam" => a.beam = num(&val()),
            "--chunk-ms" => a.chunk_ms = num(&val()),
            "--repeat" => a.repeat = num(&val()),
            "--low-cpu" => a.low_cpu = true,
            "--list" => a.list = val(),
            "--out" => a.out = val(),
            _ => die(&format!("unknown argument {k}")),
        }
    }
    for (name, v) in [("--asr", &a.asr), ("--vad", &a.vad), ("--list", &a.list), ("--out", &a.out)] {
        if v.is_empty() {
            die(&format!("{name} is required"));
        }
    }
    if a.mode != "file" && a.mode != "stream" {
        die("--mode must be file or stream");
    }
    if a.chunk_ms == 0 || a.repeat == 0 {
        die("--chunk-ms and --repeat must be at least 1");
    }
    a
}

fn num(s: &str) -> usize {
    s.parse().unwrap_or_else(|_| die(&format!("not a number: {s}")))
}

fn die(msg: &str) -> ! {
    eprintln!("tinyasr-bench: {msg}");
    std::process::exit(2)
}

/// Reads a RIFF/WAVE file that must be 16 kHz mono PCM16 (what `fetch_librispeech.py` writes);
/// samples scaled to [-1, 1].
fn read_wav(path: &str) -> Vec<f32> {
    let b = std::fs::read(path).unwrap_or_else(|e| die(&format!("{path}: {e}")));
    if b.len() < 12 || &b[0..4] != b"RIFF" || &b[8..12] != b"WAVE" {
        die(&format!("{path}: not a RIFF/WAVE file"));
    }
    let u16_at = |i: usize| u16::from_le_bytes([b[i], b[i + 1]]);
    let u32_at = |i: usize| u32::from_le_bytes([b[i], b[i + 1], b[i + 2], b[i + 3]]);
    let (mut i, mut fmt_ok, mut pcm) = (12usize, false, None);
    while i + 8 <= b.len() {
        let (id, len) = (&b[i..i + 4], u32_at(i + 4) as usize);
        let body = i + 8;
        let end = (body + len).min(b.len());
        if id == b"fmt " && len >= 16 {
            let (format, channels, rate, bits) = (u16_at(body), u16_at(body + 2), u32_at(body + 4), u16_at(body + 14));
            if format != 1 || channels != 1 || rate != tinyasr::SAMPLE_RATE || bits != 16 {
                die(&format!("{path}: need PCM16 mono 16 kHz, got format {format}, {channels} ch, {rate} Hz, {bits} bit"));
            }
            fmt_ok = true;
        } else if id == b"data" {
            pcm = Some(&b[body..end]);
        }
        i = body + len + (len & 1); // chunks are word-aligned
    }
    let pcm = pcm.unwrap_or_else(|| die(&format!("{path}: no data chunk")));
    if !fmt_ok {
        die(&format!("{path}: no fmt chunk"));
    }
    pcm.chunks_exact(2).map(|s| i16::from_le_bytes([s[0], s[1]]) as f32 / 32768.0).collect()
}

/// (VmRSS, VmHWM) of this process in kB, from /proc/self/status.
fn rss_kb() -> (u64, u64) {
    let s = std::fs::read_to_string("/proc/self/status").unwrap_or_default();
    let field = |name: &str| {
        s.lines()
            .find(|l| l.starts_with(name))
            .and_then(|l| l.split_whitespace().nth(1))
            .and_then(|v| v.parse().ok())
            .unwrap_or(0)
    };
    (field("VmRSS:"), field("VmHWM:"))
}

/// JSON string literal of `s`.
fn js(s: &str) -> String {
    let mut o = String::with_capacity(s.len() + 2);
    o.push('"');
    for c in s.chars() {
        match c {
            '"' => o.push_str("\\\""),
            '\\' => o.push_str("\\\\"),
            '\n' => o.push_str("\\n"),
            '\r' => o.push_str("\\r"),
            '\t' => o.push_str("\\t"),
            c if (c as u32) < 0x20 => {
                let _ = write!(o, "\\u{:04x}", c as u32);
            }
            c => o.push(c),
        }
    }
    o.push('"');
    o
}

/// The text of `words`: a space before every word that is not written joined to the one before it.
fn text_of(words: &[Word]) -> String {
    let mut o = String::new();
    for w in words {
        if !o.is_empty() && !w.join {
            o.push(' ');
        }
        o.push_str(&w.text);
    }
    o
}

fn ms(secs: f64) -> f64 {
    (secs * 1e5).round() / 100.0
}

/// The `q` quantile (0..1) of `v` by nearest rank; 0 when empty.
fn quantile(v: &[f64], q: f64) -> f64 {
    if v.is_empty() {
        return 0.0;
    }
    let mut s = v.to_vec();
    s.sort_by(|a, b| a.total_cmp(b));
    s[((s.len() - 1) as f64 * q).round() as usize]
}

/// Batch: the whole clip through the full-context pass; the fastest of `repeat` runs.
fn run_file(m: &Models, a: &Args, id: &str, pcm: &[f32]) -> String {
    let (mut best, mut text, mut pieces) = (f64::MAX, String::new(), 0usize);
    for _ in 0..a.repeat {
        let t = Instant::now();
        let mut tr = Transcription::new(m, &a.lang, a.beam).unwrap_or_else(|e| die(&e));
        tr.push(pcm);
        tr.finish();
        let mut words: Vec<Word> = Vec::new();
        let mut n = 0;
        for piece in &mut tr {
            n += 1;
            words.extend(piece);
        }
        let secs = t.elapsed().as_secs_f64();
        if secs < best {
            best = secs;
        }
        text = text_of(&words);
        pieces = n;
    }
    let audio = pcm.len() as f64 / tinyasr::SAMPLE_RATE as f64;
    format!(
        "{{\"kind\":\"clip\",\"id\":{},\"seconds\":{:.3},\"text\":{},\"total_ms\":{},\"rtf\":{:.5},\"pieces\":{}}}",
        js(id),
        audio,
        js(&text),
        ms(best),
        best / audio,
        pieces
    )
}

/// Live: `chunk_ms` pushes with simulated real-time arrival (module doc).
fn run_stream(m: &Models, a: &Args, id: &str, pcm: &[f32]) -> String {
    let sr = tinyasr::SAMPLE_RATE as f64;
    let step = tinyasr::SAMPLE_RATE as usize * a.chunk_ms / 1000;
    let opt = Options { beam: a.beam, low_cpu: a.low_cpu, ..Default::default() };
    let mut s = Session::new(m, &a.lang, opt).unwrap_or_else(|e| die(&e));

    let mut committed: Vec<Word> = Vec::new();
    let (mut open, mut tail): (Vec<Word>, Vec<Word>) = (Vec::new(), Vec::new());
    let mut shown: Vec<String> = Vec::new(); // the words on screen after the previous event batch
    let mut push_secs: Vec<f64> = Vec::new();
    let (mut done, mut max_lag, mut lag_sum) = (0.0f64, 0.0f64, 0.0f64);
    let mut first_text_at: Option<f64> = None; // simulated wall time of the first non-empty display
    let (mut updates, mut retracted, mut eou) = (0usize, 0usize, 0usize);

    // Applies a batch of events to the display state and counts what the user would see change.
    let mut apply = |events: Vec<Event>, now: f64, committed: &mut Vec<Word>, open: &mut Vec<Word>, tail: &mut Vec<Word>| {
        if events.is_empty() {
            return;
        }
        for e in events {
            match e {
                Event::Commit(ws) => committed.extend(ws),
                Event::Replace(ws) => *committed = ws,
                Event::Partial { open: o, tail: t } => {
                    *open = o;
                    *tail = t;
                }
                Event::Eou { .. } => eou += 1,
            }
        }
        let cur: Vec<String> = committed.iter().chain(open.iter()).chain(tail.iter()).map(|w| w.text.clone()).collect();
        if cur != shown {
            updates += 1;
            let same = shown.iter().zip(cur.iter()).take_while(|(x, y)| x == y).count();
            retracted += shown.len() - same; // words that were on screen and changed or vanished
            if first_text_at.is_none() && !cur.is_empty() {
                first_text_at = Some(now);
            }
            shown = cur;
        }
    };

    let mut at = 0usize;
    while at < pcm.len() {
        let end = (at + step).min(pcm.len());
        let arrival = end as f64 / sr;
        let t = Instant::now();
        let events = s.push(&pcm[at..end]);
        let secs = t.elapsed().as_secs_f64();
        done = done.max(arrival) + secs;
        let lag = done - arrival;
        max_lag = max_lag.max(lag);
        lag_sum += lag;
        push_secs.push(secs);
        apply(events, done, &mut committed, &mut open, &mut tail);
        at = end;
    }
    let audio = pcm.len() as f64 / sr;
    let t = Instant::now();
    let events = s.finish();
    let finish_secs = t.elapsed().as_secs_f64();
    // the user stops at `audio`; the final text is on screen once the backlog and finish() are done
    let final_at = done.max(audio) + finish_secs;
    open.clear();
    tail.clear();
    apply(events, final_at, &mut committed, &mut open, &mut tail);

    let total: f64 = push_secs.iter().sum::<f64>() + finish_secs;
    format!(
        "{{\"kind\":\"clip\",\"id\":{},\"seconds\":{:.3},\"text\":{},\"pushes\":{},\"push_ms_median\":{},\"push_ms_p95\":{},\"push_ms_max\":{},\"push_ms_sum\":{},\"finish_ms\":{},\"final_after_stop_ms\":{},\"lag_ms_max\":{},\"lag_ms_mean\":{},\"first_text_s\":{},\"updates\":{},\"retracted_words\":{},\"eou_events\":{},\"total_ms\":{},\"rtf\":{:.5}}}",
        js(id),
        audio,
        js(&text_of(&committed)),
        push_secs.len(),
        ms(quantile(&push_secs, 0.5)),
        ms(quantile(&push_secs, 0.95)),
        ms(quantile(&push_secs, 1.0)),
        ms(push_secs.iter().sum()),
        ms(finish_secs),
        ms(final_at - audio),
        ms(max_lag),
        ms(lag_sum / push_secs.len().max(1) as f64),
        first_text_at.map_or("null".to_string(), |v| format!("{v:.3}")),
        updates,
        retracted,
        eou,
        ms(total),
        total / audio
    )
}

fn main() {
    let a = parse_args();
    let list = std::fs::read_to_string(&a.list).unwrap_or_else(|e| die(&format!("{}: {e}", a.list)));
    let clips: Vec<(&str, &str)> = list
        .lines()
        .filter(|l| !l.trim().is_empty())
        .map(|l| l.split_once('\t').unwrap_or_else(|| die(&format!("{}: expected <id>\\t<wav>: {l}", a.list))))
        .collect();

    let (rss0, _) = rss_kb();
    let t = Instant::now();
    let mut m = Models::load_file(&a.asr, &a.vad).unwrap_or_else(|e| die(e));
    if let Some(p) = &a.para {
        m.set_para_file(Some(std::path::Path::new(p))).unwrap_or_else(|e| die(e));
    }
    m.set_threads(a.threads);
    let load_secs = t.elapsed().as_secs_f64();
    let (rss1, _) = rss_kb();

    let mut out = std::fs::File::create(&a.out).unwrap_or_else(|e| die(&format!("{}: {e}", a.out)));
    let line = format!(
        "{{\"kind\":\"run\",\"tinyasr_version\":{},\"asr\":{},\"langs\":{},\"lang\":{},\"mode\":{},\"threads\":{},\"beam\":{},\"chunk_ms\":{},\"low_cpu\":{},\"para\":{},\"repeat\":{},\"model_chunk_ms\":{},\"load_ms\":{},\"rss_before_load_kb\":{},\"rss_after_load_kb\":{}}}",
        tinyasr::version(),
        js(&a.asr),
        js(&m.langs().join(",")),
        js(&a.lang),
        js(&a.mode),
        a.threads,
        a.beam,
        a.chunk_ms,
        a.low_cpu,
        a.para.is_some(),
        a.repeat,
        m.chunk_ms(),
        ms(load_secs),
        rss0,
        rss1
    );
    writeln!(out, "{line}").unwrap_or_else(|e| die(&e.to_string()));

    for (id, wav) in clips {
        let pcm = read_wav(wav);
        let line = if a.mode == "file" { run_file(&m, &a, id, &pcm) } else { run_stream(&m, &a, id, &pcm) };
        writeln!(out, "{line}").unwrap_or_else(|e| die(&e.to_string()));
    }
    let (rss2, hwm) = rss_kb();
    writeln!(out, "{{\"kind\":\"end\",\"rss_end_kb\":{rss2},\"rss_peak_kb\":{hwm}}}").unwrap_or_else(|e| die(&e.to_string()));
}
