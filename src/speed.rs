//! The device speed score (`MainActivity.speedScoreNative`): a fixed matrix
//! product run with the engine's own ggml kernels. One warm-up product, then
//! 3 timed runs that each repeat the product for about 0.3 s; the score is
//! the giga multiply-adds per second of the best run.
//!
//! The Rust bindings of transcribe-cpp declare no ggml function, so the few
//! used here are declared by hand from the headers of the bundled ggml 0.26.0
//! (transcribe-cpp-sys 0.4.0; Cargo.toml pins transcribe-cpp to 0.4.0). ggml
//! aborts the process on an internal error, which cannot be caught: each
//! declaration follows the header line cited next to it, the shapes are
//! fixed, and the memory of the contexts is allocated here, with room to
//! spare, so that low memory is an error instead of an abort in ggml.

use std::alloc::{self, Layout};
use std::ffi::{c_int, c_void};
use std::marker::PhantomData;
use std::ptr;
use std::sync::Mutex;
use std::time::{Duration, Instant};

use jni::objects::JClass;
use jni::sys::jfloat;
use jni::JNIEnv;

use crate::engine;

/// struct ggml_context (opaque), only used behind pointers.
#[repr(C)]
struct GgmlContext {
    _opaque: [u8; 0],
}

/// struct ggml_tensor (opaque here), only used behind pointers.
#[repr(C)]
struct GgmlTensor {
    _opaque: [u8; 0],
}

/// struct ggml_cgraph (opaque), only used behind pointers.
#[repr(C)]
struct GgmlCgraph {
    _opaque: [u8; 0],
}

/// struct ggml_init_params, ggml.h:677-681, passed by value.
#[repr(C)]
struct GgmlInitParams {
    /// size_t mem_size
    mem_size: usize,
    /// void * mem_buffer
    mem_buffer: *mut c_void,
    /// bool no_alloc
    no_alloc: bool,
}

/// enum ggml_type (a C int): GGML_TYPE_F32 = 0, ggml.h:390.
const GGML_TYPE_F32: c_int = 0;
/// enum ggml_type: GGML_TYPE_Q8_0 = 8, ggml.h:398.
const GGML_TYPE_Q8_0: c_int = 8;
/// enum ggml_status (a C int): GGML_STATUS_SUCCESS = 0, ggml.h:361.
const GGML_STATUS_SUCCESS: c_int = 0;

extern "C" {
    /// ggml.h:823 struct ggml_context * ggml_init(struct ggml_init_params params);
    fn ggml_init(params: GgmlInitParams) -> *mut GgmlContext;
    /// ggml.h:825 void ggml_free(struct ggml_context * ctx);
    fn ggml_free(ctx: *mut GgmlContext);
    /// ggml.h:847-851 struct ggml_tensor * ggml_new_tensor_2d(struct ggml_context * ctx,
    /// enum ggml_type type, int64_t ne0, int64_t ne1);
    fn ggml_new_tensor_2d(
        ctx: *mut GgmlContext,
        type_: c_int,
        ne0: i64,
        ne1: i64,
    ) -> *mut GgmlTensor;
    /// ggml.h:884 void * ggml_get_data(const struct ggml_tensor * tensor);
    fn ggml_get_data(tensor: *const GgmlTensor) -> *mut c_void;
    /// ggml.h:1482-1485 struct ggml_tensor * ggml_mul_mat(struct ggml_context * ctx,
    /// struct ggml_tensor * a, struct ggml_tensor * b);
    fn ggml_mul_mat(
        ctx: *mut GgmlContext,
        a: *mut GgmlTensor,
        b: *mut GgmlTensor,
    ) -> *mut GgmlTensor;
    /// ggml.h:2873-2875 void ggml_build_forward_expand(struct ggml_cgraph * cgraph,
    /// struct ggml_tensor * tensor);
    fn ggml_build_forward_expand(cgraph: *mut GgmlCgraph, tensor: *mut GgmlTensor);
    /// ggml.h:2889 struct ggml_cgraph * ggml_new_graph(struct ggml_context * ctx);
    fn ggml_new_graph(ctx: *mut GgmlContext) -> *mut GgmlCgraph;
    /// ggml.h:2946-2953 size_t ggml_quantize_chunk(enum ggml_type type, const float * src,
    /// void * dst, int64_t start, int64_t nrows, int64_t n_per_row, const float * imatrix);
    fn ggml_quantize_chunk(
        type_: c_int,
        src: *const f32,
        dst: *mut c_void,
        start: i64,
        nrows: i64,
        n_per_row: i64,
        imatrix: *const f32,
    ) -> usize;
    /// ggml-cpu.h:74 enum ggml_status ggml_graph_compute_with_ctx(struct ggml_context * ctx,
    /// struct ggml_cgraph * cgraph, int n_threads);
    fn ggml_graph_compute_with_ctx(
        ctx: *mut GgmlContext,
        cgraph: *mut GgmlCgraph,
        n_threads: c_int,
    ) -> c_int;
}

