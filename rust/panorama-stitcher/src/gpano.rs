//! Immich- and Google-Photo-Sphere-compatible GPano XMP builder and JPEG APP1 injector/extractor.
//!
//! Emits standard `http://ns.google.com/photos/1.0/panorama/` RDF/XMP packets including
//! `GPano:UsePanoramaViewer="True"` and `GPano:ProjectionType="equirectangular"`, which Immich
//! and Google Photos require to activate their interactive 360° spherical viewer.

use crate::math::wrap_deg_360;
use crate::StitchError;

/// Standard Adobe XMP APP1 namespace prefix (null-terminated).
pub const XMP_APP1_HEADER: &[u8] = b"http://ns.adobe.com/xap/1.0/\0";

/// Maximum byte size of a single JPEG APP1 segment payload (excluding the 2-byte length field).
const MAX_APP1_PAYLOAD: usize = 0xFFFF - 2;

/// GPano panorama metadata embedded into the JPEG APP1 XMP segment.
#[derive(Debug, Clone, PartialEq)]
pub struct GpanoMetadata {
    /// Whether viewers (Immich, Google Photos) should open the interactive 360° viewer.
    pub use_panorama_viewer: bool,
    /// Projection identifier (standard value: `"equirectangular"`).
    pub projection_type: String,
    /// Width of the full 360° equirectangular sphere in pixels.
    pub full_pano_width_pixels: u32,
    /// Height of the full 180° equirectangular sphere in pixels.
    pub full_pano_height_pixels: u32,
    /// Width of the actual cropped image pixels stored in the JPEG.
    pub cropped_area_image_width_pixels: u32,
    /// Height of the actual cropped image pixels stored in the JPEG.
    pub cropped_area_image_height_pixels: u32,
    /// Left pixel offset of the cropped image inside the full sphere.
    pub cropped_area_left_pixels: u32,
    /// Top pixel offset of the cropped image inside the full sphere.
    pub cropped_area_top_pixels: u32,
    /// Compass heading of the panorama center in degrees (`[0.0, 360.0)`).
    pub pose_heading_degrees: f32,
    /// Pitch of the panorama center in degrees.
    pub pose_pitch_degrees: f32,
    /// Roll of the panorama center in degrees.
    pub pose_roll_degrees: f32,
    /// Optional number of source photos stitched into this panorama.
    pub source_photos_count: Option<u32>,
}

impl GpanoMetadata {
    /// Convenience constructor for a full 360° × 180° (2:1) equirectangular Photo Sphere.
    pub fn full_equirectangular(
        width_px: u32,
        height_px: u32,
        pose_heading_degrees: f32,
        source_photos_count: Option<u32>,
    ) -> Self {
        Self {
            use_panorama_viewer: true,
            projection_type: "equirectangular".to_string(),
            full_pano_width_pixels: width_px,
            full_pano_height_pixels: height_px,
            cropped_area_image_width_pixels: width_px,
            cropped_area_image_height_pixels: height_px,
            cropped_area_left_pixels: 0,
            cropped_area_top_pixels: 0,
            pose_heading_degrees: wrap_deg_360(f64::from(pose_heading_degrees)) as f32,
            pose_pitch_degrees: 0.0,
            pose_roll_degrees: 0.0,
            source_photos_count,
        }
    }

    /// Convenience constructor for a cropped horizontal equirectangular panorama strip.
    #[allow(clippy::too_many_arguments)]
    pub fn cropped_equirectangular(
        full_width_px: u32,
        full_height_px: u32,
        cropped_width_px: u32,
        cropped_height_px: u32,
        cropped_left_px: u32,
        cropped_top_px: u32,
        pose_heading_degrees: f32,
        source_photos_count: Option<u32>,
    ) -> Self {
        Self {
            use_panorama_viewer: true,
            projection_type: "equirectangular".to_string(),
            full_pano_width_pixels: full_width_px,
            full_pano_height_pixels: full_height_px,
            cropped_area_image_width_pixels: cropped_width_px,
            cropped_area_image_height_pixels: cropped_height_px,
            cropped_area_left_pixels: cropped_left_px,
            cropped_area_top_pixels: cropped_top_px,
            pose_heading_degrees: wrap_deg_360(f64::from(pose_heading_degrees)) as f32,
            pose_pitch_degrees: 0.0,
            pose_roll_degrees: 0.0,
            source_photos_count,
        }
    }

