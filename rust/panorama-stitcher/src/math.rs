//! 3D spherical geometry, camera rotation matrices, and panorama projections.
//!
//! World coordinate system (right-handed):
//! - `+Z`: forward (yaw = 0°, pitch = 0°, center of equirectangular canvas)
//! - `+X`: right (yaw = +90°, pitch = 0°)
//! - `+Y`: up / zenith (pitch = +90°)
//!
//! Camera-local coordinate system:
//! - `+x_c`: right in the image plane
//! - `+y_c`: up in the image plane (opposite to image row `py` which increases downward)
//! - `+z_c`: optical axis forward

use std::f64::consts::{FRAC_PI_2, PI, TAU};

/// A 3D vector in double precision for distortion-free spherical projection math.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Vec3 {
    pub x: f64,
    pub y: f64,
    pub z: f64,
}

impl Vec3 {
    #[inline]
    pub const fn new(x: f64, y: f64, z: f64) -> Self {
        Self { x, y, z }
    }

    #[inline]
    pub fn dot(self, other: Self) -> f64 {
        self.x * other.x + self.y * other.y + self.z * other.z
    }

    #[inline]
    pub fn norm(self) -> f64 {
        self.dot(self).sqrt()
    }

    #[inline]
    pub fn minus(self, other: Self) -> Self {
        Self::new(self.x - other.x, self.y - other.y, self.z - other.z)
    }

    #[inline]
    pub fn cross(self, other: Self) -> Self {
        Self::new(
            self.y * other.z - self.z * other.y,
            self.z * other.x - self.x * other.z,
            self.x * other.y - self.y * other.x,
        )
    }

    #[inline]
    pub fn normalized(self) -> Self {
        let len = self.norm();
        if len > 1e-12 {
            Self::new(self.x / len, self.y / len, self.z / len)
        } else {
            Self::new(0.0, 0.0, 1.0)
        }
    }
}

/// A 3x3 row-major rotation matrix.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Mat3 {
    pub m: [[f64; 3]; 3],
}

impl Mat3 {
    #[inline]
    pub fn mul_vec(self, v: Vec3) -> Vec3 {
        Vec3::new(
            self.m[0][0] * v.x + self.m[0][1] * v.y + self.m[0][2] * v.z,
            self.m[1][0] * v.x + self.m[1][1] * v.y + self.m[1][2] * v.z,
            self.m[2][0] * v.x + self.m[2][1] * v.y + self.m[2][2] * v.z,
        )
    }

    /// Multiply by the transpose (`self^T * v`), i.e. inverse rotation for orthonormal matrices.
    #[inline]
    pub fn mul_transpose_vec(self, v: Vec3) -> Vec3 {
        Vec3::new(
            self.m[0][0] * v.x + self.m[1][0] * v.y + self.m[2][0] * v.z,
            self.m[0][1] * v.x + self.m[1][1] * v.y + self.m[2][1] * v.z,
            self.m[0][2] * v.x + self.m[1][2] * v.y + self.m[2][2] * v.z,
        )
    }

    #[inline]
    pub fn mul_mat(self, rhs: Self) -> Self {
        let mut out = [[0.0; 3]; 3];
        for (r, row) in out.iter_mut().enumerate() {
            for (c, cell) in row.iter_mut().enumerate() {
                *cell = self.m[r][0] * rhs.m[0][c]
                    + self.m[r][1] * rhs.m[1][c]
                    + self.m[r][2] * rhs.m[2][c];
            }
        }
        Self { m: out }
    }

    pub const fn identity() -> Self {
        Self {
            m: [[1.0, 0.0, 0.0], [0.0, 1.0, 0.0], [0.0, 0.0, 1.0]],
        }
    }

    pub fn transpose(self) -> Self {
        let m = self.m;
        Self {
            m: [
                [m[0][0], m[1][0], m[2][0]],
                [m[0][1], m[1][1], m[2][1]],
                [m[0][2], m[1][2], m[2][2]],
            ],
        }
    }

