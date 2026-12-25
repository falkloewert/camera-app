//! Streaming baseline JPEG encoder (ITU-T T.81, 4:2:0 YCbCr, Annex K Huffman/DQT)
//! with native GPano XMP APP1 header emission.
//!
//! Encodes panoramas row-by-row in 16-row MCU strips directly into any `std::io::Write` sink,
//! keeping output memory strictly `O(output_width * 16)` rather than holding the full
//! uncompressed full-resolution panorama in RAM (PM-17).

use std::io::{BufWriter, Write};
use std::sync::OnceLock;

use crate::gpano::GpanoMetadata;
use crate::StitchError;

/// Standard JPEG zig-zag scan order mapping zig-zag index `k` -> natural row-major index `r*8 + c`.
const ZIGZAG: [usize; 64] = [
    0, 1, 8, 16, 9, 2, 3, 10, 17, 24, 32, 25, 18, 11, 4, 5, 12, 19, 26, 33, 40, 48, 41, 34, 27, 20,
    13, 6, 7, 14, 21, 28, 35, 42, 49, 56, 57, 50, 43, 36, 29, 22, 15, 23, 30, 37, 44, 51, 58, 59,
    52, 45, 38, 31, 39, 46, 53, 60, 61, 54, 47, 55, 62, 63,
];

/// ITU-T T.81 Table K.1: standard luminance quantization table (natural 8x8 order).
const STD_LUMA_QUANT: [u32; 64] = [
    16, 11, 10, 16, 24, 40, 51, 61, 12, 12, 14, 19, 26, 58, 60, 55, 14, 13, 16, 24, 40, 57, 69, 56,
    14, 17, 22, 29, 51, 87, 80, 62, 18, 22, 37, 56, 68, 109, 103, 77, 24, 35, 55, 64, 81, 104, 113,
    92, 49, 64, 78, 87, 103, 121, 120, 101, 72, 92, 95, 98, 112, 100, 103, 99,
];

/// ITU-T T.81 Table K.2: standard chrominance quantization table (natural 8x8 order).
const STD_CHROMA_QUANT: [u32; 64] = [
    17, 18, 24, 47, 99, 99, 99, 99, 18, 21, 26, 66, 99, 99, 99, 99, 24, 26, 56, 99, 99, 99, 99, 99,
    47, 66, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99,
    99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99,
];

// ITU-T T.81 Annex K standard Huffman tables (DC/AC for luminance & chrominance).
const BITS_DC_LUMA: [u8; 16] = [0, 1, 5, 1, 1, 1, 1, 1, 1, 0, 0, 0, 0, 0, 0, 0];
const VAL_DC_LUMA: [u8; 12] = [0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11];

const BITS_DC_CHROMA: [u8; 16] = [0, 3, 1, 1, 1, 1, 1, 1, 1, 1, 1, 0, 0, 0, 0, 0];
const VAL_DC_CHROMA: [u8; 12] = [0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11];

const BITS_AC_LUMA: [u8; 16] = [0, 2, 1, 3, 3, 2, 4, 3, 5, 5, 4, 4, 0, 0, 1, 0x7D];
const VAL_AC_LUMA: [u8; 162] = [
    0x01, 0x02, 0x03, 0x00, 0x04, 0x11, 0x05, 0x12, 0x21, 0x31, 0x41, 0x06, 0x13, 0x51, 0x61, 0x07,
    0x22, 0x71, 0x14, 0x32, 0x81, 0x91, 0xA1, 0x08, 0x23, 0x42, 0xB1, 0xC1, 0x15, 0x52, 0xD1, 0xF0,
    0x24, 0x33, 0x62, 0x72, 0x82, 0x09, 0x0A, 0x16, 0x17, 0x18, 0x19, 0x1A, 0x25, 0x26, 0x27, 0x28,
    0x29, 0x2A, 0x34, 0x35, 0x36, 0x37, 0x38, 0x39, 0x3A, 0x43, 0x44, 0x45, 0x46, 0x47, 0x48, 0x49,
    0x4A, 0x53, 0x54, 0x55, 0x56, 0x57, 0x58, 0x59, 0x5A, 0x63, 0x64, 0x65, 0x66, 0x67, 0x68, 0x69,
    0x6A, 0x73, 0x74, 0x75, 0x76, 0x77, 0x78, 0x79, 0x7A, 0x83, 0x84, 0x85, 0x86, 0x87, 0x88, 0x89,
    0x8A, 0x92, 0x93, 0x94, 0x95, 0x96, 0x97, 0x98, 0x99, 0x9A, 0xA2, 0xA3, 0xA4, 0xA5, 0xA6, 0xA7,
    0xA8, 0xA9, 0xAA, 0xB2, 0xB3, 0xB4, 0xB5, 0xB6, 0xB7, 0xB8, 0xB9, 0xBA, 0xC2, 0xC3, 0xC4, 0xC5,
    0xC6, 0xC7, 0xC8, 0xC9, 0xCA, 0xD2, 0xD3, 0xD4, 0xD5, 0xD6, 0xD7, 0xD8, 0xD9, 0xDA, 0xE1, 0xE2,
    0xE3, 0xE4, 0xE5, 0xE6, 0xE7, 0xE8, 0xE9, 0xEA, 0xF1, 0xF2, 0xF3, 0xF4, 0xF5, 0xF6, 0xF7, 0xF8,
    0xF9, 0xFA,
];

