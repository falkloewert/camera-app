//! Tiny work sharing on scoped threads. The stitcher needs nothing more than "do n things".

use std::sync::atomic::{AtomicUsize, Ordering};
use std::thread;

use crate::StitchError;

/// Leaves cores for the camera, which keeps running while a panorama is stitched.
pub(crate) fn threads() -> usize {
    thread::available_parallelism().map_or(2, |n| (n.get() * 2 / 3).clamp(1, 5))
}

pub(crate) fn map_parallel<T: Send>(
    count: usize,
    work: impl Fn(usize) -> Result<T, StitchError> + Sync,
) -> Result<Vec<T>, StitchError> {
    map_parallel_on(threads(), count, work)
}

/// Results in index order. The first error wins and stops the remaining work.
pub(crate) fn map_parallel_on<T: Send>(
    workers: usize,
    count: usize,
    work: impl Fn(usize) -> Result<T, StitchError> + Sync,
) -> Result<Vec<T>, StitchError> {
    let next = AtomicUsize::new(0);
    let run = || {
        let mut done = Vec::new();
        loop {
            let i = next.fetch_add(1, Ordering::Relaxed);
            if i >= count {
                return Ok(done);
            }
            match work(i) {
                Ok(value) => done.push((i, value)),
                Err(e) => {
                    next.store(count, Ordering::Relaxed);
                    return Err(e);
                }
            }
        }
    };
    let workers = workers.clamp(1, count.max(1));
    let mut all = if workers == 1 {
        run()?
    } else {
        thread::scope(|scope| {
            let handles: Vec<_> = (0..workers).map(|_| scope.spawn(run)).collect();
            let mut all = Vec::with_capacity(count);
            let mut failed = None;
            for handle in handles {
                match handle.join() {
                    Ok(Ok(part)) => all.extend(part),
                    Ok(Err(e)) => failed = failed.or(Some(e)),
                    Err(panic) => std::panic::resume_unwind(panic),
                }
            }
            failed.map_or(Ok(all), Err)
        })?
    };
    all.sort_by_key(|(i, _)| *i);
    Ok(all.into_iter().map(|(_, value)| value).collect())
}