    /// Serializes the metadata as an Adobe XMP RDF XML packet.
    pub fn to_xmp_xml(&self) -> Result<String, StitchError> {
        if self.full_pano_width_pixels == 0
            || self.full_pano_height_pixels == 0
            || self.cropped_area_image_width_pixels == 0
            || self.cropped_area_image_height_pixels == 0
        {
            return Err(StitchError::InvalidConfig(
                "GPano dimensions must be strictly positive".to_string(),
            ));
        }

        let viewer_flag = if self.use_panorama_viewer {
            "True"
        } else {
            "False"
        };
        let heading = wrap_deg_360(f64::from(self.pose_heading_degrees));
        let pitch = f64::from(self.pose_pitch_degrees);
        let roll = f64::from(self.pose_roll_degrees);
        let projection = escape_xml_attr(&self.projection_type);

        let photos_attr = match self.source_photos_count {
            Some(n) if n > 0 => format!("\n    GPano:SourcePhotosCount=\"{n}\""),
            _ => String::new(),
        };

        Ok(format!(
            concat!(
                "<?xpacket begin=\"\" id=\"W5M0MpCehiHzreSzNTczkc9d\"?>\n",
                "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\">\n",
                " <rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">\n",
                "  <rdf:Description rdf:about=\"\"\n",
                "    xmlns:GPano=\"http://ns.google.com/photos/1.0/panorama/\"\n",
                "    GPano:UsePanoramaViewer=\"{viewer_flag}\"\n",
                "    GPano:ProjectionType=\"{projection}\"\n",
                "    GPano:FullPanoWidthPixels=\"{full_w}\"\n",
                "    GPano:FullPanoHeightPixels=\"{full_h}\"\n",
                "    GPano:CroppedAreaImageWidthPixels=\"{crop_w}\"\n",
                "    GPano:CroppedAreaImageHeightPixels=\"{crop_h}\"\n",
                "    GPano:CroppedAreaLeftPixels=\"{crop_left}\"\n",
                "    GPano:CroppedAreaTopPixels=\"{crop_top}\"\n",
                "    GPano:PoseHeadingDegrees=\"{heading:.1}\"\n",
                "    GPano:PosePitchDegrees=\"{pitch:.1}\"\n",
                "    GPano:PoseRollDegrees=\"{roll:.1}\"\n",
                "    GPano:StitchingSoftware=\"camera-app panorama-stitcher\"{photos_attr}/>\n",
                " </rdf:RDF>\n",
                "</x:xmpmeta>\n",
                "<?xpacket end=\"w\"?>"
            ),
            viewer_flag = viewer_flag,
            projection = projection,
            full_w = self.full_pano_width_pixels,
            full_h = self.full_pano_height_pixels,
            crop_w = self.cropped_area_image_width_pixels,
            crop_h = self.cropped_area_image_height_pixels,
            crop_left = self.cropped_area_left_pixels,
            crop_top = self.cropped_area_top_pixels,
            heading = heading,
            pitch = pitch,
            roll = roll,
            photos_attr = photos_attr,
        ))
    }

    /// Builds the complete raw JPEG APP1 segment bytes (`0xFF 0xE1 <len_be16> <header> <xml>`).
    pub fn to_jpeg_app1_segment(&self) -> Result<Vec<u8>, StitchError> {
        let xml = self.to_xmp_xml()?;
        build_app1_xmp_segment(&xml)
    }
}

/// Builds a JPEG APP1 segment (`0xFF 0xE1 <len> <XMP_APP1_HEADER> <xml>`).
pub fn build_app1_xmp_segment(xmp_xml: &str) -> Result<Vec<u8>, StitchError> {
    let payload_len = XMP_APP1_HEADER.len() + xmp_xml.len();
    if payload_len > MAX_APP1_PAYLOAD {
        return Err(StitchError::Encode(
            "XMP packet exceeds JPEG APP1 64 KiB segment limit".to_string(),
        ));
    }
    let segment_len = (payload_len + 2) as u16;
    let mut seg = Vec::with_capacity(2 + segment_len as usize);
    seg.push(0xFF);
    seg.push(0xE1);
    seg.extend_from_slice(&segment_len.to_be_bytes());
    seg.extend_from_slice(XMP_APP1_HEADER);
    seg.extend_from_slice(xmp_xml.as_bytes());
    Ok(seg)
}

/// Injects an XMP APP1 segment into an existing JPEG byte buffer right after SOI (`0xFF 0xD8`),
/// preserving any APP0 JFIF header if it immediately follows SOI.
pub fn inject_xmp_into_jpeg(
    jpeg_bytes: &[u8],
    metadata: &GpanoMetadata,
) -> Result<Vec<u8>, StitchError> {
    if jpeg_bytes.len() < 4 || jpeg_bytes[0] != 0xFF || jpeg_bytes[1] != 0xD8 {
        return Err(StitchError::InvalidConfig(
            "Input bytes are not a valid JPEG (missing SOI 0xFFD8)".to_string(),
        ));
    }
    let app1 = metadata.to_jpeg_app1_segment()?;

    // Keep JFIF APP0 (0xFF 0xE0) first if present right after SOI, per JFIF specification.
    let insert_pos = if jpeg_bytes.len() >= 6 && jpeg_bytes[2] == 0xFF && jpeg_bytes[3] == 0xE0 {
        let app0_len = u16::from_be_bytes([jpeg_bytes[4], jpeg_bytes[5]]) as usize;
        if 4 + app0_len <= jpeg_bytes.len() {
            4 + app0_len
        } else {
            2
        }
    } else {
        2
    };

    let mut out = Vec::with_capacity(jpeg_bytes.len() + app1.len());
    out.extend_from_slice(&jpeg_bytes[..insert_pos]);
    out.extend_from_slice(&app1);
    out.extend_from_slice(&jpeg_bytes[insert_pos..]);
    Ok(out)
}

