//! OCR local das imagens do histórico, para a busca achar prints pelo texto.
//! Usa o Tesseract instalado no PC em processo separado (prioridade baixa, um núcleo): a
//! imagem vai pelo stdin, nada é gravado em disco nem sai do aparelho, e a RAM do OCR
//! volta ao sistema quando o processo termina (o motor continua leve).
//! Uma thread só, acordada a cada mudança no histórico; lê a imagem mais nova primeiro.
use renanclip_core::Engine;
use serde_json::Value;
use std::io::{Read, Write};
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::sync::mpsc::{channel, Receiver, RecvTimeoutError, Sender};
use std::sync::{Arc, Mutex, OnceLock};
use std::time::{Duration, Instant};

const TIMEOUT: Duration = Duration::from_secs(60);
const MAX_CHARS: usize = 20_000;
const RECHECK: Duration = Duration::from_secs(60);

struct Tess {
    exe: PathBuf,
    langs: String,
}

#[derive(Debug)]
enum Fail {
    /// O Tesseract sumiu ou não abriu (desinstalado, sem permissão, sem recursos): não marca
    /// a imagem, tenta achar de novo depois.
    Missing,
    /// Imagem ilegível, travou ou deu erro: marca como lida (sem texto) para não repetir.
    Bad(String),
}

static FOUND: Mutex<(Option<Arc<Tess>>, Option<Instant>)> = Mutex::new((None, None));
static WAKE: OnceLock<Sender<()>> = OnceLock::new();

fn candidates() -> Vec<PathBuf> {
    if let Some(p) = std::env::var_os("RENANCLIP_TESSERACT") {
        return vec![PathBuf::from(p)];
    }
    let mut v = vec![PathBuf::from(if cfg!(windows) { "tesseract.exe" } else { "tesseract" })];
    if cfg!(windows) {
        // instalador do UB Mannheim: para todos (Program Files) ou só para o usuário
        for (var, sub) in [("ProgramFiles", ""), ("ProgramFiles(x86)", ""), ("LOCALAPPDATA", "Programs")] {
            if let Some(b) = std::env::var_os(var) {
                v.push(PathBuf::from(b).join(sub).join("Tesseract-OCR").join("tesseract.exe"));
            }
        }
    }
    v
}

fn command(exe: &Path) -> Command {
    let mut c = Command::new(exe);
    c.env("OMP_THREAD_LIMIT", "1").stdin(Stdio::null()).stdout(Stdio::piped()).stderr(Stdio::null());
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        const CREATE_NO_WINDOW: u32 = 0x0800_0000;
        const BELOW_NORMAL_PRIORITY_CLASS: u32 = 0x0000_4000;
        c.creation_flags(CREATE_NO_WINDOW | BELOW_NORMAL_PRIORITY_CLASS);
    }
    #[cfg(target_os = "linux")]
    {
        use std::os::unix::process::CommandExt;
        // SAFETY: só chama nice(2), que é async-signal-safe, entre o fork e o exec
        unsafe {
            c.pre_exec(|| {
                libc::nice(10);
                Ok(())
            });
        }
    }
    c
}

/// Escolhe os idiomas instalados: português e inglês quando houver.
fn pick_langs(list: &str) -> Option<String> {
    let have: Vec<&str> = list.lines().skip(1).map(str::trim).filter(|l| !l.is_empty() && !l.contains(' ')).collect();
    let want: Vec<&str> = ["por", "eng"].into_iter().filter(|l| have.contains(l)).collect();
    if !want.is_empty() {
        return Some(want.join("+"));
    }
    have.into_iter().find(|l| *l != "osd").map(str::to_string)
}

/// Sem o executável não cria processo: sem Tesseract, a procura de cada minuto é só um `stat`.
fn exists(exe: &Path) -> bool {
    if exe.components().count() > 1 {
        return exe.is_file();
    }
    std::env::var_os("PATH").is_some_and(|p| std::env::split_paths(&p).any(|d| d.join(exe).is_file()))
}

fn detect() -> Option<Tess> {
    for exe in candidates().into_iter().filter(|e| exists(e)) {
        let Ok(out) = command(&exe).arg("--list-langs").output() else { continue };
        if let Some(langs) = pick_langs(&String::from_utf8_lossy(&out.stdout)) {
            return Some(Tess { exe, langs });
        }
    }
    None
}

/// Tesseract encontrado (procura de novo a cada minuto enquanto não houver). Só a thread
/// "ocr" chama: o processo de detecção nunca roda no caminho da janela.
fn tess() -> Option<Arc<Tess>> {
    {
        let g = FOUND.lock().unwrap_or_else(|e| e.into_inner());
        if g.0.is_some() || g.1.is_some_and(|t| t.elapsed() < RECHECK) {
            return g.0.clone();
        }
    }
    let found = detect().map(Arc::new); // fora do lock: `available()` não espera o processo
    let had = std::mem::replace(&mut *FOUND.lock().unwrap_or_else(|e| e.into_inner()), (found.clone(), Some(Instant::now())));
    if had.0.is_some() != found.is_some() {
        crate::host::emit("settings", Value::Null); // a janela relê `info.ocr` (dica e "na fila")
    }
    found
}

fn forget() {
    *FOUND.lock().unwrap_or_else(|e| e.into_inner()) = (None, Some(Instant::now()));
    crate::host::emit("settings", Value::Null);
}

/// Para a janela: só lê o que a thread "ocr" já detectou.
pub fn available() -> bool {
    FOUND.lock().unwrap_or_else(|e| e.into_inner()).0.is_some()
}