const BITS_AC_CHROMA: [u8; 16] = [0, 2, 1, 2, 4, 4, 3, 4, 7, 5, 4, 4, 0, 1, 2, 0x77];
const VAL_AC_CHROMA: [u8; 162] = [
    0x00, 0x01, 0x02, 0x03, 0x11, 0x04, 0x05, 0x21, 0x31, 0x06, 0x12, 0x41, 0x51, 0x07, 0x61, 0x71,
    0x13, 0x22, 0x32, 0x81, 0x08, 0x14, 0x42, 0x91, 0xA1, 0xB1, 0xC1, 0x09, 0x23, 0x33, 0x52, 0xF0,
    0x15, 0x62, 0x72, 0xD1, 0x0A, 0x16, 0x24, 0x34, 0xE1, 0x25, 0xF1, 0x17, 0x18, 0x19, 0x1A, 0x26,
    0x27, 0x28, 0x29, 0x2A, 0x35, 0x36, 0x37, 0x38, 0x39, 0x3A, 0x43, 0x44, 0x45, 0x46, 0x47, 0x48,
    0x49, 0x4A, 0x53, 0x54, 0x55, 0x56, 0x57, 0x58, 0x59, 0x5A, 0x63, 0x64, 0x65, 0x66, 0x67, 0x68,
    0x69, 0x6A, 0x73, 0x74, 0x75, 0x76, 0x77, 0x78, 0x79, 0x7A, 0x82, 0x83, 0x84, 0x85, 0x86, 0x87,
    0x88, 0x89, 0x8A, 0x92, 0x93, 0x94, 0x95, 0x96, 0x97, 0x98, 0x99, 0x9A, 0xA2, 0xA3, 0xA4, 0xA5,
    0xA6, 0xA7, 0xA8, 0xA9, 0xAA, 0xB2, 0xB3, 0xB4, 0xB5, 0xB6, 0xB7, 0xB8, 0xB9, 0xBA, 0xC2, 0xC3,
    0xC4, 0xC5, 0xC6, 0xC7, 0xC8, 0xC9, 0xCA, 0xD2, 0xD3, 0xD4, 0xD5, 0xD6, 0xD7, 0xD8, 0xD9, 0xDA,
    0xE2, 0xE3, 0xE4, 0xE5, 0xE6, 0xE7, 0xE8, 0xE9, 0xEA, 0xF2, 0xF3, 0xF4, 0xF5, 0xF6, 0xF7, 0xF8,
    0xF9, 0xFA,
];

#[derive(Clone, Copy)]
struct HuffCode {
    code: u16,
    len: u8,
}

struct HuffTables {
    dc_luma: [HuffCode; 16],
    dc_chroma: [HuffCode; 16],
    ac_luma: [HuffCode; 256],
    ac_chroma: [HuffCode; 256],
}

fn huff_tables() -> &'static HuffTables {
    static TABLES: OnceLock<HuffTables> = OnceLock::new();
    TABLES.get_or_init(|| HuffTables {
        dc_luma: build_huff_table_16(&BITS_DC_LUMA, &VAL_DC_LUMA),
        dc_chroma: build_huff_table_16(&BITS_DC_CHROMA, &VAL_DC_CHROMA),
        ac_luma: build_huff_table_256(&BITS_AC_LUMA, &VAL_AC_LUMA),
        ac_chroma: build_huff_table_256(&BITS_AC_CHROMA, &VAL_AC_CHROMA),
    })
}