    /// Rotation around the axis `v` by its length (radians).
    pub fn exp(v: Vec3) -> Self {
        let angle = v.norm();
        if angle < 1e-15 {
            return Self::identity();
        }
        let (x, y, z) = (v.x / angle, v.y / angle, v.z / angle);
        let (s, c) = angle.sin_cos();
        let t = 1.0 - c;
        Self {
            m: [
                [t * x * x + c, t * x * y - s * z, t * x * z + s * y],
                [t * x * y + s * z, t * y * y + c, t * y * z - s * x],
                [t * x * z - s * y, t * y * z + s * x, t * z * z + c],
            ],
        }
    }

    /// Orthonormal frame (as columns) of two directions, `None` if they are almost parallel.
    pub fn frame(a: Vec3, b: Vec3) -> Option<Self> {
        let n = a.cross(b);
        if n.norm() < 0.03 {
            return None;
        }
        let x = Vec3::new(a.x + b.x, a.y + b.y, a.z + b.z).normalized();
        let y = n.normalized();
        let z = x.cross(y);
        Some(Self {
            m: [[x.x, y.x, z.x], [x.y, y.y, z.y], [x.z, y.z, z.z]],
        })
    }

    /// Rotation around world Y axis by yaw `lambda` (radians; positive turns camera right).
    #[inline]
    pub fn rot_yaw(lambda: f64) -> Self {
        let (s, c) = lambda.sin_cos();
        Self {
            m: [[c, 0.0, s], [0.0, 1.0, 0.0], [-s, 0.0, c]],
        }
    }

    /// Pitch rotation (radians; positive tilts camera optical axis upward toward `+Y`).
    #[inline]
    pub fn rot_pitch(phi: f64) -> Self {
        let (s, c) = phi.sin_cos();
        Self {
            m: [[1.0, 0.0, 0.0], [0.0, c, s], [0.0, -s, c]],
        }
    }

    /// Roll rotation around camera optical axis (radians; positive rolls camera clockwise).
    #[inline]
    pub fn rot_roll(rho: f64) -> Self {
        let (s, c) = rho.sin_cos();
        Self {
            m: [[c, s, 0.0], [-s, c, 0.0], [0.0, 0.0, 1.0]],
        }
    }

    /// Full camera-to-world rotation matrix: `R_yaw(yaw) * R_pitch(pitch) * R_roll(roll)`.
    #[inline]
    pub fn camera_to_world(yaw_rad: f64, pitch_rad: f64, roll_rad: f64) -> Self {
        Self::rot_yaw(yaw_rad)
            .mul_mat(Self::rot_pitch(pitch_rad))
            .mul_mat(Self::rot_roll(roll_rad))
    }
}

/// Camera pose in spherical world angles (degrees).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct CameraPose {
    /// Horizontal heading in degrees (0° = center/+Z, +90° = right/+X).
    pub yaw_deg: f64,
    /// Vertical tilt in degrees (0° = horizon, +90° = zenith, -90° = nadir).
    pub pitch_deg: f64,
    /// Roll around optical axis in degrees (positive = clockwise camera tilt).
    pub roll_deg: f64,
}

impl CameraPose {
    #[inline]
    pub const fn new(yaw_deg: f64, pitch_deg: f64, roll_deg: f64) -> Self {
        Self {
            yaw_deg,
            pitch_deg,
            roll_deg,
        }
    }

    #[inline]
    pub fn camera_to_world(self) -> Mat3 {
        Mat3::camera_to_world(
            self.yaw_deg.to_radians(),
            self.pitch_deg.to_radians(),
            self.roll_deg.to_radians(),
        )
    }

    /// Inverse of [`CameraPose::camera_to_world`].
    pub fn from_matrix(r: Mat3) -> Self {
        let yaw = r.m[0][2].atan2(r.m[2][2]);
        let pitch = r.m[1][2].clamp(-1.0, 1.0).asin();
        let roll = Mat3::camera_to_world(yaw, pitch, 0.0)
            .transpose()
            .mul_mat(r);
        Self::new(
            yaw.to_degrees(),
            pitch.to_degrees(),
            roll.m[0][1].atan2(roll.m[0][0]).to_degrees(),
        )
    }

