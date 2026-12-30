//! No separate history. Read successful runs from the rooms that are still here.
use crate::jobs::{JobState, JobStatus};
use crate::rooms::Room;
use std::collections::VecDeque;
use std::time::Instant;

fn steps(preset: &str) -> f32 {
    match preset {
        "MAXIMUM" => 30000.,
        "MEDIUM" => 15000.,
        _ => 4500.,
    }
}

pub struct History(Vec<(u64, u32, String, [f32; 4])>);

impl History {
    pub fn from_rooms(rooms: &[Room]) -> Self {
        let mut rows = vec![];
        for room in rooms {
            for run in &room.runs {
                if run.state == JobState::Done && run.stage_secs[2] > 0. && room.photos > 0 {
                    rows.push((
                        run.finished_at,
                        room.photos,
                        run.preset.clone().unwrap_or_else(|| "FULL".into()),
                        run.stage_secs,
                    ));
                }
            }
        }
        rows.sort_by_key(|r| std::cmp::Reverse(r.0));
        Self(rows)
    }

    pub fn duration(&self, preset: &str, photos: u32) -> Option<[f32; 4]> {
        // Matching image pairs grows roughly quadratically. Training has a fixed step count.
        let matching = self.0.iter().any(|r| r.2 == preset);
        let mut samples = [vec![], vec![], vec![], vec![]];
        for (_, n, p, s) in self.0.iter().filter(|r| !matching || r.2 == preset).take(5) {
            samples[0].push(1. + (s[0] - 1.).max(0.) * (photos as f32 / *n as f32).powi(2));
            samples[1].push(s[1]);
            samples[2].push(s[2] * steps(preset) / steps(p));
            samples[3].push(s[3]);
        }
        if samples[0].is_empty() {
            return None;
        }
        Some(samples.map(|mut v| {
            v.sort_by(f32::total_cmp);
            (v[v.len() / 2] + v[(v.len() - 1) / 2]) * 0.5
        }))
    }
}

#[derive(Default)]
pub struct Pace(VecDeque<(Instant, u32)>);

impl Pace {
    pub fn record(&mut self, now: Instant, step: u32) {
        self.0.push_back((now, step));
        while self.0.len() > 2 && now.duration_since(self.0[0].0).as_secs_f32() > 14. {
            self.0.pop_front();
        }
    }

    pub fn remaining(&self, job: &JobStatus, times: [f32; 4], elapsed: f32) -> f32 {
        let stage = job.stage.saturating_sub(1) as usize;
        let mut remaining =
            (times[stage] - elapsed).max(0.) + times[stage + 1..].iter().sum::<f32>();
        if let (3, Some(&(start, a)), Some(&(end, b))) = (job.stage, self.0.front(), self.0.back())
        {
            let dt = end.duration_since(start).as_secs_f32();
            if b > a && job.total_steps >= b && dt >= 2. {
                // A short rolling window follows the growing splat count. Early steps are
                // unusually cheap, so fade out the previous run's prediction by halfway.
                let fraction = b as f32 / job.total_steps as f32;
                // Allow for growth and the final export between the last reported
                // step and the saving stage. Express the tail in steps, not PC seconds.
                let (growth, export) = if job.preset == "MAXIMUM" {
                    (1.08, 110.)
                } else {
                    (1.03, 50.)
                };
                let live = dt / (b - a) as f32 * ((job.total_steps - b) as f32 * growth + export)
                    + times[3];
                remaining += (live - remaining) * (2. * fraction).min(1.);
            }
        }
        remaining.max(1.)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn current_speed_replaces_history_and_discards_early_fast_steps() {
        let start = Instant::now();
        let mut pace = Pace::default();
        for (t, step) in [(0, 0), (20, 6000), (30, 7500)] {
            pace.record(start + std::time::Duration::from_secs(t), step);
        }
        let job: JobStatus = serde_json::from_str(
            r#"{"stamp":"test","preset":"MEDIUM","state":"running","stage":3,"step":7500,"total_steps":15000,"splats":1}"#
        ).unwrap();
        let remaining = pace.remaining(&job, [1., 1., 200., 0.], 30.);
        assert!((51.0..53.0).contains(&remaining));
    }

    #[test]
    fn history_is_optional_and_prefers_recent_matching_runs() {
        let mut h = History(vec![]);
        assert!(h.duration("FULL", 150).is_none());
        h.0.push((2, 150, "FULL".into(), [11., 1., 30., 0.]));
        assert_eq!(h.duration("MEDIUM", 300).unwrap(), [41., 1., 100., 0.]);
        h.0.push((1, 150, "MEDIUM".into(), [10., 1., 157., 0.]));
        assert_eq!(h.duration("MEDIUM", 150).unwrap()[2], 157.);
    }
}