fn build_huff_table_16(bits: &[u8; 16], vals: &[u8]) -> [HuffCode; 16] {
    let mut table = [HuffCode { code: 0, len: 0 }; 16];
    let mut code: u32 = 0;
    let mut idx = 0usize;
    for (len_idx, &count) in bits.iter().enumerate() {
        let bit_len = (len_idx + 1) as u8;
        for _ in 0..count {
            let sym = vals[idx] as usize;
            table[sym] = HuffCode {
                code: code as u16,
                len: bit_len,
            };
            code += 1;
            idx += 1;
        }
        code <<= 1;
    }
    table
}

fn build_huff_table_256(bits: &[u8; 16], vals: &[u8]) -> [HuffCode; 256] {
    let mut table = [HuffCode { code: 0, len: 0 }; 256];
    let mut code: u32 = 0;
    let mut idx = 0usize;
    for (len_idx, &count) in bits.iter().enumerate() {
        let bit_len = (len_idx + 1) as u8;
        for _ in 0..count {
            let sym = vals[idx] as usize;
            table[sym] = HuffCode {
                code: code as u16,
                len: bit_len,
            };
            code += 1;
            idx += 1;
        }
        code <<= 1;
    }
    table
}

/// Precomputed 8x8 orthonormal 1D DCT cosine basis matrix:
/// `C[u][x] = 0.5 * alpha(u) * cos((2*x + 1) * u * pi / 16)`.
fn dct_basis() -> &'static [[f32; 8]; 8] {
    static BASIS: OnceLock<[[f32; 8]; 8]> = OnceLock::new();
    BASIS.get_or_init(|| {
        let mut c = [[0.0f32; 8]; 8];
        for (u, row) in c.iter_mut().enumerate() {
            let alpha = if u == 0 {
                std::f64::consts::FRAC_1_SQRT_2
            } else {
                1.0
            };
            for (x, cell) in row.iter_mut().enumerate() {
                let angle = ((2 * x + 1) * u) as f64 * std::f64::consts::PI / 16.0;
                *cell = (0.5 * alpha * angle.cos()) as f32;
            }
        }
        c
    })
}

#[inline]
fn fdct_8x8(input: &[f32; 64]) -> [f32; 64] {
    let c = dct_basis();
    let mut tmp = [0.0f32; 64];
    // Row transform: tmp = input * C^T
    for r in 0..8 {
        let row_off = r * 8;
        for v in 0..8 {
            let mut sum = 0.0f32;
            for x in 0..8 {
                sum += input[row_off + x] * c[v][x];
            }
            tmp[row_off + v] = sum;
        }
    }
    // Column transform: out = C * tmp
    let mut out = [0.0f32; 64];
    for u in 0..8 {
        for v in 0..8 {
            let mut sum = 0.0f32;
            for y in 0..8 {
                sum += c[u][y] * tmp[y * 8 + v];
            }
            out[u * 8 + v] = sum;
        }
    }
    out
}

fn scale_quant_table(base: &[u32; 64], quality: u8) -> [u8; 64] {
    let q = u32::from(quality.clamp(1, 100));
    let scale = if q < 50 { 5000 / q } else { 200 - 2 * q };
    let mut out = [1u8; 64];
    for i in 0..64 {
        let val = (base[i] * scale + 50) / 100;
        out[i] = val.clamp(1, 255) as u8;
    }
    out
}

struct BitWriter<W: Write> {
    writer: BufWriter<W>,
    buf: u64,
    bits: u32,
}

impl<W: Write> BitWriter<W> {
    fn new(inner: W) -> Self {
        Self {
            writer: BufWriter::with_capacity(64 * 1024, inner),
            buf: 0,
            bits: 0,
        }
    }

    fn write_raw(&mut self, bytes: &[u8]) -> Result<(), StitchError> {
        self.writer.write_all(bytes).map_err(StitchError::Io)
    }

    #[inline]
    fn write_bits(&mut self, value: u16, count: u8) -> Result<(), StitchError> {
        let count_u32 = u32::from(count);
        let mask = (1u64 << count_u32) - 1;
        self.buf = (self.buf << count_u32) | (u64::from(value) & mask);
        self.bits += count_u32;
        while self.bits >= 8 {
            self.bits -= 8;
            let byte = ((self.buf >> self.bits) & 0xFF) as u8;
            self.writer.write_all(&[byte]).map_err(StitchError::Io)?;
            if byte == 0xFF {
                self.writer.write_all(&[0x00]).map_err(StitchError::Io)?;
            }
        }
        Ok(())
    }

