use std::{
    fs::OpenOptions,
    io::Write,
    path::{Path, PathBuf},
};
use tauri::Manager;

#[derive(serde::Deserialize, Clone, Copy)]
#[serde(rename_all = "lowercase")]
pub enum Format {
    Txt,
    Srt,
    Json,
}

// A fixed directory and allowlisted extensions keep paths out of the webview API.
fn save(directory: &Path, format: Format, text: &str) -> std::io::Result<PathBuf> {
    let extension = match format {
        Format::Txt => "txt",
        Format::Srt => "srt",
        Format::Json => "json",
    };
    std::fs::create_dir_all(directory)?;
    let time = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .unwrap_or_default();
    let path = directory.join(format!("Booth-{}.{extension}", time.as_millis()));
    let mut options = OpenOptions::new();
    options.write(true).create_new(true);
    #[cfg(unix)]
    {
        use std::os::unix::fs::OpenOptionsExt;
        options.mode(0o600);
    }
    options.open(&path)?.write_all(text.as_bytes())?;
    Ok(path)
}

#[tauri::command]
pub fn export_history(
    app: tauri::AppHandle,
    format: Format,
    text: String,
) -> Result<String, String> {
    let directory = app.path().download_dir().map_err(|e| e.to_string())?;
    let path = save(&directory, format, &text).map_err(|e| format!("无法写入下载目录。{e}"))?;
    Ok(path.file_name().unwrap().to_string_lossy().into_owned())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn safe_name_and_utf8() {
        let dir = tempfile::tempdir().unwrap();
        let path = save(dir.path(), Format::Srt, "译文").unwrap();
        assert_eq!(path.parent(), Some(dir.path()));
        assert_eq!(path.extension().unwrap(), "srt");
        assert_eq!(std::fs::read_to_string(path).unwrap(), "译文");
        assert!(serde_json::from_str::<Format>(r#""../bad""#).is_err());
    }
}