    /// Right edge of the picture. A vertical sweep turns around it, so it stays put even at the poles.
    #[inline]
    pub fn right(self) -> Vec3 {
        self.camera_to_world().mul_vec(Vec3::new(1.0, 0.0, 0.0))
    }

    /// Optical axis direction in world coordinates.
    #[inline]
    pub fn forward(self) -> Vec3 {
        yaw_pitch_to_dir(self.yaw_deg.to_radians(), self.pitch_deg.to_radians())
    }
}

/// Pinhole camera model with square pixels and precomputed rotation matrix.
#[derive(Debug, Clone, Copy)]
pub struct CameraModel {
    pub width: u32,
    pub height: u32,
    pub focal_px: f64,
    pub cx: f64,
    pub cy: f64,
    pub rot_c2w: Mat3,
    pub hfov_rad: f64,
    pub vfov_rad: f64,
}

impl CameraModel {
    /// Creates a pinhole camera model from dimensions, horizontal FOV (degrees), and pose.
    ///
    /// Uses square pixels (`fx == fy`) so portrait and landscape frames never suffer aspect distortion.
    pub fn new(width: u32, height: u32, hfov_deg: f64, pose: CameraPose) -> Self {
        let hfov_rad = hfov_deg.clamp(5.0, 165.0).to_radians();
        let half_w = f64::from(width) * 0.5;
        let half_h = f64::from(height) * 0.5;
        let focal_px = half_w / (hfov_rad * 0.5).tan();
        let vfov_rad = 2.0 * (half_h / focal_px).atan();
        Self {
            width,
            height,
            focal_px,
            cx: half_w - 0.5,
            cy: half_h - 0.5,
            rot_c2w: pose.camera_to_world(),
            hfov_rad,
            vfov_rad,
        }
    }

    /// Returns a copy of this camera model scaled to proxy image dimensions.
    pub fn scaled(&self, proxy_w: u32, proxy_h: u32) -> Self {
        let scale_x = f64::from(proxy_w) / f64::from(self.width);
        let half_w = f64::from(proxy_w) * 0.5;
        let half_h = f64::from(proxy_h) * 0.5;
        Self {
            width: proxy_w,
            height: proxy_h,
            focal_px: self.focal_px * scale_x,
            cx: half_w - 0.5,
            cy: half_h - 0.5,
            rot_c2w: self.rot_c2w,
            hfov_rad: self.hfov_rad,
            vfov_rad: self.vfov_rad,
        }
    }

    /// Converts a camera pixel `(px, py)` to a unit ray in world coordinates.
    #[inline]
    pub fn pixel_to_world(&self, px: f64, py: f64) -> Vec3 {
        let cam_dir = Vec3::new(px - self.cx, -(py - self.cy), self.focal_px).normalized();
        self.rot_c2w.mul_vec(cam_dir)
    }

    /// Projects a world unit ray onto source pixel coordinates `(px, py)` and normalized distance
    /// from the nearest image border `edge_dist` in `[0, 1]` (0 at border, 1 at center).
    ///
    /// Returns `None` if the ray is behind the camera or falls outside `[0, width-1] x [0, height-1]`.
    #[inline]
    pub fn world_to_pixel(&self, world_dir: Vec3) -> Option<(f64, f64, f64)> {
        let p_c = self.rot_c2w.mul_transpose_vec(world_dir);
        if p_c.z <= 1e-5 {
            return None;
        }
        let inv_z = self.focal_px / p_c.z;
        let px = self.cx + p_c.x * inv_z;
        let py = self.cy - p_c.y * inv_z;
        let max_x = f64::from(self.width - 1);
        let max_y = f64::from(self.height - 1);
        if px < 0.0 || px > max_x || py < 0.0 || py > max_y {
            return None;
        }
        let norm_x = (px / max_x.max(1.0)) * 2.0 - 1.0;
        let norm_y = (py / max_y.max(1.0)) * 2.0 - 1.0;
        let wx = (1.0 - norm_x.abs()).clamp(0.0, 1.0);
        let wy = (1.0 - norm_y.abs()).clamp(0.0, 1.0);
        Some((px, py, wx * wy))
    }