    fn flush_bits_and_finish(mut self) -> Result<W, StitchError> {
        if self.bits > 0 {
            let pad = (8 - self.bits) as u8;
            let ones = (1u16 << pad) - 1;
            self.write_bits(ones, pad)?;
        }
        self.writer
            .write_all(&[0xFF, 0xD9])
            .map_err(StitchError::Io)?;
        self.writer.flush().map_err(StitchError::Io)?;
        self.writer
            .into_inner()
            .map_err(|e| StitchError::Io(e.into_error()))
    }
}

/// Streaming baseline JPEG encoder writing 16-row MCU bands directly to a `Write` sink.
pub struct StreamingJpegEncoder<W: Write> {
    bw: BitWriter<W>,
    width: u32,
    height: u32,
    rows_written: u32,
    /// Pending RGB24 rows buffered until a full 16-row MCU strip is ready.
    strip_buf: Vec<u8>,
    strip_rows: u32,
    q_luma_inv_zz: [f32; 64],
    q_chroma_inv_zz: [f32; 64],
    prev_dc: [i32; 3],
}

impl<W: Write> StreamingJpegEncoder<W> {
    /// Creates a new streaming JPEG encoder and immediately writes SOI, JFIF APP0, optional
    /// GPano XMP APP1, a comment, DQT, SOF0, DHT, and SOS headers.
    pub fn new(
        writer: W,
        width: u32,
        height: u32,
        quality: u8,
        gpano: Option<&GpanoMetadata>,
        comment: &str,
    ) -> Result<Self, StitchError> {
        if width == 0 || height == 0 {
            return Err(StitchError::InvalidConfig(
                "JPEG dimensions must be non-zero".to_string(),
            ));
        }
        if width > u32::from(u16::MAX) || height > u32::from(u16::MAX) {
            return Err(StitchError::InvalidConfig(format!(
                "JPEG dimensions {width}x{height} exceed standard 65535px SOF0 limit"
            )));
        }

        let q_luma = scale_quant_table(&STD_LUMA_QUANT, quality);
        let q_chroma = scale_quant_table(&STD_CHROMA_QUANT, quality);

        let mut q_luma_zz = [0u8; 64];
        let mut q_chroma_zz = [0u8; 64];
        let mut q_luma_inv_zz = [0.0f32; 64];
        let mut q_chroma_inv_zz = [0.0f32; 64];
        for k in 0..64 {
            let ql = q_luma[ZIGZAG[k]];
            let qc = q_chroma[ZIGZAG[k]];
            q_luma_zz[k] = ql;
            q_chroma_zz[k] = qc;
            q_luma_inv_zz[k] = 1.0 / f32::from(ql);
            q_chroma_inv_zz[k] = 1.0 / f32::from(qc);
        }

        let mut bw = BitWriter::new(writer);

        // SOI
        bw.write_raw(&[0xFF, 0xD8])?;
        // JFIF APP0
        bw.write_raw(&[
            0xFF, 0xE0, 0x00, 0x10, b'J', b'F', b'I', b'F', 0x00, 0x01, 0x01, 0x00, 0x00, 0x01,
            0x00, 0x01, 0x00, 0x00,
        ])?;
        // Optional GPano XMP APP1 (Immich / Google Photo Sphere compatible)
        if let Some(meta) = gpano {
            let app1 = meta.to_jpeg_app1_segment()?;
            bw.write_raw(&app1)?;
        }
        // COM
        bw.write_raw(&[0xFF, 0xFE])?;
        bw.write_raw(&((comment.len() + 2) as u16).to_be_bytes())?;
        bw.write_raw(comment.as_bytes())?;

        // DQT (0 = luma, 1 = chroma)
        write_dqt(&mut bw, 0, &q_luma_zz)?;
        write_dqt(&mut bw, 1, &q_chroma_zz)?;

        // SOF0 (Baseline DCT, 4:2:0 YCbCr)
        let h_be = (height as u16).to_be_bytes();
        let w_be = (width as u16).to_be_bytes();
        bw.write_raw(&[
            0xFF, 0xC0, 0x00, 0x11, 0x08, h_be[0], h_be[1], w_be[0], w_be[1], 0x03, //
            0x01, 0x22, 0x00, // Y: 2x2 sampling, Q0
            0x02, 0x11, 0x01, // Cb: 1x1 sampling, Q1
            0x03, 0x11, 0x01, // Cr: 1x1 sampling, Q1
        ])?;

        // DHT (standard Annex K tables)
        write_dht(&mut bw, 0x00, &BITS_DC_LUMA, &VAL_DC_LUMA)?;
        write_dht(&mut bw, 0x10, &BITS_AC_LUMA, &VAL_AC_LUMA)?;
        write_dht(&mut bw, 0x01, &BITS_DC_CHROMA, &VAL_DC_CHROMA)?;
        write_dht(&mut bw, 0x11, &BITS_AC_CHROMA, &VAL_AC_CHROMA)?;

        // SOS
        bw.write_raw(&[
            0xFF, 0xDA, 0x00, 0x0C, 0x03, //
            0x01, 0x00, // Y -> DC0/AC0
            0x02, 0x11, // Cb -> DC1/AC1
            0x03, 0x11, // Cr -> DC1/AC1
            0x00, 0x3F, 0x00,
        ])?;

        let row_bytes = width as usize * 3;
        Ok(Self {
            bw,
            width,
            height,
            rows_written: 0,
            strip_buf: vec![0u8; row_bytes * 16],
            strip_rows: 0,
            q_luma_inv_zz,
            q_chroma_inv_zz,
            prev_dc: [0; 3],
        })
    }

