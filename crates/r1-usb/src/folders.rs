//! Where the companion keeps things, from Windows' known folders rather than the environment, which can be unset or
//! point elsewhere. On macOS, all of it is in `~/Library/Application Support/r1os/companion`.
//!
//! A process inside a packaged (MSIX) app, such as a command the Claude desktop app runs, has its writes under
//! `AppData\Local` redirected to `AppData\Local\Packages\<app>\LocalCache\Local`, which nothing outside that app sees.
//! What's fetched there isn't found from another terminal (2026-10-14), so fetch from where it runs.

use std::path::PathBuf;

/// `%LOCALAPPDATA%\r1os\companion`: what the companion fetches (platform-tools, drivers, the backup's tools).
pub fn companion() -> PathBuf {
    local_app_data().join("r1os").join("companion")
}

/// `%APPDATA%\r1os\companion`: the companion's settings (its key, its R1s, `settings.json`, the backup folder).
pub fn settings() -> PathBuf {
    roaming_app_data().join("r1os").join("companion")
}

/// The user's roaming application data (`AppData\Roaming`).
pub fn roaming_app_data() -> PathBuf {
    #[cfg(windows)]
    if let Some(p) = known(&windows_sys::Win32::UI::Shell::FOLDERID_RoamingAppData) {
        return p;
    }
    std::env::var_os("APPDATA").map(PathBuf::from).unwrap_or_else(|| other_os("XDG_CONFIG_HOME", ".config", "Roaming"))
}

/// The user's local application data (`AppData\Local`).
pub fn local_app_data() -> PathBuf {
    #[cfg(windows)]
    if let Some(p) = known(&windows_sys::Win32::UI::Shell::FOLDERID_LocalAppData) {
        return p;
    }
    std::env::var_os("LOCALAPPDATA").map(PathBuf::from).unwrap_or_else(|| other_os("XDG_DATA_HOME", ".local/share", "Local"))
}

/// On macOS, `~/Library/Application Support`, whatever [xdg] says: a terminal may set it, and the Finder doesn't, so the
/// app would have two homes. Elsewhere off Windows (with no `APPDATA`/`LOCALAPPDATA` set), the XDG folder [xdg] names, else [fallback] in the home folder
/// (issue #1: `~/AppData/Local` on Linux). On Windows, `AppData\<windows>`.
fn other_os(xdg: &str, fallback: &str, windows: &str) -> PathBuf {
    if cfg!(windows) {
        return home().join("AppData").join(windows);
    }
    if cfg!(target_os = "macos") {
        return home().join("Library").join("Application Support");
    }
    std::env::var_os(xdg).map(PathBuf::from).filter(|p| p.is_absolute()).unwrap_or_else(|| home().join(fallback))
}

/// The user's Documents, wherever Windows keeps it.
pub fn documents() -> PathBuf {
    #[cfg(windows)]
    if let Some(p) = known(&windows_sys::Win32::UI::Shell::FOLDERID_Documents) {
        return p;
    }
    home().join("Documents")
}

fn home() -> PathBuf {
    std::env::var_os("USERPROFILE").or_else(|| std::env::var_os("HOME")).map(PathBuf::from).unwrap_or_else(std::env::temp_dir)
}

#[cfg(windows)]
fn known(id: &windows_sys::core::GUID) -> Option<PathBuf> {
    use std::os::windows::ffi::OsStringExt;
    use windows_sys::Win32::System::Com::CoTaskMemFree;
    use windows_sys::Win32::UI::Shell::{KF_FLAG_DEFAULT, SHGetKnownFolderPath};
    let mut p: *mut u16 = std::ptr::null_mut();
    // SAFETY: the path Windows gives back is NUL-terminated, and freed here whatever the result.
    unsafe {
        let hr = SHGetKnownFolderPath(id, KF_FLAG_DEFAULT as _, std::ptr::null_mut(), &mut p);
        let out = (hr >= 0 && !p.is_null()).then(|| {
            let len = (0..).take_while(|&i| *p.add(i) != 0).count();
            PathBuf::from(std::ffi::OsString::from_wide(std::slice::from_raw_parts(p, len)))
        });
        CoTaskMemFree(p as _);
        out
    }
}

#[cfg(test)]
mod tests {
    #[cfg(target_os = "macos")]
    #[test]
    fn one_home_on_a_mac() {
        assert_eq!(super::companion(), super::settings());
        assert!(super::companion().ends_with("Library/Application Support/r1os/companion"));
    }

    #[test]
    fn known_folders_without_the_environment() {
        // Windows answers whatever the environment says.
        let (local, docs) = (super::local_app_data(), super::documents());
        assert!(local.is_absolute() && docs.is_absolute());
        assert!(super::companion().ends_with("r1os/companion") || super::companion().ends_with(r"r1os\companion"));
    }
}