    /// Like [`CameraModel::world_to_pixel`], also outside the picture. `None` behind the camera.
    #[inline]
    pub fn project(&self, world_dir: Vec3) -> Option<(f64, f64)> {
        let p = self.rot_c2w.mul_transpose_vec(world_dir);
        (p.z > 1e-3).then(|| {
            let f = self.focal_px / p.z;
            (self.cx + p.x * f, self.cy - p.y * f)
        })
    }

    /// Diagonal half-FOV angle in radians (useful for quick overlap pruning).
    #[inline]
    pub fn half_diag_rad(&self) -> f64 {
        let half_w = f64::from(self.width) * 0.5;
        let half_h = f64::from(self.height) * 0.5;
        let half_diag = (half_w * half_w + half_h * half_h).sqrt();
        (half_diag / self.focal_px).atan()
    }
}

/// Wraps an angle in radians into `(-PI, PI]`.
#[inline]
pub fn wrap_pi(angle: f64) -> f64 {
    let mut a = (angle + PI).rem_euclid(TAU) - PI;
    if a <= -PI {
        a += TAU;
    }
    a
}

/// Wraps an angle in degrees into `[0, 360)`.
#[inline]
pub fn wrap_deg_360(deg: f64) -> f64 {
    deg.rem_euclid(360.0)
}

/// Converts `(yaw_rad, pitch_rad)` to a unit world ray.
#[inline]
pub fn yaw_pitch_to_dir(yaw_rad: f64, pitch_rad: f64) -> Vec3 {
    let (sp, cp) = pitch_rad.sin_cos();
    let (sy, cy) = yaw_rad.sin_cos();
    Vec3::new(cp * sy, sp, cp * cy)
}

/// Converts a unit world ray to `(yaw_rad, pitch_rad)` in `[-PI, PI] x [-PI/2, PI/2]`.
#[inline]
pub fn dir_to_yaw_pitch(d: Vec3) -> (f64, f64) {
    let yaw = d.x.atan2(d.z);
    let pitch = d.y.clamp(-1.0, 1.0).asin();
    (yaw, pitch)
}

/// Output canvas projection geometry for Horizontal, Vertical, and 360° Photo Sphere modes.
#[derive(Debug, Clone, Copy)]
pub enum OutputProjection {
    /// Equirectangular projection (used for full 360° Photo Spheres and Horizontal Panoramas).
    Equirectangular {
        width: u32,
        height: u32,
        /// Full 360° sphere width in pixels (`FullPanoWidthPixels`).
        full_pano_width: u32,
        /// Full 180° sphere height in pixels (`FullPanoHeightPixels`, always `full_pano_width / 2`).
        full_pano_height: u32,
        /// Left crop offset in full-sphere pixels (`CroppedAreaLeftPixels`).
        cropped_left: u32,
        /// Top crop offset in full-sphere pixels (`CroppedAreaTopPixels`).
        cropped_top: u32,
        /// Starting yaw at pixel column `x = 0` (left border of pixel 0), in radians.
        yaw_min: f64,
        /// Top pitch at pixel row `y = 0` (top border of pixel 0), in radians.
        pitch_max: f64,
        /// Angular resolution (pixels per radian).
        px_per_rad: f64,
        /// Whether horizontal x-coordinates wrap seamlessly around 360°.
        wrap_horizontal: bool,
    },
    /// Transverse spherical projection for Vertical Panoramas (PM-18).
    ///
    /// Sweeps elevation `beta` vertically along the central meridian `center_yaw` with zero polar
    /// stretching from `-90°` to `+90°` (full 180° vertical sweep) and guaranteed portrait aspect.
    TransverseVertical {
        width: u32,
        height: u32,
        /// Central meridian yaw in radians.
        center_yaw: f64,
        /// Precomputed `R_yaw(center_yaw)` for fast inner-loop evaluation.
        rot_center_yaw: Mat3,
        /// Left-edge transverse angle `alpha` in radians.
        alpha_min: f64,
        /// Top-edge elevation angle `beta` in radians.
        beta_max: f64,
        /// Angular resolution (pixels per radian).
        px_per_rad: f64,
    },
}