/// Extracts the UTF-8 XMP XML string from the first XMP APP1 segment in a JPEG buffer, if present.
pub fn extract_xmp_from_jpeg(jpeg_bytes: &[u8]) -> Result<Option<String>, StitchError> {
    if jpeg_bytes.len() < 4 || jpeg_bytes[0] != 0xFF || jpeg_bytes[1] != 0xD8 {
        return Err(StitchError::Decode(
            "Not a valid JPEG (missing SOI 0xFFD8)".to_string(),
        ));
    }

    let mut pos = 2;
    while pos + 4 <= jpeg_bytes.len() {
        // Skip fill bytes 0xFF before marker code.
        while pos < jpeg_bytes.len() && jpeg_bytes[pos] != 0xFF {
            pos += 1;
        }
        while pos < jpeg_bytes.len() && jpeg_bytes[pos] == 0xFF {
            pos += 1;
        }
        if pos >= jpeg_bytes.len() {
            break;
        }
        let marker = jpeg_bytes[pos];
        pos += 1;

        // SOS (0xDA) or EOI (0xD9) marks end of metadata header segments.
        if marker == 0xDA || marker == 0xD9 {
            break;
        }
        // Standalone markers without length field (RST0..RST7, TEM).
        if (0xD0..=0xD7).contains(&marker) || marker == 0x01 {
            continue;
        }
        if pos + 2 > jpeg_bytes.len() {
            break;
        }
        let seg_len = u16::from_be_bytes([jpeg_bytes[pos], jpeg_bytes[pos + 1]]) as usize;
        if seg_len < 2 || pos + seg_len > jpeg_bytes.len() {
            return Err(StitchError::Decode(
                "Corrupt JPEG segment length while scanning for XMP APP1".to_string(),
            ));
        }
        let payload = &jpeg_bytes[pos + 2..pos + seg_len];
        if marker == 0xE1 && payload.starts_with(XMP_APP1_HEADER) {
            let xml_bytes = &payload[XMP_APP1_HEADER.len()..];
            let xml = std::str::from_utf8(xml_bytes)
                .map_err(|e| StitchError::Decode(format!("Invalid UTF-8 in XMP APP1: {e}")))?;
            return Ok(Some(xml.to_string()));
        }
        pos += seg_len;
    }

    Ok(None)
}

fn escape_xml_attr(value: &str) -> String {
    value
        .replace('&', "&amp;")
        .replace('"', "&quot;")
        .replace('<', "&lt;")
        .replace('>', "&gt;")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn gpano_xmp_contains_all_immich_required_tags() {
        let meta = GpanoMetadata::full_equirectangular(4096, 2048, 135.25, Some(24));
        let xml = meta.to_xmp_xml().unwrap();

        assert!(xml.contains("xmlns:GPano=\"http://ns.google.com/photos/1.0/panorama/\""));
        assert!(xml.contains("GPano:UsePanoramaViewer=\"True\""));
        assert!(xml.contains("GPano:ProjectionType=\"equirectangular\""));
        assert!(xml.contains("GPano:FullPanoWidthPixels=\"4096\""));
        assert!(xml.contains("GPano:FullPanoHeightPixels=\"2048\""));
        assert!(xml.contains("GPano:CroppedAreaImageWidthPixels=\"4096\""));
        assert!(xml.contains("GPano:CroppedAreaImageHeightPixels=\"2048\""));
        assert!(xml.contains("GPano:CroppedAreaLeftPixels=\"0\""));
        assert!(xml.contains("GPano:CroppedAreaTopPixels=\"0\""));
        assert!(
            xml.contains("GPano:PoseHeadingDegrees=\"135.2\"")
                || xml.contains("GPano:PoseHeadingDegrees=\"135.3\"")
        );
        assert!(xml.contains("GPano:SourcePhotosCount=\"24\""));
    }

    #[test]
    fn inject_and_extract_preserves_jfif_app0_and_body() {
        // Minimal SOI + APP0 (JFIF) + DQT dummy + SOS + EOI
        let dummy_jpeg = vec![
            0xFF, 0xD8, // SOI
            0xFF, 0xE0, 0x00, 0x06, b'J', b'F', b'I', b'F', // APP0
            0xFF, 0xDA, 0x00, 0x04, 0x11, 0x22, // SOS
            0xFF, 0xD9, // EOI
        ];
        let meta = GpanoMetadata::full_equirectangular(2048, 1024, 0.0, None);
        let injected = inject_xmp_into_jpeg(&dummy_jpeg, &meta).unwrap();

        // APP0 stays right after SOI, APP1 follows APP0.
        assert_eq!(&injected[0..4], &[0xFF, 0xD8, 0xFF, 0xE0]);
        assert_eq!(&injected[10..12], &[0xFF, 0xE1]);

        let extracted = extract_xmp_from_jpeg(&injected).unwrap().unwrap();
        assert!(extracted.contains("GPano:UsePanoramaViewer=\"True\""));
        assert!(extracted.contains("GPano:ProjectionType=\"equirectangular\""));
    }
}