/// The product: a Q8_0 matrix of ROWS rows of K values times COLS f32
/// vectors of K values.
const K: i64 = 4096;
const ROWS: i64 = 4096;
const COLS: i64 = 32;
/// Multiply-adds of one product.
const MACS: f64 = (K * ROWS * COLS) as f64;
/// Bytes of a Q8_0 row: blocks of 32 values in 34 bytes (block_q8_0,
/// ggml-common.h:251-256). Checked against ggml before use.
const Q8_ROW_BYTES: usize = K as usize / 32 * 34;
/// Room for the graph (about 83 kB with its default size), the object
/// headers and their alignment, many times over: ggml aborts when a context
/// is too small.
const SLACK: usize = 1 << 20;
/// The matrix, the vectors, the product, and the graph.
const DATA_BYTES: usize =
    ROWS as usize * Q8_ROW_BYTES + (K * COLS + ROWS * COLS) as usize * 4 + SLACK;
/// The work buffer that ggml_graph_compute_with_ctx takes from its context
/// for each product: the vectors converted to Q8_0 and a cache line per
/// thread (ggml_graph_plan, ggml-cpu.c:2918-2927 and :3086).
const WORK_BYTES: usize = COLS as usize * Q8_ROW_BYTES + SLACK;
/// Alignment of the memory of a context, as in ggml_aligned_malloc.
const ALIGN: usize = 64;
const RUNS: usize = 3;
const RUN_TIME: Duration = Duration::from_millis(300);

/// Held by a measurement: a second call waits instead of running beside it.
static ONE_RUN: Mutex<()> = Mutex::new(());

/// Measures the speed score of this device in about 1 s (call it off the
/// main thread): giga multiply-adds per second, or -1 when it failed.
#[no_mangle]
pub unsafe extern "system" fn Java_com_ionecho_privatevoicekeyboard_MainActivity_speedScoreNative(
    _env: JNIEnv,
    _class: JClass,
) -> jfloat {
    android_logger::init_once(
        android_logger::Config::default().with_max_level(log::LevelFilter::Info),
    );
    let _one = ONE_RUN
        .lock()
        .unwrap_or_else(|poisoned| poisoned.into_inner());
    match std::panic::catch_unwind(measure) {
        Ok(Ok(score)) => {
            log::info!("speed score {:.1}", score);
            score
        }
        Ok(Err(e)) => {
            log::warn!("speed score failed: {}", e);
            -1.0
        }
        Err(_) => {
            log::warn!("speed score failed unexpectedly");
            -1.0
        }
    }
}

