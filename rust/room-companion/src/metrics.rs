use serde::{Deserialize, Serialize};
use std::fs;
use std::path::{Path, PathBuf};

/// One reading while a room develops. A value the computer does not expose stays `None`.
#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
pub struct Sample {
    /// Seconds since the run started.
    pub t: u32,
    /// Graphics card load in percent.
    pub gpu: Option<u8>,
    /// Graphics card temperature in °C.
    pub temp: Option<u8>,
    /// Processor load in percent.
    pub cpu: Option<u8>,
}

/// Reads load and temperature from Linux sysfs and procfs.
// ponytail: GPU values only from drivers with `gpu_busy_percent` (amdgpu), add NVIDIA when someone develops on one.
pub struct Meter {
    gpu_busy: Option<PathBuf>,
    gpu_temp: Option<PathBuf>,
    last_cpu: Option<(u64, u64)>,
}

impl Default for Meter {
    fn default() -> Self {
        Self::new()
    }
}

impl Meter {
    pub fn new() -> Self {
        let card = main_graphics_card(Path::new("/sys/class/drm"));
        Self {
            gpu_busy: card.as_ref().map(|c| c.join("gpu_busy_percent")),
            gpu_temp: card.as_deref().and_then(edge_temperature),
            last_cpu: read_cpu(),
        }
    }

    pub fn sample(&mut self, t: u32) -> Sample {
        let now = read_cpu();
        let cpu = match (self.last_cpu, now) {
            (Some(before), Some(after)) => cpu_percent(before, after),
            _ => None,
        };
        self.last_cpu = now;
        Sample {
            t,
            gpu: self
                .gpu_busy
                .as_deref()
                .and_then(read_number)
                .map(|v| v.min(100) as u8),
            temp: self
                .gpu_temp
                .as_deref()
                .and_then(read_number)
                .map(|v| (v / 1000).min(255) as u8),
            cpu,
        }
    }
}

fn read_number(path: &Path) -> Option<u64> {
    fs::read_to_string(path).ok()?.trim().parse().ok()
}

/// The card with the most memory, so an integrated GPU does not hide the one doing the work.
fn main_graphics_card(drm: &Path) -> Option<PathBuf> {
    fs::read_dir(drm)
        .ok()?
        .flatten()
        .map(|e| e.path().join("device"))
        .filter(|d| d.join("gpu_busy_percent").exists())
        .max_by_key(|d| read_number(&d.join("mem_info_vram_total")).unwrap_or(0))
}

fn edge_temperature(card: &Path) -> Option<PathBuf> {
    fs::read_dir(card.join("hwmon"))
        .ok()?
        .flatten()
        .map(|e| e.path().join("temp1_input"))
        .find(|p| p.exists())
}

fn read_cpu() -> Option<(u64, u64)> {
    parse_cpu(&fs::read_to_string("/proc/stat").ok()?)
}

/// Returns (busy, total) ticks from the summary line of `/proc/stat`.
fn parse_cpu(stat: &str) -> Option<(u64, u64)> {
    let line = stat.lines().next()?.strip_prefix("cpu ")?;
    // guest and guest_nice (fields 9 and 10) are already part of user and nice.
    let ticks: Vec<u64> = line
        .split_whitespace()
        .take(8)
        .map_while(|v| v.parse().ok())
        .collect();
    let idle = ticks.get(3)? + ticks.get(4)?;
    let total: u64 = ticks.iter().sum();
    Some((total - idle, total))
}

fn cpu_percent(before: (u64, u64), after: (u64, u64)) -> Option<u8> {
    let total = after.1.checked_sub(before.1).filter(|&t| t > 0)?;
    let busy = after.0.saturating_sub(before.0).min(total);
    Some((busy * 100 / total) as u8)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn cpu_load_comes_from_the_difference_between_two_readings() {
        let before = parse_cpu("cpu  100 0 100 700 100 0 0 0 0 0\ncpu0 1 2 3").unwrap();
        let after = parse_cpu("cpu  160 0 115 715 110 0 0 0 0 0").unwrap();
        assert_eq!(before, (200, 1000));
        assert_eq!(cpu_percent(before, after), Some(75));
        assert_eq!(cpu_percent(after, after), None);
        assert_eq!(parse_cpu("intr 5"), None);
    }

    #[test]
    fn picks_the_card_with_most_memory() {
        let root = std::env::temp_dir().join(format!(
            "room-companion-drm-{}",
            crate::auth::random_hex(6).unwrap()
        ));
        for (card, memory) in [("card0", "512"), ("card1", "17095983104")] {
            let device = root.join(card).join("device");
            fs::create_dir_all(&device).unwrap();
            fs::write(device.join("gpu_busy_percent"), "42\n").unwrap();
            fs::write(device.join("mem_info_vram_total"), memory).unwrap();
        }
        fs::create_dir_all(root.join("card1-DP-1")).unwrap();
        assert_eq!(
            main_graphics_card(&root),
            Some(root.join("card1").join("device"))
        );
        fs::remove_dir_all(&root).unwrap();
    }
}