    /// Feeds one or more RGB24 rows (`rgb.len() == width * 3 * row_count`) into the stream.
    pub fn write_rows(&mut self, rgb: &[u8], row_count: u32) -> Result<(), StitchError> {
        let row_bytes = self.width as usize * 3;
        let expected = row_bytes * row_count as usize;
        if rgb.len() != expected {
            return Err(StitchError::Encode(format!(
                "Row slice length mismatch: got {}, expected {}",
                rgb.len(),
                expected
            )));
        }
        if self.rows_written + row_count > self.height {
            return Err(StitchError::Encode(
                "Attempted to write more rows than declared JPEG height".to_string(),
            ));
        }

        let mut src_offset = 0usize;
        for _ in 0..row_count {
            let dst_offset = self.strip_rows as usize * row_bytes;
            self.strip_buf[dst_offset..dst_offset + row_bytes]
                .copy_from_slice(&rgb[src_offset..src_offset + row_bytes]);
            src_offset += row_bytes;
            self.strip_rows += 1;
            self.rows_written += 1;

            if self.strip_rows == 16 {
                self.encode_mcu_strip(16)?;
                self.strip_rows = 0;
            }
        }
        Ok(())
    }

    /// Finalizes any trailing partial MCU strip, pads bits, writes EOI (`0xFF 0xD9`), and returns
    /// the inner writer.
    pub fn finish(mut self) -> Result<W, StitchError> {
        if self.rows_written != self.height {
            return Err(StitchError::Encode(format!(
                "Incomplete JPEG stream: wrote {} of {} rows",
                self.rows_written, self.height
            )));
        }
        if self.strip_rows > 0 {
            let valid = self.strip_rows;
            self.encode_mcu_strip(valid)?;
            self.strip_rows = 0;
        }
        self.bw.flush_bits_and_finish()
    }