/// Bounding box of a projected source frame on the output canvas.
///
/// For horizontally wrapping projections (`wrap_horizontal == true`), `x_start` may be negative or
/// `x_end` may exceed `canvas_width`, with `x_end - x_start <= canvas_width`, so that callers can
/// process a contiguous patch across the 0°/360° seam and wrap pixel indices with `rem_euclid`.
#[derive(Debug, Clone, Copy)]
pub struct CanvasFootprint {
    pub x_start: i32,
    pub x_end: i32,
    pub y_start: u32,
    pub y_end: u32,
}

impl CanvasFootprint {
    #[inline]
    pub fn overlaps_strip(&self, strip_y0: u32, strip_y1: u32) -> bool {
        self.y_start < strip_y1 && self.y_end > strip_y0 && self.x_end > self.x_start
    }

    #[inline]
    pub fn width(&self) -> usize {
        (self.x_end - self.x_start).max(0) as usize
    }
}

impl OutputProjection {
    #[inline]
    pub fn width(&self) -> u32 {
        match *self {
            Self::Equirectangular { width, .. } | Self::TransverseVertical { width, .. } => width,
        }
    }

    #[inline]
    pub fn height(&self) -> u32 {
        match *self {
            Self::Equirectangular { height, .. } | Self::TransverseVertical { height, .. } => {
                height
            }
        }
    }

    #[inline]
    pub fn px_per_rad(&self) -> f64 {
        match *self {
            Self::Equirectangular { px_per_rad, .. }
            | Self::TransverseVertical { px_per_rad, .. } => px_per_rad,
        }
    }

    /// Same view with fewer pixels. Meant for planning, the GPano fields are meaningless.
    pub(crate) fn scaled(&self, factor: f64) -> Self {
        let mut out = *self;
        let (Self::Equirectangular {
            width,
            height,
            px_per_rad,
            ..
        }
        | Self::TransverseVertical {
            width,
            height,
            px_per_rad,
            ..
        }) = &mut out;
        let small = (f64::from(*width) * factor).round().max(1.0);
        let exact = small / f64::from(*width);
        *height = ((f64::from(*height) * exact).ceil() as u32).max(1);
        *width = small as u32;
        *px_per_rad *= exact;
        out
    }

    #[inline]
    pub fn wraps_horizontally(&self) -> bool {
        match *self {
            Self::Equirectangular {
                wrap_horizontal, ..
            } => wrap_horizontal,
            Self::TransverseVertical { .. } => false,
        }
    }

    /// Maps an output canvas coordinate `(x, y)` (where `x` may be unwrapped for 360° strips)
    /// to a unit world ray.
    #[inline]
    pub fn output_to_world(&self, x: i32, y: i32) -> Vec3 {
        self.output_to_world_f(f64::from(x), f64::from(y))
    }

    /// Maps fractional output canvas coordinates `(x, y)` (pixel center at `x + 0.5, y + 0.5`)
    /// to a unit world ray.
    #[inline]
    pub fn output_to_world_f(&self, x: f64, y: f64) -> Vec3 {
        match *self {
            Self::Equirectangular {
                yaw_min,
                pitch_max,
                px_per_rad,
                ..
            } => {
                let yaw = yaw_min + (x + 0.5) / px_per_rad;
                let pitch =
                    (pitch_max - (y + 0.5) / px_per_rad).clamp(-FRAC_PI_2 + 1e-6, FRAC_PI_2 - 1e-6);
                yaw_pitch_to_dir(yaw, pitch)
            }
            Self::TransverseVertical {
                rot_center_yaw,
                alpha_min,
                beta_max,
                px_per_rad,
                ..
            } => {
                let alpha =
                    (alpha_min + (x + 0.5) / px_per_rad).clamp(-FRAC_PI_2 + 1e-6, FRAC_PI_2 - 1e-6);
                let beta = beta_max - (y + 0.5) / px_per_rad;
                let (sa, ca) = alpha.sin_cos();
                let (sb, cb) = beta.sin_cos();
                // Transverse sphere ray in central-meridian frame, rotated to world yaw.
                rot_center_yaw.mul_vec(Vec3::new(sa, ca * sb, ca * cb))
            }
        }
    }