fn measure() -> Result<f32, String> {
    engine::check_cpu_features()?;
    let threads = engine::performance_core_count();
    let mut data = Memory::new(DATA_BYTES)?;
    let mut work = Memory::new(WORK_BYTES)?;
    let ctx = Context::new(&mut data)?;

    // Values in [-1, 1]: one row of the matrix, quantized once and copied to
    // the other rows, and each vector.
    let values: Vec<f32> = (0..K).map(|i| (i % 255) as f32 / 127.0 - 1.0).collect();
    let graph = unsafe {
        let a = ggml_new_tensor_2d(ctx.0, GGML_TYPE_Q8_0, K, ROWS);
        let b = ggml_new_tensor_2d(ctx.0, GGML_TYPE_F32, K, COLS);
        let a_data = ggml_get_data(a).cast::<u8>();
        let b_data = ggml_get_data(b).cast::<u8>();
        if a_data.is_null() || b_data.is_null() {
            return Err("no tensor data".to_string());
        }
        let row = ggml_quantize_chunk(
            GGML_TYPE_Q8_0,
            values.as_ptr(),
            a_data.cast(),
            0,
            1,
            K,
            ptr::null(),
        );
        // A row of another size would make the copies below miss the matrix.
        if row != Q8_ROW_BYTES {
            return Err(format!("a Q8_0 row has {} bytes", row));
        }
        for r in 1..ROWS as usize {
            ptr::copy_nonoverlapping(a_data, a_data.add(r * Q8_ROW_BYTES), Q8_ROW_BYTES);
        }
        let vector = K as usize * 4;
        for c in 0..COLS as usize {
            ptr::copy_nonoverlapping(values.as_ptr().cast::<u8>(), b_data.add(c * vector), vector);
        }
        let graph = ggml_new_graph(ctx.0);
        ggml_build_forward_expand(graph, ggml_mul_mat(ctx.0, a, b));
        graph
    };

    // Each product takes its work buffer from a new context on `work`.
    let mut product = || -> Result<(), String> {
        let work_ctx = Context::new(&mut work)?;
        match unsafe { ggml_graph_compute_with_ctx(work_ctx.0, graph, threads) } {
            GGML_STATUS_SUCCESS => Ok(()),
            status => Err(format!("ggml status {}", status)),
        }
    };
    product()?;
    let mut best: f64 = 0.0;
    for _ in 0..RUNS {
        let started = Instant::now();
        let mut products = 0u32;
        loop {
            product()?;
            products += 1;
            if started.elapsed() >= RUN_TIME {
                break;
            }
        }
        best = best.max(f64::from(products) * MACS / started.elapsed().as_secs_f64());
    }
    Ok((best / 1e9) as f32)
}

/// Memory for one ggml context at a time, freed on drop.
struct Memory {
    ptr: *mut u8,
    layout: Layout,
}

impl Memory {
    fn new(size: usize) -> Result<Memory, String> {
        let layout = Layout::from_size_align(size, ALIGN).map_err(|e| e.to_string())?;
        // SAFETY: the layout has a size above 0.
        let ptr = unsafe { alloc::alloc(layout) };
        if ptr.is_null() {
            return Err(format!("no memory for {} bytes", size));
        }
        Ok(Memory { ptr, layout })
    }
}

impl Drop for Memory {
    fn drop(&mut self) {
        // SAFETY: allocated in Memory::new with this layout.
        unsafe { alloc::dealloc(self.ptr, self.layout) }
    }
}

/// A ggml context on a [`Memory`] it borrows; freed on drop.
struct Context<'a>(*mut GgmlContext, PhantomData<&'a mut Memory>);

impl<'a> Context<'a> {
    fn new(memory: &'a mut Memory) -> Result<Context<'a>, String> {
        let params = GgmlInitParams {
            mem_size: memory.layout.size(),
            mem_buffer: memory.ptr.cast(),
            no_alloc: false,
        };
        // SAFETY: the buffer is ALIGN-aligned (ggml needs 16) and lives as
        // long as the context; ggml does not free a buffer it did not
        // allocate.
        let ctx = unsafe { ggml_init(params) };
        if ctx.is_null() {
            return Err("ggml_init failed".to_string());
        }
        Ok(Context(ctx, PhantomData))
    }
}

impl Drop for Context<'_> {
    fn drop(&mut self) {
        // SAFETY: created by ggml_init and freed only here.
        unsafe { ggml_free(self.0) }
    }
}