    fn encode_mcu_strip(&mut self, valid_rows: u32) -> Result<(), StitchError> {
        let w = self.width as usize;
        let row_bytes = w * 3;
        let mcu_cols = self.width.div_ceil(16) as usize;
        let max_row = (valid_rows - 1) as usize;
        let tables = huff_tables();

        let mut y_blocks = [[0.0f32; 64]; 4];
        let mut cb_block = [0.0f32; 64];
        let mut cr_block = [0.0f32; 64];

        for mx in 0..mcu_cols {
            let x_base = mx * 16;

            // Convert 16x16 MCU to 4 Y blocks (8x8) and downsampled Cb/Cr blocks (8x8).
            for by in 0..8usize {
                let r0 = (by * 2).min(max_row);
                let r1 = (by * 2 + 1).min(max_row);
                let off_r0 = r0 * row_bytes;
                let off_r1 = r1 * row_bytes;

                for bx in 0..8usize {
                    let c0 = (x_base + bx * 2).min(w - 1);
                    let c1 = (x_base + bx * 2 + 1).min(w - 1);

                    let p00 = off_r0 + c0 * 3;
                    let p01 = off_r0 + c1 * 3;
                    let p10 = off_r1 + c0 * 3;
                    let p11 = off_r1 + c1 * 3;

                    let (y00, cb00, cr00) = rgb_to_ycbcr_shifted(
                        self.strip_buf[p00],
                        self.strip_buf[p00 + 1],
                        self.strip_buf[p00 + 2],
                    );
                    let (y01, cb01, cr01) = rgb_to_ycbcr_shifted(
                        self.strip_buf[p01],
                        self.strip_buf[p01 + 1],
                        self.strip_buf[p01 + 2],
                    );
                    let (y10, cb10, cr10) = rgb_to_ycbcr_shifted(
                        self.strip_buf[p10],
                        self.strip_buf[p10 + 1],
                        self.strip_buf[p10 + 2],
                    );
                    let (y11, cb11, cr11) = rgb_to_ycbcr_shifted(
                        self.strip_buf[p11],
                        self.strip_buf[p11 + 1],
                        self.strip_buf[p11 + 2],
                    );

                    // Place 4 luma samples into their respective 8x8 quadrant block.
                    let q_row = (by * 2) / 8;
                    let q_col = (bx * 2) / 8;
                    let blk_idx = q_row * 2 + q_col;
                    let ly = (by * 2) % 8;
                    let lx = (bx * 2) % 8;
                    y_blocks[blk_idx][ly * 8 + lx] = y00;
                    y_blocks[blk_idx][ly * 8 + lx + 1] = y01;
                    y_blocks[blk_idx][(ly + 1) * 8 + lx] = y10;
                    y_blocks[blk_idx][(ly + 1) * 8 + lx + 1] = y11;

                    let c_idx = by * 8 + bx;
                    cb_block[c_idx] = 0.25 * (cb00 + cb01 + cb10 + cb11);
                    cr_block[c_idx] = 0.25 * (cr00 + cr01 + cr10 + cr11);
                }
            }

            // Encode 4 Y blocks, then Cb, then Cr.
            for yb in &y_blocks {
                encode_block(
                    &mut self.bw,
                    yb,
                    &self.q_luma_inv_zz,
                    &mut self.prev_dc[0],
                    &tables.dc_luma,
                    &tables.ac_luma,
                )?;
            }
            encode_block(
                &mut self.bw,
                &cb_block,
                &self.q_chroma_inv_zz,
                &mut self.prev_dc[1],
                &tables.dc_chroma,
                &tables.ac_chroma,
            )?;
            encode_block(
                &mut self.bw,
                &cr_block,
                &self.q_chroma_inv_zz,
                &mut self.prev_dc[2],
                &tables.dc_chroma,
                &tables.ac_chroma,
            )?;
        }
        Ok(())
    }
}

#[inline]
fn rgb_to_ycbcr_shifted(r: u8, g: u8, b: u8) -> (f32, f32, f32) {
    let rf = f32::from(r);
    let gf = f32::from(g);
    let bf = f32::from(b);
    let y = 0.299 * rf + 0.587 * gf + 0.114 * bf - 128.0;
    let cb = -0.168_736 * rf - 0.331_264 * gf + 0.5 * bf;
    let cr = 0.5 * rf - 0.418_688 * gf - 0.081_312 * bf;
    (y, cb, cr)
}

#[inline]
fn magnitude_category(val: i32) -> (u8, u16) {
    if val == 0 {
        return (0, 0);
    }
    let abs_val = val.unsigned_abs();
    let cat = (32 - abs_val.leading_zeros()) as u8;
    let bits = if val > 0 {
        val as u16
    } else {
        (val + (1 << cat) - 1) as u16
    };
    (cat, bits)
}