    /// The angles of the picture for the app's viewer, in the words of GPano but not as GPano: Immich
    /// refuses to edit what carries that (#345). Goes into a JPEG comment.
    pub fn view_comment(&self) -> String {
        match *self {
            Self::Equirectangular {
                full_pano_width,
                cropped_top,
                ..
            } => format!(
                "Panorama=\"horizontal\" FullPanoWidthPixels=\"{full_pano_width}\" CroppedAreaTopPixels=\"{cropped_top}\""
            ),
            Self::TransverseVertical { px_per_rad, .. } => {
                let full = (TAU * px_per_rad).round() as u32;
                format!("Panorama=\"vertical\" FullPanoWidthPixels=\"{full}\"")
            }
        }
    }

    /// Computes a conservative output-space bounding box for a camera frame.
    pub fn frame_footprint(&self, cam: &CameraModel) -> CanvasFootprint {
        let margin = 4_i32;
        match *self {
            Self::Equirectangular {
                width,
                height,
                yaw_min,
                pitch_max,
                px_per_rad,
                wrap_horizontal,
                ..
            } => {
                // Check whether either sphere pole falls inside the frame.
                let covers_zenith = cam.world_to_pixel(Vec3::new(0.0, 1.0, 0.0)).is_some();
                let covers_nadir = cam.world_to_pixel(Vec3::new(0.0, -1.0, 0.0)).is_some();

                let center_dir = cam.pixel_to_world(cam.cx, cam.cy);
                let (center_yaw, _) = dir_to_yaw_pitch(center_dir);

                let mut min_dyaw = f64::INFINITY;
                let mut max_dyaw = f64::NEG_INFINITY;
                let mut min_pitch = f64::INFINITY;
                let mut max_pitch = f64::NEG_INFINITY;

                sample_camera_grid(cam, 12, |dir| {
                    let (y, p) = dir_to_yaw_pitch(dir);
                    let dy = wrap_pi(y - center_yaw);
                    min_dyaw = min_dyaw.min(dy);
                    max_dyaw = max_dyaw.max(dy);
                    min_pitch = min_pitch.min(p);
                    max_pitch = max_pitch.max(p);
                });

                if covers_zenith {
                    max_pitch = FRAC_PI_2;
                }
                if covers_nadir {
                    min_pitch = -FRAC_PI_2;
                }

                let y_start = (((pitch_max - max_pitch) * px_per_rad).floor() as i32 - margin)
                    .clamp(0, height as i32) as u32;
                let y_end = (((pitch_max - min_pitch) * px_per_rad).ceil() as i32 + margin)
                    .clamp(0, height as i32) as u32;

                let (x_start, x_end) = if covers_zenith || covers_nadir {
                    (0_i32, width as i32)
                } else {
                    // Map center_yaw into [yaw_min, yaw_min + TAU) for consistent unwrapped X.
                    let rel_center = (center_yaw - yaw_min).rem_euclid(TAU);
                    let x0 = ((rel_center + min_dyaw) * px_per_rad).floor() as i32 - margin;
                    let x1 = ((rel_center + max_dyaw) * px_per_rad).ceil() as i32 + margin;
                    if wrap_horizontal {
                        if x1 - x0 >= width as i32 {
                            (0, width as i32)
                        } else {
                            (x0, x1)
                        }
                    } else {
                        // Also check shifted by -TAU in case canvas starts near +PI and wraps past -PI.
                        let alt_rel = rel_center - TAU;
                        let ax0 = ((alt_rel + min_dyaw) * px_per_rad).floor() as i32 - margin;
                        let ax1 = ((alt_rel + max_dyaw) * px_per_rad).ceil() as i32 + margin;
                        let w_i32 = width as i32;
                        let cov_main = (x1.min(w_i32) - x0.max(0)).max(0);
                        let cov_alt = (ax1.min(w_i32) - ax0.max(0)).max(0);
                        if cov_alt > 0 && cov_main > 0 {
                            // An almost closed sweep: this frame shows up at both ends.
                            (0, w_i32)
                        } else if cov_alt > cov_main {
                            (ax0.clamp(0, w_i32), ax1.clamp(0, w_i32))
                        } else {
                            (x0.clamp(0, w_i32), x1.clamp(0, w_i32))
                        }
                    }
                };

                CanvasFootprint {
                    x_start,
                    x_end,
                    y_start,
                    y_end,
                }
            }
            Self::TransverseVertical {
                width,
                height,
                rot_center_yaw,
                alpha_min,
                beta_max,
                px_per_rad,
                ..
            } => {
                let center_q = rot_center_yaw.mul_transpose_vec(cam.pixel_to_world(cam.cx, cam.cy));
                // The canvas may reach beyond the poles, take the turn that lies closest to its middle.
                let middle = beta_max - f64::from(height) * 0.5 / px_per_rad;
                let center_beta = middle + wrap_pi(center_q.y.atan2(center_q.z) - middle);

                let mut min_alpha = f64::INFINITY;
                let mut max_alpha = f64::NEG_INFINITY;
                let mut min_dbeta = f64::INFINITY;
                let mut max_dbeta = f64::NEG_INFINITY;

                sample_camera_grid(cam, 12, |dir| {
                    let q = rot_center_yaw.mul_transpose_vec(dir);
                    let alpha = q.x.clamp(-1.0, 1.0).asin();
                    let beta = q.y.atan2(q.z);
                    let db = wrap_pi(beta - center_beta);
                    min_alpha = min_alpha.min(alpha);
                    max_alpha = max_alpha.max(alpha);
                    min_dbeta = min_dbeta.min(db);
                    max_dbeta = max_dbeta.max(db);
                });

                let min_beta = center_beta + min_dbeta;
                let max_beta = center_beta + max_dbeta;
                let w_i32 = width as i32;
                let h_i32 = height as i32;

                let x_start = (((min_alpha - alpha_min) * px_per_rad).floor() as i32 - margin)
                    .clamp(0, w_i32);
                let x_end =
                    (((max_alpha - alpha_min) * px_per_rad).ceil() as i32 + margin).clamp(0, w_i32);
                let y_start = (((beta_max - max_beta) * px_per_rad).floor() as i32 - margin)
                    .clamp(0, h_i32) as u32;
                let y_end = (((beta_max - min_beta) * px_per_rad).ceil() as i32 + margin)
                    .clamp(0, h_i32) as u32;

                CanvasFootprint {
                    x_start,
                    x_end,
                    y_start,
                    y_end,
                }
            }
        }
    }
}

