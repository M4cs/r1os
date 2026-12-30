//! Finding the CLIs on this computer (`claude`, `codex`), and the PATH they run with.
//!
//! An app opened from the Finder (or at login) gets macOS's bare PATH (`/usr/bin:/bin:/usr/sbin:/sbin`), without
//! Homebrew, npm or a version manager's folders. So off Windows the login shell is asked for its own, once, and the usual
//! folders are added in case it doesn't say.

use std::ffi::OsString;
use std::path::PathBuf;
use std::sync::LazyLock;

static PATH: LazyLock<OsString> = LazyLock::new(find_path);

/// Starts finding the PATH now, off the caller's thread: the login shell can take a second.
pub fn warm() {
    std::thread::spawn(|| LazyLock::force(&PATH));
}

/// The PATH to look for the CLIs on, and to run them with (npm's need `node`).
pub fn path() -> &'static OsString {
    &PATH
}

/// `name` in each folder of [`path`], where it is a file.
#[cfg(not(windows))]
pub fn on_path(name: &str) -> impl Iterator<Item = PathBuf> {
    std::env::split_paths(path()).map(move |d| d.join(name)).filter(|p| p.is_file())
}

/// The user's home folder.
pub fn home() -> Option<PathBuf> {
    std::env::var_os(if cfg!(windows) { "USERPROFILE" } else { "HOME" }).map(PathBuf::from)
}

#[cfg(windows)]
fn find_path() -> OsString {
    std::env::var_os("PATH").unwrap_or_default()
}

#[cfg(not(windows))]
fn find_path() -> OsString {
    let mut dirs: Vec<PathBuf> = Vec::new();
    let mut add = |list: &mut dyn Iterator<Item = PathBuf>| {
        for d in list {
            if d.is_absolute() && !dirs.contains(&d) {
                dirs.push(d);
            }
        }
    };
    if let Some(p) = shell_path() {
        add(&mut std::env::split_paths(&p));
    }
    add(&mut std::env::split_paths(&std::env::var_os("PATH").unwrap_or_default()));
    if let Some(h) = home() {
        add(&mut [".local/bin", ".bun/bin", ".npm-global/bin", ".volta/bin"].iter().map(|d| h.join(d)));
    }
    add(&mut ["/opt/homebrew/bin", "/usr/local/bin", "/usr/bin", "/bin", "/usr/sbin", "/sbin"].iter().map(PathBuf::from));
    std::env::join_paths(dirs).unwrap_or_default()
}

/// The login shell's PATH, or None if it doesn't answer within a few seconds.
#[cfg(not(windows))]
fn shell_path() -> Option<String> {
    use std::io::Read;
    use std::process::{Command, Stdio};
    use std::time::{Duration, Instant};
    let shell = std::env::var("SHELL").ok().filter(|s| s.starts_with('/')).unwrap_or_else(|| "/bin/zsh".into());
    // Between marks: a profile may print things of its own. `printenv`, not `$PATH`: in fish that's a list.
    let mut child = Command::new(shell)
        .args(["-ilc", "echo r1os-path-start; printenv PATH; echo r1os-path-end"])
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::null())
        .spawn()
        .ok()?;
    let mut out = child.stdout.take()?;
    // Read on a thread of its own: something the profile left running could hold the pipe open.
    let (tx, rx) = std::sync::mpsc::channel();
    std::thread::spawn(move || {
        let (mut text, mut buf) = (Vec::new(), [0u8; 4096]);
        while let Ok(n) = out.read(&mut buf) {
            if n == 0 {
                break;
            }
            text.extend_from_slice(&buf[..n]);
            if let Some(p) = between_marks(&String::from_utf8_lossy(&text)) {
                let _ = tx.send(p);
                break;
            }
        }
    });
    let found = rx.recv_timeout(Duration::from_secs(4)).ok();
    let until = Instant::now() + Duration::from_millis(500);
    while matches!(child.try_wait(), Ok(None)) {
        if Instant::now() > until {
            let _ = child.kill();
            let _ = child.wait();
            break;
        }
        std::thread::sleep(Duration::from_millis(20));
    }
    found
}

#[cfg(not(windows))]
fn between_marks(text: &str) -> Option<String> {
    let (_, rest) = text.split_once("r1os-path-start\n")?;
    let (path, _) = rest.split_once("\nr1os-path-end")?;
    let path = path.trim();
    (!path.is_empty()).then(|| path.to_owned())
}

/// What this computer calls itself.
pub fn computer_name() -> String {
    static NAME: LazyLock<String> = LazyLock::new(|| {
        let said = |cmd: &str, args: &[&str]| {
            let out = std::process::Command::new(cmd).args(args).output().ok().filter(|o| o.status.success())?;
            Some(String::from_utf8_lossy(&out.stdout).trim().to_owned()).filter(|s| !s.is_empty())
        };
        let name = if cfg!(windows) {
            std::env::var("COMPUTERNAME").ok()
        } else if cfg!(target_os = "macos") {
            // System Settings › General › About's name.
            said("/usr/sbin/scutil", &["--get", "ComputerName"])
        } else {
            said("hostname", &[])
        };
        name.unwrap_or_else(|| "this computer".into())
    });
    NAME.clone()
}

#[cfg(all(test, not(windows)))]
mod tests {
    use super::*;

    #[test]
    fn a_path_among_a_profile_s_own_words() {
        assert_eq!(between_marks("welcome!\nr1os-path-start\n/a:/b\nr1os-path-end\nbye").as_deref(), Some("/a:/b"));
        assert_eq!(between_marks("welcome!\nr1os-path-start\n/a:/b"), None, "not all of it yet");
        assert_eq!(between_marks("r1os-path-start\n\nr1os-path-end"), None);
    }

    /// What's on this computer: `env -i HOME="$HOME" SHELL="$SHELL" PATH=/usr/bin:/bin <the test binary> --ignored --nocapture`
    /// looks as the app does when the Finder opens it.
    #[test]
    #[ignore = "looks at this computer's own CLIs"]
    fn the_clis_here() {
        println!("claude: {:?}", on_path("claude").next());
        println!("codex: {:?}", crate::codex::find());
        println!("name known: {}", computer_name() != "this computer");
    }

    #[test]
    fn the_usual_folders_are_always_there() {
        let dirs: Vec<_> = std::env::split_paths(path()).collect();
        assert!(dirs.contains(&PathBuf::from("/usr/bin")) && dirs.contains(&PathBuf::from("/opt/homebrew/bin")));
    }
}
