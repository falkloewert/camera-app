//! Only what brush-vfs compiles against. We always open a dataset by path, so nothing here is ever called.

use std::io;
use std::path::PathBuf;
use tokio::io::{AsyncRead, Empty};

#[derive(Debug)]
pub struct PickFileError;

impl std::fmt::Display for PickFileError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str("this build has no file picker")
    }
}

impl std::error::Error for PickFileError {}

impl From<io::Error> for PickFileError {
    fn from(_: io::Error) -> Self {
        Self
    }
}

pub struct PickedFile<R: AsyncRead + Unpin> {
    pub name: String,
    pub reader: R,
}

pub async fn pick_file() -> Result<PickedFile<Empty>, PickFileError> {
    Err(PickFileError)
}

pub async fn pick_directory() -> Result<PathBuf, PickFileError> {
    Err(PickFileError)
}

pub async fn save_file(_name: &str, _data: Vec<u8>) -> Result<(), PickFileError> {
    Err(PickFileError)
}