/// Samples a `steps x steps` grid across the frame (including all 4 corners and edges).
pub fn sample_camera_grid(cam: &CameraModel, steps: u32, mut f: impl FnMut(Vec3)) {
    let max_x = f64::from(cam.width.saturating_sub(1));
    let max_y = f64::from(cam.height.saturating_sub(1));
    let denom = f64::from(steps.max(1));
    for iy in 0..=steps {
        let py = (f64::from(iy) / denom) * max_y;
        for ix in 0..=steps {
            let px = (f64::from(ix) / denom) * max_x;
            f(cam.pixel_to_world(px, py));
        }
    }
}

/// Bilinear RGB sample from a tightly-packed `u8` RGB24 buffer.
#[inline]
pub fn sample_rgb_bilinear(rgb: &[u8], width: u32, height: u32, px: f64, py: f64) -> [f32; 3] {
    let w = width as usize;
    let h = height as usize;
    let x0 = (px.floor() as isize).clamp(0, (w - 1) as isize) as usize;
    let y0 = (py.floor() as isize).clamp(0, (h - 1) as isize) as usize;
    let x1 = (x0 + 1).min(w - 1);
    let y1 = (y0 + 1).min(h - 1);
    let fx = (px - x0 as f64).clamp(0.0, 1.0) as f32;
    let fy = (py - y0 as f64).clamp(0.0, 1.0) as f32;

    let w00 = (1.0 - fx) * (1.0 - fy);
    let w10 = fx * (1.0 - fy);
    let w01 = (1.0 - fx) * fy;
    let w11 = fx * fy;

    let i00 = (y0 * w + x0) * 3;
    let i10 = (y0 * w + x1) * 3;
    let i01 = (y1 * w + x0) * 3;
    let i11 = (y1 * w + x1) * 3;

    [
        f32::from(rgb[i00]) * w00
            + f32::from(rgb[i10]) * w10
            + f32::from(rgb[i01]) * w01
            + f32::from(rgb[i11]) * w11,
        f32::from(rgb[i00 + 1]) * w00
            + f32::from(rgb[i10 + 1]) * w10
            + f32::from(rgb[i01 + 1]) * w01
            + f32::from(rgb[i11 + 1]) * w11,
        f32::from(rgb[i00 + 2]) * w00
            + f32::from(rgb[i10 + 2]) * w10
            + f32::from(rgb[i01 + 2]) * w01
            + f32::from(rgb[i11 + 2]) * w11,
    ]
}

