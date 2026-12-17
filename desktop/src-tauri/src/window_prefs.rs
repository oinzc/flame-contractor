use serde::{Deserialize, Serialize};
use std::fs;
use std::io;
use std::path::Path;

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct WindowPrefs {
    pub close_to_tray: bool,
}

impl WindowPrefs {
    pub fn load(data_dir: &Path) -> Self {
        fs::read(data_dir.join("desktop_window.json"))
            .ok()
            .and_then(|bytes| serde_json::from_slice(&bytes).ok())
            .unwrap_or(Self {
                close_to_tray: true,
            })
    }

    pub fn set_close_to_tray(&mut self, data_dir: &Path, enabled: bool) -> io::Result<bool> {
        let next = Self {
            close_to_tray: enabled,
        };
        let pending = data_dir.join("desktop_window.json.tmp");
        fs::write(&pending, serde_json::to_vec(&next)?)?;
        fs::rename(&pending, data_dir.join("desktop_window.json"))?;
        *self = next;
        Ok(enabled)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn close_policy_defaults_to_tray_and_survives_restart() {
        let dir = std::env::temp_dir().join(format!("flame-window-{}", rand::random::<u64>()));
        let mut prefs = WindowPrefs::load(&dir);
        assert!(prefs.close_to_tray);
        assert!(prefs.set_close_to_tray(&dir, false).is_err());
        assert!(prefs.close_to_tray);
        fs::create_dir(&dir).unwrap();
        assert!(!prefs.set_close_to_tray(&dir, false).unwrap());
        assert!(!WindowPrefs::load(&dir).close_to_tray);
        assert!(prefs.set_close_to_tray(&dir, true).unwrap());
        assert!(WindowPrefs::load(&dir).close_to_tray);
        let path = dir.join("desktop_window.json");
        fs::write(&path, "{").unwrap();
        assert!(WindowPrefs::load(&dir).close_to_tray);
        fs::remove_file(path).unwrap();
        fs::remove_dir(dir).unwrap();
    }
}
