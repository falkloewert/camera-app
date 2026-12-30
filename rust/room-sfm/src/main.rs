use std::env;
use std::path::PathBuf;

fn main() {
    let args: Vec<String> = env::args().collect();
    if args.len() < 3 {
        eprintln!("Usage: room-sfm <input_capture_dir> <output_refined_dir>");
        std::process::exit(2);
    }
    let in_dir = PathBuf::from(&args[1]);
    let out_dir = PathBuf::from(&args[2]);
    match room_sfm::refine_capture_package(&in_dir, &out_dir) {
        Ok(r) => {
            println!(
                "[room-sfm] frames={} kp={} pairs={}/{} landmarks={} obs={} (>5m: {}, maxDepth={:.2}m)",
                r.frames,
                r.keypoints,
                r.verified_pairs,
                r.candidate_pairs,
                r.landmarks,
                r.observations,
                r.landmarks_over_5m,
                r.max_landmark_depth_m
            );
            println!(
                "[room-sfm] reproj: BEFORE med={:.2}px mean={:.2}px -> AFTER med={:.2}px mean={:.2}px",
                r.before_median_px, r.before_mean_px, r.after_median_px, r.after_mean_px
            );
            println!(
                "[room-sfm] pose delta: pos med={:.2}cm max={:.2}cm | rot med={:.2}deg max={:.2}deg",
                r.pos_correction_median_cm,
                r.pos_correction_max_cm,
                r.rot_correction_median_deg,
                r.rot_correction_max_deg,
            );
            println!(
                "[room-sfm] intrinsics: focal={:+.2}% k1={:.4} k2={:.4} | exposure gain=[{:.2}, {:.2}] | {:.2}s",
                r.focal_scale_pct,
                r.k1,
                r.k2,
                r.exposure_gain_min,
                r.exposure_gain_max,
                r.elapsed_secs
            );
        }
        Err(e) => {
            eprintln!("[room-sfm] error: {e}");
            std::process::exit(1);
        }
    }
}