fn encode_block<W: Write>(
    bw: &mut BitWriter<W>,
    block: &[f32; 64],
    q_inv_zz: &[f32; 64],
    prev_dc: &mut i32,
    dc_table: &[HuffCode; 16],
    ac_table: &[HuffCode; 256],
) -> Result<(), StitchError> {
    let dct = fdct_8x8(block);
    let mut zz = [0i32; 64];
    for k in 0..64 {
        zz[k] = (dct[ZIGZAG[k]] * q_inv_zz[k]).round() as i32;
    }

    // DC coefficient (differential)
    let dc = zz[0];
    let diff = dc - *prev_dc;
    *prev_dc = dc;
    let (dc_cat, dc_bits) = magnitude_category(diff);
    let dc_code = dc_table[dc_cat as usize];
    bw.write_bits(dc_code.code, dc_code.len)?;
    if dc_cat > 0 {
        bw.write_bits(dc_bits, dc_cat)?;
    }

    // AC coefficients (RLE + Huffman)
    let mut zero_run: u8 = 0;
    for &ac in &zz[1..64] {
        if ac == 0 {
            zero_run += 1;
            continue;
        }
        while zero_run >= 16 {
            let zrl = ac_table[0xF0];
            bw.write_bits(zrl.code, zrl.len)?;
            zero_run -= 16;
        }
        let (ac_cat, ac_bits) = magnitude_category(ac);
        let sym = ((zero_run << 4) | ac_cat) as usize;
        let ac_code = ac_table[sym];
        bw.write_bits(ac_code.code, ac_code.len)?;
        bw.write_bits(ac_bits, ac_cat)?;
        zero_run = 0;
    }

    if zero_run > 0 {
        let eob = ac_table[0x00];
        bw.write_bits(eob.code, eob.len)?;
    }
    Ok(())
}

fn write_dqt<W: Write>(bw: &mut BitWriter<W>, id: u8, q_zz: &[u8; 64]) -> Result<(), StitchError> {
    bw.write_raw(&[0xFF, 0xDB, 0x00, 0x43, id])?;
    bw.write_raw(q_zz)
}

fn write_dht<W: Write>(
    bw: &mut BitWriter<W>,
    table_info: u8,
    bits: &[u8; 16],
    vals: &[u8],
) -> Result<(), StitchError> {
    let len = (2 + 1 + 16 + vals.len()) as u16;
    bw.write_raw(&[0xFF, 0xC4])?;
    bw.write_raw(&len.to_be_bytes())?;
    bw.write_raw(&[table_info])?;
    bw.write_raw(bits)?;
    bw.write_raw(vals)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::gpano::extract_xmp_from_jpeg;

    #[test]
    fn streaming_jpeg_roundtrips_odd_dimensions_and_gpano_xmp() {
        let width = 123u32;
        let height = 77u32;
        let mut raw_rgb = vec![0u8; (width * height * 3) as usize];
        for y in 0..height {
            for x in 0..width {
                let idx = ((y * width + x) * 3) as usize;
                raw_rgb[idx] = ((x * 2) % 256) as u8;
                raw_rgb[idx + 1] = ((y * 3) % 256) as u8;
                raw_rgb[idx + 2] = ((x + y) % 256) as u8;
            }
        }

        let meta = GpanoMetadata::full_equirectangular(width, height, 42.0, Some(6));
        let mut enc = StreamingJpegEncoder::new(Vec::new(), width, height, 95, Some(&meta), "note")
            .expect("create encoder");
        // Stream in uneven chunks (11 rows at a time).
        let mut y = 0u32;
        while y < height {
            let h = 11.min(height - y);
            let start = (y * width * 3) as usize;
            let end = ((y + h) * width * 3) as usize;
            enc.write_rows(&raw_rgb[start..end], h).unwrap();
            y += h;
        }
        let jpeg_bytes = enc.finish().unwrap();

        // 1. Verify XMP APP1 is present and intact.
        let xmp = extract_xmp_from_jpeg(&jpeg_bytes)
            .unwrap()
            .expect("XMP APP1 must be embedded");
        assert!(xmp.contains("GPano:UsePanoramaViewer=\"True\""));
        assert!(xmp.contains("GPano:ProjectionType=\"equirectangular\""));

        // 2. Verify independent decoder (`image` / `zune-jpeg`) decodes the stream cleanly.
        let decoded = image::load_from_memory_with_format(&jpeg_bytes, image::ImageFormat::Jpeg)
            .expect("independent JPEG decoder must accept output")
            .to_rgb8();
        assert_eq!(decoded.dimensions(), (width, height));

        // 3. Verify pixel accuracy (high fidelity at Q=95).
        let mut abs_err_sum: u64 = 0;
        for (a, b) in raw_rgb.iter().zip(decoded.as_raw().iter()) {
            abs_err_sum += a.abs_diff(*b) as u64;
        }
        let mae = abs_err_sum as f64 / raw_rgb.len() as f64;
        assert!(mae < 3.5, "streaming JPEG roundtrip MAE too high: {mae:.2}");
    }
}
