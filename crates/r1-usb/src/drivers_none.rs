//! The R1's drivers, off Windows: none. macOS and Linux reach the R1's bootloader and adb over USB as it is, and give the
//! preloader's port their own serial driver. So nothing's ever missing, and there's nothing to install or undo.
//! The same names as Windows' `drivers.rs`, so what uses them needn't ask which system it's on.

use anyhow::{Result, bail};
use std::path::{Path, PathBuf};

pub struct Extras<'a> {
    pub mtk_exe: Option<&'a Path>,
    pub usbdk_msi: Option<&'a Path>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, serde::Serialize)]
pub struct Status {
    pub r1: bool,
    pub mtk: bool,
}

/// What the R1 needs is there already.
pub fn status() -> Result<Status> {
    Ok(Status { r1: true, mtk: true })
}

pub fn fetch_mtk(_dir: &Path) -> Result<PathBuf> {
    bail!("only Windows needs a driver for the R1")
}

pub fn install(_dir: &Path, _extras: Extras<'_>) -> Result<String> {
    bail!("only Windows needs a driver for the R1")
}

pub fn undo(_dir: &Path) -> Result<String> {
    bail!("there's no driver to take out: only Windows needs one")
}