/// Espaços e quebras viram um espaço só: a busca acha "nota fiscal" mesmo quebrado em linhas.
fn clean(raw: &str) -> String {
    raw.split_whitespace().collect::<Vec<_>>().join(" ").chars().take(MAX_CHARS).collect()
}

impl Tess {
    fn read(&self, png: Vec<u8>) -> Result<String, Fail> {
        let mut child = command(&self.exe)
            .args(["stdin", "stdout", "-l", &self.langs])
            .stdin(Stdio::piped())
            .spawn()
            .map_err(|_| Fail::Missing)?; // falha ao abrir o processo não é defeito da imagem
        let mut sin = child.stdin.take().expect("stdin piped");
        let mut sout = child.stdout.take().expect("stdout piped");
        let (tx, rx) = channel();
        // o Tesseract lê a imagem inteira antes de escrever: uma thread faz as duas coisas
        std::thread::spawn(move || {
            let _ = sin.write_all(&png);
            drop(sin);
            let mut b = Vec::new();
            let _ = sout.read_to_end(&mut b);
            let _ = tx.send(b);
        });
        // o stdout fecha quando o Tesseract termina; sem resposta no prazo, mata o processo
        let Ok(out) = rx.recv_timeout(TIMEOUT) else {
            let _ = child.kill();
            let _ = child.wait();
            return Err(Fail::Bad("tempo esgotado".into()));
        };
        let status = child.wait().map_err(|e| Fail::Bad(e.to_string()))?;
        if !status.success() {
            return Err(Fail::Bad(format!("saiu com {status}")));
        }
        Ok(clean(&String::from_utf8_lossy(&out)))
    }
}

/// Acorda a fila (nova imagem, ajuste ligado de novo).
pub fn wake() {
    if let Some(t) = WAKE.get() {
        let _ = t.send(());
    }
}

pub fn start(e: Engine) {
    let (tx, rx) = channel();
    let _ = WAKE.set(tx);
    let _ = std::thread::Builder::new().name("ocr".into()).spawn(move || worker(e, rx));
}

fn worker(e: Engine, rx: Receiver<()>) {
    tess(); // a janela já sabe se há Tesseract ao abrir
    std::thread::sleep(Duration::from_secs(5)); // não disputa CPU com o início do app
    loop {
        drain(&e);
        // acorda a cada cópia; e a cada minuto, para notar um Tesseract instalado depois
        if rx.recv_timeout(RECHECK) == Err(RecvTimeoutError::Disconnected) {
            return;
        }
        while rx.try_recv().is_ok() {} // várias cópias seguidas = uma rodada
    }
}

fn drain(e: &Engine) {
    while e.settings().ocr_images {
        let Some(t) = tess() else { return };
        let Some(id) = e.store().ocr_next() else { return };
        crate::host::emit("ocr", Value::String(id.clone())); // a janela gira só nesta
        let text = match e.store().blob(&id).map(|png| t.read(png)) {
            Some(Ok(s)) => s,
            Some(Err(Fail::Missing)) => {
                forget();
                return;
            }
            Some(Err(Fail::Bad(why))) => {
                eprintln!("renanclip: OCR de {id} falhou: {why}");
                String::new()
            }
            None => String::new(), // imagem sumiu entre a fila e a leitura
        };
        match e.store().set_ocr(&id, &text) {
            Ok(true) => {
                if !e.settings().ocr_images {
                    // desligado durante a leitura: o ajuste já limpou o resto, limpa este também
                    let _ = e.store().clear_ocr();
                    return;
                }
                crate::host::emit("history", Value::Null)
            }
            Ok(false) => {}
            Err(err) => {
                // sem isto a mesma imagem voltaria da fila e o Tesseract rodaria sem parar
                eprintln!("renanclip: não gravou o OCR de {id}: {err}");
                return;
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn langs_prefer_portuguese_and_english() {
        let l = "List of available languages in \"/usr/share/tessdata/\" (3):\neng\nosd\npor\n";
        assert_eq!(pick_langs(l).as_deref(), Some("por+eng"));
        assert_eq!(pick_langs("List (2):\nosd\ndeu\n").as_deref(), Some("deu"));
        assert_eq!(pick_langs("List (1):\nosd\n"), None);
        assert_eq!(pick_langs(""), None);
    }

    #[test]
    fn clean_joins_lines_and_caps_size() {
        assert_eq!(clean("  Nota\n\nfiscal  4521\n\u{c}"), "Nota fiscal 4521");
        assert_eq!(clean(&"a ".repeat(30_000)).chars().count(), MAX_CHARS);
    }

    /// Roda só com o Tesseract instalado (ou `RENANCLIP_TESSERACT` apontando para ele).
    #[test]
    fn reads_text_from_png_when_tesseract_exists() {
        let Some(t) = detect() else {
            eprintln!("Tesseract ausente: teste de leitura pulado");
            return;
        };
        let png = include_bytes!("../tests/ocr-amostra.png");
        let s = t.read(png.to_vec()).expect("OCR");
        let f = renanclip_core::store::fold(&s);
        assert!(f.contains("reuniao de conciliacao"), "lido: {s}");
        assert!(f.contains("4521"), "lido: {s}");
        // lixo no lugar da imagem: falha "ruim" (marca como lida), nunca "Tesseract sumiu"
        assert!(!matches!(t.read(b"isto nao e png".to_vec()), Err(Fail::Missing)));
    }
}