/// Bilinear grayscale sample from a tightly-packed `f32` luma buffer.
#[inline]
pub fn sample_luma_bilinear(luma: &[f32], width: u32, height: u32, px: f64, py: f64) -> f32 {
    let w = width as usize;
    let h = height as usize;
    let x0 = (px.floor() as isize).clamp(0, (w - 1) as isize) as usize;
    let y0 = (py.floor() as isize).clamp(0, (h - 1) as isize) as usize;
    let x1 = (x0 + 1).min(w - 1);
    let y1 = (y0 + 1).min(h - 1);
    let fx = (px - x0 as f64).clamp(0.0, 1.0) as f32;
    let fy = (py - y0 as f64).clamp(0.0, 1.0) as f32;

    let v00 = luma[y0 * w + x0];
    let v10 = luma[y0 * w + x1];
    let v01 = luma[y1 * w + x0];
    let v11 = luma[y1 * w + x1];

    (v00 * (1.0 - fx) + v10 * fx) * (1.0 - fy) + (v01 * (1.0 - fx) + v11 * fx) * fy
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn camera_pose_roundtrip_matches_spherical_convention() {
        let pose = CameraPose::new(37.5, -22.0, 12.5);
        let cam = CameraModel::new(1000, 750, 65.0, pose);

        // Optical center must map to forward direction (yaw, pitch).
        let center_ray = cam.pixel_to_world(cam.cx, cam.cy);
        let (yaw, pitch) = dir_to_yaw_pitch(center_ray);
        assert!((yaw.to_degrees() - 37.5).abs() < 1e-6);
        assert!((pitch.to_degrees() - (-22.0)).abs() < 1e-6);

        // Arbitrary pixel roundtrip through pixel_to_world -> world_to_pixel.
        for &(px, py) in &[(100.0, 150.0), (850.0, 620.0), (499.5, 374.5)] {
            let ray = cam.pixel_to_world(px, py);
            let (rx, ry, _) = cam.world_to_pixel(ray).expect("ray must project back");
            assert!((rx - px).abs() < 1e-6);
            assert!((ry - py).abs() < 1e-6);
        }
    }

    #[test]
    fn transverse_vertical_has_unit_aspect_at_zenith() {
        let proj = OutputProjection::TransverseVertical {
            width: 600,
            height: 1800,
            center_yaw: 0.0,
            rot_center_yaw: Mat3::rot_yaw(0.0),
            alpha_min: -0.5,
            beta_max: FRAC_PI_2,
            px_per_rad: 600.0,
        };
        // Compare angular step per pixel along X vs Y near zenith (y = 20).
        let d0 = proj.output_to_world(300, 20);
        let dx = proj.output_to_world(301, 20);
        let dy = proj.output_to_world(300, 21);
        let ang_x = d0.dot(dx).clamp(-1.0, 1.0).acos();
        let ang_y = d0.dot(dy).clamp(-1.0, 1.0).acos();
        assert!(
            (ang_x - ang_y).abs() < 1e-5,
            "transverse vertical must stay isotropic even near zenith: ang_x={ang_x}, ang_y={ang_y}"
        );
    }
}
