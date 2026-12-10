use crate::{
    AppWindow, DeliveriesState, FilesCrumbRow, FilesDownloadRow, FilesEntryRow, FilesRootRow,
    FilesState, deliveries,
    feature::{AppSnapshot, FeatureContext},
    state::Event,
    update_ui,
};
use slint::{ComponentHandle, ModelRc, VecModel};
use std::{
    collections::HashSet,
    path::{Path, PathBuf},
    sync::Arc,
};
use tokio::sync::{mpsc, oneshot};
use zaplaud_core::{
    api::HabblaudApi,
    error::Error,
    model::{FileListing, FileRoot, SessionKey},
};

pub(crate) enum Command {
    Deliveries(deliveries::Command),
    Open,
    Close,
    /// Recarrega a pasta atual (ou as raízes, se ainda não vieram).
    Reload,
    Root(usize),
    Navigate(String),
    Activate(usize),
    Parent,
    Roots(u64, Result<Vec<FileRoot>, Error>),
    Listed(u64, Result<FileListing, Error>),
    Progress(i32, u64, Option<u64>),
    Finished(i32, String, Outcome),
    Cancel(i32),
    /// Baixa de novo uma linha que falhou.
    Retry(i32),
    /// Baixa de novo um arquivo concluído, numa cópia nova.
    Redownload(i32),
    OpenDownload(i32, bool),
    /// Tira da lista os downloads parados; `true` para os da janela de entregas.
    ClearDownloads(bool),
    /// Arquivo do servidor tocado num link da conversa (caminho absoluto no host).
    DownloadLink(String),
}
/// Como a transferência terminou; o cancelamento só vale se nada foi publicado.
pub(crate) enum Outcome {
    Done,
    Cancelled,
    Failed(Error),
}
/// O que se baixa; com a origem, identifica um download em andamento.
#[derive(Clone, Debug, PartialEq)]
enum Source {
    File(String),
    Delivery(String),
}
struct Download {
    id: i32,
    requested: String,
    origin: String,
    /// Sessão da janela de entregas que pediu o anexo; só ela é recarregada se o anexo sumiu.
    scope: Option<SessionKey>,
    source: Source,
    path: PathBuf,
    name: String,
    status: String,
    progress: f32,
    running: bool,
    cancelling: bool,
    done: bool,
    failed: bool,
    retryable: bool,
    cancel: Option<oneshot::Sender<()>>,
    task: Option<tokio::task::JoinHandle<()>>,
}
impl Download {
    fn is_delivery(&self) -> bool {
        matches!(self.source, Source::Delivery(_))
    }
    /// Pede o cancelamento; a linha só muda de estado quando a transferência responde.
    fn request_cancel(&mut self) -> bool {
        if !self.running || self.cancelling {
            return false;
        }
        self.cancelling = true;
        self.status = crate::strings::FILES_CANCELLED.into();
        if let Some(cancel) = self.cancel.take() {
            let _ = cancel.send(());
        }
        true
    }
    /// Estado final. Arquivo já publicado ganha de um cancelamento pedido em cima da hora.
    fn finish(&mut self, outcome: Outcome) {
        if !self.running {
            return;
        }
        self.running = false;
        self.cancel = None;
        match outcome {
            Outcome::Done => {
                self.done = true;
                self.progress = 1.;
                self.status = crate::strings::FILES_COMPLETED.into();
            }
            Outcome::Cancelled | Outcome::Failed(_) if self.cancelling => {
                self.status = crate::strings::FILES_CANCELLED.into();
            }
            Outcome::Cancelled => self.status = crate::strings::FILES_CANCELLED.into(),
            Outcome::Failed(error) => {
                self.failed = true;
                // Anexo que o servidor não conhece mais não adianta tentar de novo.
                self.retryable = !(self.is_delivery()
                    && matches!(error, Error::Api { status: 404, .. }));
                self.status = error_text(&error);
            }
        }
    }
}
fn is_running(downloads: &[Download], origin: &str, source: &Source) -> bool {
    downloads
        .iter()
        .any(|d| d.running && d.origin == origin && d.source == *source)
}
fn busy_deliveries(downloads: &[Download], origin: &str) -> HashSet<String> {
    downloads
        .iter()
        .filter(|d| d.running && d.origin == origin)
        .filter_map(|d| match &d.source {
            Source::Delivery(id) => Some(id.clone()),
            Source::File(_) => None,
        })
        .collect()
}
#[derive(Default)]
struct Browser {
    visible: bool,
    /// Só o painel de downloads (link tocado na conversa), sem a árvore.
    downloads_only: bool,
    origin: String,
    /// Próximo `Navigate` é um recarregar: mantém a lista visível enquanto carrega.
    keep_next: bool,
    refreshing: bool,
    /// Falha ao recarregar: segue a lista antiga com aviso.
    stale: bool,
    loading: bool,
    error: String,
    roots: Vec<FileRoot>,
    root: usize,
    path: String,
    listing: Option<FileListing>,
    generation: u64,
}

pub fn setup(window: &AppWindow, context: &FeatureContext) {
    let (send, receive) = mpsc::unbounded_channel();
    deliveries::setup(window, &send);
    let global = window.global::<FilesState>();
    global.set_title(crate::strings::FILES_TITLE.into());
    global.set_root_label(crate::strings::FILES_ROOT.into());
    global.set_loading_label(crate::strings::FILES_LOADING.into());
    global.set_empty_label(crate::strings::FILES_EMPTY.into());
    global.set_close_label(crate::strings::FILES_CLOSE.into());
    global.set_parent_label(crate::strings::FILES_PARENT.into());
    global.set_download_label(crate::strings::FILES_DOWNLOAD.into());
    global.set_downloads_label(crate::strings::FILES_DOWNLOADS.into());
    global.set_clear_label(crate::strings::FILES_DOWNLOADS_CLEAR.into());
    global.set_reload_label(crate::strings::DELIVERIES_REFRESH.into());
    global.set_download_again_label(crate::strings::FILES_DOWNLOAD_AGAIN.into());
    global.set_retry_label(crate::strings::FILES_RETRY.into());
    global.set_open_label(crate::strings::FILES_OPEN.into());
    global.set_show_folder_label(crate::strings::FILES_SHOW_FOLDER.into());
    let sender = send.clone();
    global.on_open(move || {
        let _ = sender.send(Command::Open);
    });
    let sender = send.clone();
    global.on_reload(move || {
        let _ = sender.send(Command::Reload);
    });
    let sender = send.clone();
    global.on_redownload(move |id| {
        let _ = sender.send(Command::Redownload(id));
    });
    let sender = send.clone();
    global.on_retry(move |id| {
        let _ = sender.send(Command::Retry(id));
    });
    let sender = send.clone();
    global.on_close(move || {
        let _ = sender.send(Command::Close);
    });
    let sender = send.clone();
    global.on_root_chosen(move |index| {
        if index >= 0 {
            let _ = sender.send(Command::Root(index as usize));
        }
    });
    let sender = send.clone();
    global.on_navigate(move |path| {
        let _ = sender.send(Command::Navigate(path.into()));
    });
    let sender = send.clone();
    global.on_activate(move |index| {
        if index >= 0 {
            let _ = sender.send(Command::Activate(index as usize));
        }
    });
    let sender = send.clone();
    global.on_parent(move || {
        let _ = sender.send(Command::Parent);
    });
    let sender = send.clone();
    global.on_cancel(move |id| {
        let _ = sender.send(Command::Cancel(id));
    });
    let sender = send.clone();
    global.on_open_download(move |id, folder| {
        let _ = sender.send(Command::OpenDownload(id, folder));
    });
    let sender = send.clone();
    global.on_clear_downloads(move || {
        let _ = sender.send(Command::ClearDownloads(false));
    });
    let sender = send.clone();
    global.on_download_link(move |path| {
        let _ = sender.send(Command::DownloadLink(path.into()));
    });
    let weak = window.as_weak();
    let snapshots = context.snapshots.subscribe();
    let commands = context.commands.clone();
    context
        .runtime
        .spawn(run(weak, snapshots, commands, send, receive));
}

async fn run(
    weak: slint::Weak<AppWindow>,
    mut snapshots: tokio::sync::broadcast::Receiver<Arc<AppSnapshot>>,
    commands: mpsc::UnboundedSender<Event>,
    send: mpsc::UnboundedSender<Command>,
    mut receive: mpsc::UnboundedReceiver<Command>,
) {
    let mut snapshot: Option<Arc<AppSnapshot>> = None;
    let mut browser = Browser::default();
    let mut deliveries = deliveries::Controller::default();
    let mut api: Option<HabblaudApi> = None;
    let mut request: Option<tokio::task::JoinHandle<()>> = None;
    let mut downloads: Vec<Download> = Vec::new();
    let mut next_id = 0i32;
    loop {
        let command = tokio::select! {
            value = snapshots.recv() => {
                match value {
                    Ok(value) => {
                        if deliveries.selection_changed(&value) {
                            deliveries.close(&weak);
                        }
                        snapshot = Some(value);
                    }
                    Err(tokio::sync::broadcast::error::RecvError::Lagged(_)) => {}
                    Err(_) => break,
                }
                continue;
            }
            value=receive.recv()=>{let Some(value)=value else {break};value}
        };
        let progress_only = matches!(&command, Command::Progress(..));
        // Só mexem nos downloads ou nas entregas: a árvore não precisa ser republicada.
        let browser_untouched = matches!(
            &command,
            Command::Deliveries(..)
                | Command::Progress(..)
                | Command::Finished(..)
                | Command::Cancel(..)
                | Command::Retry(..)
                | Command::Redownload(..)
                | Command::OpenDownload(..)
                | Command::ClearDownloads(..)
        );
        let mut download_source = None;
        match command {
            Command::Deliveries(command) => {
                use deliveries::Command as DeliveryCommand;
                match command {
                    DeliveryCommand::Open => {
                        if let Some(snapshot) = &snapshot {
                            deliveries.open(snapshot, &weak, &send);
                            if let Some(api) = deliveries.api() {
                                let busy = busy_deliveries(&downloads, api.origin());
                                deliveries.publish_rows(&weak, busy);
                            }
                            download_source = Some(true);
                        }
                    }
                    DeliveryCommand::Close => deliveries.close(&weak),
                    DeliveryCommand::Refresh => deliveries.refresh(&weak, &send),
                    DeliveryCommand::Loaded(generation, result) => {
                        let busy = deliveries
                            .api()
                            .map(|api| busy_deliveries(&downloads, api.origin()))
                            .unwrap_or_default();
                        deliveries.loaded(generation, result, &weak, &commands, busy);
                    }
                    DeliveryCommand::Download(attachment, name) => {
                        let Some(api) = deliveries.api() else {
                            continue;
                        };
                        let source = Source::Delivery(attachment);
                        if is_running(&downloads, api.origin(), &source) {
                            continue;
                        }
                        let error = start_download(
                            api.clone(),
                            source,
                            deliveries.key().cloned(),
                            &name,
                            &mut next_id,
                            &mut downloads,
                            &send,
                        )
                        .err()
                        .map(|error| {
                            crate::strings::FILES_ERROR.replace("%1$s", &error.to_string())
                        })
                        .unwrap_or_default();
                        update_ui(&weak, move |window| {
                            window
                                .global::<DeliveriesState>()
                                .set_download_error(error.into());
                        });
                        download_source = Some(true);
                    }
                }
            }
            Command::Open => {
                let Some(snapshot) = &snapshot else { continue };
                // Árvore geral do workspace: nunca limitada pela conversa selecionada.
                let server = snapshot
                    .filter
                    .as_deref()
                    .and_then(|origin| snapshot.servers.iter().find(|s| s.api.origin() == origin))
                    .or_else(|| snapshot.servers.first());
                let Some(server) = server else { continue };
                api = Some(server.api.clone());
                browser.origin = server.api.origin().into();
                browser.visible = true;
                browser.downloads_only = false;
                load_roots(&mut browser, &mut request, server.api.clone(), &send);
            }
            Command::Reload => {
                let Some(current) = api.clone() else { continue };
                if browser.downloads_only || browser.loading {
                    continue;
                }
                if browser.roots.is_empty() {
                    load_roots(&mut browser, &mut request, current, &send);
                } else {
                    browser.keep_next = true;
                    let _ = send.send(Command::Navigate(browser.path.clone()));
                }
            }
            Command::Close => {
                browser.visible = false;
                browser.generation += 1;
                if let Some(task) = request.take() {
                    task.abort();
                }
            }
            Command::Roots(generation, result) if generation == browser.generation => {
                browser.loading = false;
                match result {
                    Ok(roots) => {
                        browser.root = 0;
                        browser.roots = roots;
                        if let Some(root) = browser.roots.first() {
                            let _ = send.send(Command::Navigate(root.path.clone()));
                        } else {
                            browser.error = crate::strings::FILES_NO_ROOTS.into();
                        }
                    }
                    Err(error) => {
                        unauthorized(&commands, api.as_ref(), &error);
                        browser.error = error_text(&error);
                    }
                }
            }
            Command::Root(index) => {
                if let Some(root) = browser.roots.get(index) {
                    browser.root = index;
                    let _ = send.send(Command::Navigate(root.path.clone()));
                }
            }
            Command::Parent => {
                if let Some(root) = browser.roots.get(browser.root) {
                    let crumbs = breadcrumbs(root, &browser.path);
                    if crumbs.len() > 1 {
                        let _ = send.send(Command::Navigate(crumbs[crumbs.len() - 2].1.clone()));
                    }
                }
            }
            Command::Navigate(path) => {
                let keep = std::mem::take(&mut browser.keep_next);
                let Some(root) = browser.roots.get(browser.root) else {
                    continue;
                };
                if !within(&root.path, &path) {
                    continue;
                }
                let Some(api) = api.clone() else { continue };
                browser.path = path.clone();
                browser.loading = true;
                browser.error.clear();
                browser.stale = false;
                browser.refreshing = keep && browser.listing.is_some();
                if !browser.refreshing {
                    browser.listing = None;
                }
                browser.generation += 1;
                if let Some(task) = request.take() {
                    task.abort();
                }
                let sender = send.clone();
                let generation = browser.generation;
                request = Some(tokio::spawn(async move {
                    let result = api.files_list(&path).await;
                    let _ = sender.send(Command::Listed(generation, result));
                }));
            }
            Command::Listed(generation, result) if generation == browser.generation => {
                browser.loading = false;
                let refreshing = std::mem::take(&mut browser.refreshing);
                match result {
                    Ok(mut listing) => {
                        listing.entries.sort_by_cached_key(|entry| {
                            (entry.entry_type != "dir", entry.name.to_lowercase())
                        });
                        browser.path = listing.path.clone();
                        browser.listing = Some(listing);
                    }
                    Err(error) => {
                        unauthorized(&commands, api.as_ref(), &error);
                        if refreshing {
                            browser.stale = true;
                        } else {
                            browser.error = error_text(&error);
                        }
                    }
                }
            }
            Command::Activate(index) => {
                let Some(entry) = browser.listing.as_ref().and_then(|l| l.entries.get(index))
                else {
                    continue;
                };
                let remote = join_remote(&browser.path, &entry.name);
                if entry.entry_type == "dir" {
                    let _ = send.send(Command::Navigate(remote));
                    continue;
                }
                let Some(api) = api.clone() else { continue };
                let source = Source::File(remote);
                if is_running(&downloads, api.origin(), &source) {
                    continue;
                }
                if let Err(error) = start_download(
                    api,
                    source,
                    None,
                    &entry.name,
                    &mut next_id,
                    &mut downloads,
                    &send,
                ) {
                    browser.error = crate::strings::FILES_ERROR.replace("%1$s", &error.to_string());
                }
            }
            Command::DownloadLink(path) => {
                let Some(snapshot) = &snapshot else { continue };
                let Some(server) = snapshot.selected.as_ref().and_then(|item| {
                    snapshot
                        .servers
                        .iter()
                        .find(|s| s.api.origin() == item.key.origin)
                }) else {
                    continue;
                };
                let name = path
                    .rsplit(['/', '\\'])
                    .next()
                    .unwrap_or_default()
                    .to_owned();
                let source = Source::File(path);
                // Só o painel de downloads aparece: progresso, cancelar e erro, sem levar à árvore.
                let mut result = Ok(());
                if !is_running(&downloads, server.api.origin(), &source) {
                    result = start_download(
                        server.api.clone(),
                        source,
                        None,
                        &name,
                        &mut next_id,
                        &mut downloads,
                        &send,
                    );
                }
                if !browser.visible {
                    browser.downloads_only = true;
                    browser.origin = server.api.origin().into();
                    browser.error.clear();
                    browser.loading = false;
                    browser.listing = None;
                    browser.roots.clear();
                }
                browser.visible = true;
                if let Err(error) = result {
                    browser.error = crate::strings::FILES_ERROR.replace("%1$s", &error.to_string());
                }
            }
            Command::Progress(id, received, total) => {
                if let Some(download) = downloads
                    .iter_mut()
                    .find(|d| d.id == id && d.running && !d.cancelling)
                {
                    download_source = Some(download.is_delivery());
                    download.progress = total
                        .filter(|n| *n > 0)
                        .map(|total| received as f32 / total as f32)
                        .unwrap_or(0.);
                    download.status = match total.filter(|n| *n > 0) {
                        Some(total) => format!(
                            "{} / {} · {}%",
                            bytes(received),
                            bytes(total),
                            (received.saturating_mul(100) / total).min(100)
                        ),
                        None => {
                            format!("{} {}", crate::strings::FILES_DOWNLOADING, bytes(received))
                        }
                    };
                }
            }
            Command::Finished(id, origin, outcome) => {
                if let Some(download) = downloads.iter_mut().find(|d| d.id == id && d.running) {
                    download_source = Some(download.is_delivery());
                    let mut gone = false;
                    if let Outcome::Failed(error) = &outcome {
                        if matches!(error, Error::Unauthorized | Error::Api { status: 401, .. }) {
                            let _ = commands.send(Event::Unauthorized(origin));
                        }
                        gone = download.is_delivery()
                            && matches!(error, Error::Api { status: 404, .. });
                    }
                    let cancelled = download.cancelling;
                    let same_sheet = download.scope.as_ref() == deliveries.key();
                    download.finish(outcome);
                    if gone && !cancelled && same_sheet {
                        deliveries.item_gone(&weak, &send);
                    }
                }
            }
            Command::Cancel(id) => {
                if let Some(download) = downloads.iter_mut().find(|d| d.id == id)
                    && download.request_cancel()
                {
                    download_source = Some(download.is_delivery());
                }
            }
            Command::Retry(id) => {
                let Some(position) = downloads
                    .iter()
                    .position(|d| d.id == id && d.failed && d.retryable && !d.running)
                else {
                    continue;
                };
                let (origin, source, name, scope) = {
                    let d = &downloads[position];
                    (
                        d.origin.clone(),
                        d.source.clone(),
                        d.requested.clone(),
                        d.scope.clone(),
                    )
                };
                let Some(api) = snapshot
                    .as_ref()
                    .and_then(|s| s.servers.iter().find(|s| s.api.origin() == origin))
                    .map(|s| s.api.clone())
                else {
                    continue;
                };
                if is_running(&downloads, &origin, &source) {
                    continue;
                }
                let delivery = matches!(source, Source::Delivery(_));
                // A linha antiga só sai depois que o novo download começou.
                match start_download(api, source, scope, &name, &mut next_id, &mut downloads, &send) {
                    Ok(()) => {
                        downloads.remove(position);
                    }
                    Err(error) => report_start_failure(&weak, &mut browser, delivery, &error),
                }
                download_source = Some(delivery);
            }
            Command::Redownload(id) => {
                let Some((origin, source, name, scope)) = downloads
                    .iter()
                    .find(|d| d.id == id && d.done)
                    .map(|d| {
                        (
                            d.origin.clone(),
                            d.source.clone(),
                            d.requested.clone(),
                            d.scope.clone(),
                        )
                    })
                else {
                    continue;
                };
                let Some(api) = snapshot
                    .as_ref()
                    .and_then(|s| s.servers.iter().find(|s| s.api.origin() == origin))
                    .map(|s| s.api.clone())
                else {
                    continue;
                };
                if is_running(&downloads, &origin, &source) {
                    continue;
                }
                let delivery = matches!(source, Source::Delivery(_));
                if let Err(error) =
                    start_download(api, source, scope, &name, &mut next_id, &mut downloads, &send)
                {
                    report_start_failure(&weak, &mut browser, delivery, &error);
                }
                download_source = Some(delivery);
            }
            Command::OpenDownload(id, folder) => {
                if let Some(download) = downloads.iter_mut().find(|d| d.id == id && d.done) {
                    let path = if folder {
                        download.path.parent().unwrap_or(&download.path)
                    } else {
                        &download.path
                    };
                    download_source = Some(download.is_delivery());
                    if let Err(error) = crate::conversation_view::open_system(path.as_os_str()) {
                        download.status =
                            crate::strings::FILES_ERROR.replace("%1$s", &error.to_string());
                    }
                }
            }
            Command::ClearDownloads(deliveries_sheet) => {
                let origin = sheet_origin(&browser, &deliveries, deliveries_sheet);
                downloads.retain(|d| d.running || d.origin != origin);
                download_source = Some(deliveries_sheet);
            }
            _ => {}
        }
        match download_source {
            Some(_) => {
                // A mesma fila aparece nas duas janelas, filtrada pelo servidor de cada uma.
                publish_queue(&weak, &downloads, &browser.origin, deliveries.api().map(|a| a.origin()));
                if !progress_only {
                    if let Some(api) = deliveries.api() {
                        deliveries.publish_rows(&weak, busy_deliveries(&downloads, api.origin()));
                    }
                    publish(&weak, &browser, &downloads);
                }
            }
            None if !browser_untouched => publish(&weak, &browser, &downloads),
            None => {}
        }
    }
    if let Some(task) = request {
        task.abort();
    }
    for download in downloads {
        if let Some(task) = download.task {
            task.abort();
        }
    }
}

fn load_roots(
    browser: &mut Browser,
    request: &mut Option<tokio::task::JoinHandle<()>>,
    api: HabblaudApi,
    send: &mpsc::UnboundedSender<Command>,
) {
    browser.loading = true;
    browser.error.clear();
    browser.listing = None;
    browser.roots.clear();
    browser.generation += 1;
    if let Some(task) = request.take() {
        task.abort();
    }
    let sender = send.clone();
    let generation = browser.generation;
    *request = Some(tokio::spawn(async move {
        let result = api.files_roots().await;
        let _ = sender.send(Command::Roots(generation, result));
    }));
}

fn start_download(
    api: HabblaudApi,
    source: Source,
    scope: Option<SessionKey>,
    name: &str,
    next_id: &mut i32,
    downloads: &mut Vec<Download>,
    send: &mpsc::UnboundedSender<Command>,
) -> std::io::Result<()> {
    let name = safe_name(name);
    let path = download_path(&name, downloads)?;
    let requested = name.clone();
    // Com colisão o arquivo ganha « (n)»; a linha mostra o nome realmente salvo.
    let saved = path
        .file_name()
        .map(|n| n.to_string_lossy().into_owned())
        .unwrap_or(name);
    let id = *next_id;
    *next_id = next_id.saturating_add(1);
    let sender = send.clone();
    let progress_sender = send.clone();
    let destination = path.clone();
    let origin: String = api.origin().into();
    let remote = source.clone();
    let (cancel, mut cancelled) = oneshot::channel::<()>();
    let task = tokio::spawn(async move {
        let mut last: Option<std::time::Instant> = None;
        let progress = |received, total| {
            if last.is_none_or(|last| last.elapsed() >= std::time::Duration::from_millis(100)) {
                last = Some(std::time::Instant::now());
                let _ = progress_sender.send(Command::Progress(id, received, total));
            }
        };
        let transfer = async {
            match remote {
                Source::File(path) => api.files_download(&path, &destination, progress).await,
                Source::Delivery(id) => api.download_delivery(&id, &destination, progress).await,
            }
        };
        let outcome = tokio::select! {
            result = transfer => match result {
                Ok(()) => Outcome::Done,
                Err(error) => Outcome::Failed(error),
            },
            _ = &mut cancelled => Outcome::Cancelled,
        };
        // O cancelamento descarta o download, mas um arquivo já publicado não pode virar «cancelado».
        let outcome = match outcome {
            Outcome::Cancelled if destination.exists() => Outcome::Done,
            other => other,
        };
        let _ = sender.send(Command::Finished(id, api.origin().into(), outcome));
    });
    downloads.push(Download {
        id,
        requested,
        origin,
        scope,
        source,
        path,
        name: saved,
        status: crate::strings::FILES_DOWNLOADING.into(),
        progress: 0.,
        running: true,
        cancelling: false,
        done: false,
        failed: false,
        retryable: true,
        cancel: Some(cancel),
        task: Some(task),
    });
    Ok(())
}

pub(crate) fn unauthorized(
    commands: &mpsc::UnboundedSender<Event>,
    api: Option<&HabblaudApi>,
    error: &Error,
) {
    if matches!(error, Error::Unauthorized | Error::Api { status: 401, .. })
        && let Some(api) = api
    {
        let _ = commands.send(Event::Unauthorized(api.origin().into()));
    }
}
/// Detalhe mostrado ao usuário: o do servidor quando ele explica (arquivos desligados, 404, 5xx,
/// ajudante fora do ar) e a mensagem do sistema para falhas de arquivo local.
fn failure_detail(error: &Error) -> String {
    match error {
        Error::Api {
            status: 403,
            detail,
            ..
        } => {
            if detail.is_empty() {
                crate::strings::FILES_DISABLED.into()
            } else {
                detail.clone()
            }
        }
        Error::Api { status, detail, .. }
            if !detail.is_empty() && (*status == 404 || *status >= 500) =>
        {
            detail.clone()
        }
        Error::Io(error) => error.to_string(),
        _ => crate::error_message(error),
    }
}
fn error_text(error: &Error) -> String {
    crate::strings::FILES_ERROR.replace("%1$s", &failure_detail(error))
}
fn within(root: &str, path: &str) -> bool {
    path == root
        || path
            .strip_prefix(root)
            .is_some_and(|tail| root.ends_with(['/', '\\']) || tail.starts_with(['/', '\\']))
}
fn join_remote(path: &str, name: &str) -> String {
    format!(
        "{}{}{}",
        path.trim_end_matches(['/', '\\']),
        if path.contains('\\') && !path.contains('/') {
            "\\"
        } else {
            "/"
        },
        name
    )
}
fn breadcrumbs(root: &FileRoot, path: &str) -> Vec<(String, String)> {
    let mut out = vec![(root.label.clone(), root.path.clone())];
    if !within(&root.path, path) {
        return out;
    }
    let mut at = root.path.clone();
    for part in path[root.path.len()..]
        .split(['/', '\\'])
        .filter(|p| !p.is_empty())
    {
        at = join_remote(&at, part);
        out.push((part.into(), at.clone()));
    }
    out
}
fn bytes(size: u64) -> String {
    let mut value = size as f64;
    let units = ["B", "KB", "MB", "GB", "TB"];
    let mut unit = 0;
    while value >= 1024. && unit < units.len() - 1 {
        value /= 1024.;
        unit += 1;
    }
    if unit == 0 {
        format!("{size} B")
    } else {
        format!("{value:.1} {}", units[unit])
    }
}
fn publish(weak: &slint::Weak<AppWindow>, browser: &Browser, downloads: &[Download]) {
    let visible = browser.visible;
    let downloads_only = browser.downloads_only;
    let notice = if browser.stale {
        crate::strings::FILES_STALE
    } else {
        ""
    };
    let loading = browser.loading;
    let error = browser.error.clone();
    let root_index = browser.root as i32;
    let roots = browser
        .roots
        .iter()
        .map(|r| FilesRootRow {
            label: r.label.clone().into(),
            path: r.path.clone().into(),
        })
        .collect::<Vec<_>>();
    let crumbs = browser
        .roots
        .get(browser.root)
        .map(|r| breadcrumbs(r, &browser.path))
        .unwrap_or_default()
        .into_iter()
        .map(|(label, path)| FilesCrumbRow {
            label: label.into(),
            path: path.into(),
        })
        .collect::<Vec<_>>();
    let now = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0);
    let entries = browser
        .listing
        .as_ref()
        .map(|l| {
            l.entries
                .iter()
                .map(|e| FilesEntryRow {
                    busy: e.entry_type != "dir"
                        && is_running(
                            downloads,
                            &browser.origin,
                            &Source::File(join_remote(&l.path, &e.name)),
                        ),
                    name: e.name.clone().into(),
                    path: join_remote(&l.path, &e.name).into(),
                    directory: e.entry_type == "dir",
                    detail: format!(
                        "{}{}{}",
                        if e.entry_type == "file" {
                            bytes(e.size)
                        } else {
                            String::new()
                        },
                        if e.entry_type == "file" { " · " } else { "" },
                        zaplaud_core::rules::time::entry_time(e.mtime as i64, now)
                            .unwrap_or_default()
                    )
                    .into(),
                })
                .collect::<Vec<_>>()
        })
        .unwrap_or_default();
    let downloads = download_rows(downloads, &browser.origin);
    let clearable = downloads.iter().any(|row| !row.running);
    let entries_empty = entries.is_empty();
    let truncated = browser
        .listing
        .as_ref()
        .filter(|l| l.truncated)
        .map(|l| crate::strings::FILES_TRUNCATED.replace("%1$d", &l.entries.len().to_string()))
        .unwrap_or_default();
    update_ui(weak, move |window| {
        let state = window.global::<FilesState>();
        state.set_visible(visible);
        state.set_downloads_only(downloads_only);
        state.set_notice(notice.into());
        state.set_loading(loading);
        if loading && entries_empty {
            state.set_selected_index(-1);
        }
        state.set_error(error.into());
        state.set_root_index(root_index);
        state.set_truncated_label(truncated.into());
        state.set_roots(ModelRc::new(VecModel::from(roots)));
        state.set_crumbs(ModelRc::new(VecModel::from(crumbs)));
        state.set_entries(ModelRc::new(VecModel::from(entries)));
        state.set_downloads(ModelRc::new(VecModel::from(downloads)));
        state.set_downloads_clearable(clearable);
    });
}

/// O download mais novo fica em cima; cada janela mostra só os do seu servidor.
fn download_rows(downloads: &[Download], origin: &str) -> Vec<FilesDownloadRow> {
    downloads
        .iter()
        .rev()
        .filter(|download| download.origin == origin)
        .map(|download| FilesDownloadRow {
            id: download.id,
            name: download.name.clone().into(),
            status: download.status.clone().into(),
            progress: download.progress,
            running: download.running,
            done: download.done,
            failed: download.failed,
            retryable: download.retryable,
        })
        .collect()
}

fn publish_queue(
    weak: &slint::Weak<AppWindow>,
    downloads: &[Download],
    tree_origin: &str,
    delivery_origin: Option<&str>,
) {
    let tree = download_rows(downloads, tree_origin);
    let delivery = delivery_origin
        .map(|origin| download_rows(downloads, origin))
        .unwrap_or_default();
    let tree_clearable = tree.iter().any(|row| !row.running);
    let delivery_clearable = delivery.iter().any(|row| !row.running);
    update_ui(weak, move |window| {
        let state = window.global::<FilesState>();
        state.set_downloads(ModelRc::new(VecModel::from(tree)));
        state.set_downloads_clearable(tree_clearable);
        let state = window.global::<DeliveriesState>();
        state.set_downloads(ModelRc::new(VecModel::from(delivery)));
        state.set_downloads_clearable(delivery_clearable);
    });
}

fn sheet_origin(browser: &Browser, deliveries: &deliveries::Controller, delivery_sheet: bool) -> String {
    if delivery_sheet {
        deliveries.api().map(|a| a.origin().to_owned()).unwrap_or_default()
    } else {
        browser.origin.clone()
    }
}

/// Falha ao começar um download aparece na janela que o pediu.
fn report_start_failure(
    weak: &slint::Weak<AppWindow>,
    browser: &mut Browser,
    delivery: bool,
    error: &std::io::Error,
) {
    let text = crate::strings::FILES_ERROR.replace("%1$s", &error.to_string());
    if delivery {
        update_ui(weak, move |window| {
            window.global::<DeliveriesState>().set_download_error(text.into());
        });
    } else {
        browser.error = text;
    }
}
fn safe_name(name: &str) -> String {
    let name: String = name
        .chars()
        .filter(|c| !c.is_control() && !matches!(c, '/' | '\\'))
        .collect();
    let name = name
        .trim()
        .trim_start_matches(|character: char| character == '.' || character.is_whitespace());
    if name.is_empty() {
        crate::strings::FILES_FALLBACK_NAME.into()
    } else {
        name.into()
    }
}
#[cfg(target_os = "android")]
fn downloads_dir() -> std::io::Result<PathBuf> {
    Ok(zaplaud_store::DesktopDirs::resolve()?
        .data
        .join("Downloads"))
}

#[cfg(not(target_os = "android"))]
fn downloads_dir() -> std::io::Result<PathBuf> {
    let home = std::env::var_os("HOME")
        .map(PathBuf::from)
        .ok_or_else(|| std::io::Error::other("Diretório pessoal indisponível"))?;
    if cfg!(target_os = "linux") {
        let config = std::env::var_os("XDG_CONFIG_HOME")
            .map(PathBuf::from)
            .unwrap_or_else(|| home.join(".config"));
        match std::fs::read_to_string(config.join("user-dirs.dirs")) {
            Ok(text) => {
                for line in text.lines() {
                    if let Some(value) = line.trim().strip_prefix("XDG_DOWNLOAD_DIR=")
                        && let Some(path) = parse_download_dir(value.trim(), &home)
                    {
                        return Ok(path);
                    }
                }
            }
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => {}
            Err(error) => return Err(error),
        }
    }
    Ok(home.join("Downloads"))
}

#[cfg(any(not(target_os = "android"), test))]
fn parse_download_dir(value: &str, home: &Path) -> Option<PathBuf> {
    let value = value.strip_prefix('"')?.strip_suffix('"')?;
    let relative = value == "$HOME" || value.starts_with("$HOME/");
    let value = if relative {
        value.strip_prefix("$HOME")?
    } else {
        value
    };
    let mut decoded = String::new();
    let mut characters = value.chars();
    while let Some(character) = characters.next() {
        decoded.push(if character == '\\' {
            characters.next()?
        } else {
            character
        });
    }
    let path = if relative {
        home.join(decoded.trim_start_matches('/'))
    } else {
        PathBuf::from(decoded)
    };
    path.is_absolute().then_some(path)
}
/// Nome candidato com sufixo « (n)» dentro do limite de 255 bytes dos sistemas de arquivos:
/// o miolo do nome encolhe para o sufixo e a extensão sempre caberem.
fn candidate_name(stem: &str, extension: &str, index: u64) -> String {
    let suffix = if index == 0 {
        String::new()
    } else {
        format!(" ({index})")
    };
    let room = 255usize.saturating_sub(extension.len() + suffix.len());
    let mut end = stem.len().min(room);
    while !stem.is_char_boundary(end) {
        end -= 1;
    }
    format!("{}{suffix}{extension}", &stem[..end])
}
fn download_path(name: &str, downloads: &[Download]) -> std::io::Result<PathBuf> {
    let dir = downloads_dir()?;
    std::fs::create_dir_all(&dir)?;
    let original = Path::new(name);
    let stem = original.file_stem().unwrap_or_default().to_string_lossy();
    let extension = original
        .extension()
        .map(|e| format!(".{}", e.to_string_lossy()))
        .unwrap_or_default();
    for index in 0u64.. {
        let path = dir.join(candidate_name(&stem, &extension, index));
        if !path.try_exists()? && !downloads.iter().any(|d| d.path == path && d.running) {
            return Ok(path);
        }
    }
    Err(std::io::Error::other("Nome de arquivo indisponível"))
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn names_and_boundaries() {
        assert_eq!(safe_name("../.a/\\b\n.txt"), "ab.txt");
        assert_eq!(safe_name("..."), "arquivo");
        assert_eq!(safe_name(".. .hidden"), "hidden");
        assert!(within("/work", "/work/sub"));
        assert!(!within("/work", "/workspace"));
        assert_eq!(join_remote("C:\\work", "a"), "C:\\work\\a");
    }
    #[test]
    fn root_and_breadcrumbs() {
        let root = FileRoot {
            path: "/work".into(),
            label: "Pasta".into(),
            room_id: None,
        };
        assert_eq!(
            breadcrumbs(&root, "/work/a/b").last(),
            Some(&("b".into(), "/work/a/b".into()))
        );
        assert_eq!(bytes(50 * 1024 * 1024), "50.0 MB");
        assert_eq!(
            parse_download_dir("\"$HOME/Baixados\"", Path::new("/home/test")),
            Some(PathBuf::from("/home/test/Baixados"))
        );
        assert_eq!(
            parse_download_dir("\"/tmp/Meus \\\"arquivos\\\"\"", Path::new("/home/test")),
            Some(PathBuf::from("/tmp/Meus \"arquivos\""))
        );
        assert_eq!(
            parse_download_dir("\"relativo\"", Path::new("/home/test")),
            None
        );
    }

    fn download(source: Source) -> Download {
        let (cancel, _) = oneshot::channel();
        Download {
            id: 1,
            requested: "x".into(),
            scope: None,
            origin: "https://a".into(),
            source,
            path: PathBuf::from("/tmp/x"),
            name: "x".into(),
            status: String::new(),
            progress: 0.,
            running: true,
            cancelling: false,
            done: false,
            failed: false,
            retryable: true,
            cancel: Some(cancel),
            task: None,
        }
    }

    #[test]
    fn published_file_wins_over_a_late_cancel() {
        let mut item = download(Source::File("/a".into()));
        assert!(item.request_cancel());
        assert!(!item.request_cancel());
        item.finish(Outcome::Done);
        assert!(item.done && !item.failed && !item.running);
        assert_eq!(item.status, crate::strings::FILES_COMPLETED);
    }

    #[test]
    fn cancel_acknowledged_or_failing_after_cancel_is_cancelled_not_failed() {
        for outcome in [Outcome::Cancelled, Outcome::Failed(Error::InvalidPath)] {
            let mut item = download(Source::File("/a".into()));
            item.request_cancel();
            item.finish(outcome);
            assert!(!item.done && !item.failed && !item.running);
            assert_eq!(item.status, crate::strings::FILES_CANCELLED);
        }
        let mut item = download(Source::File("/a".into()));
        item.finish(Outcome::Done);
        item.finish(Outcome::Cancelled);
        assert!(item.done);
    }

    #[test]
    fn stale_delivery_is_not_retryable() {
        let stale = Error::Api {
            status: 404,
            retry_after: None,
            code: None,
            attachments_expired: false,
            detail: "sumiu".into(),
        };
        let mut item = download(Source::Delivery("d".into()));
        item.finish(Outcome::Failed(stale));
        assert!(item.failed && !item.retryable);
        assert!(item.status.contains("sumiu"));
    }

    #[test]
    fn running_jobs_dedupe_by_origin_and_source() {
        let mut other = download(Source::File("/a".into()));
        other.origin = "https://b".into();
        let mut done = download(Source::File("/z".into()));
        done.running = false;
        let list = vec![
            download(Source::File("/a".into())),
            download(Source::Delivery("d".into())),
            other,
            done,
        ];
        assert!(is_running(&list, "https://a", &Source::File("/a".into())));
        assert!(!is_running(&list, "https://a", &Source::File("/z".into())));
        assert!(!is_running(&list, "https://a", &Source::Delivery("e".into())));
        assert!(is_running(&list, "https://b", &Source::File("/a".into())));
        assert_eq!(
            busy_deliveries(&list, "https://a"),
            HashSet::from(["d".to_owned()])
        );
    }

    #[test]
    fn queue_rows_are_filtered_by_server_not_by_type() {
        let mut other = download(Source::File("/a".into()));
        other.origin = "https://b".into();
        let list = vec![
            download(Source::File("/a".into())),
            download(Source::Delivery("d".into())),
            other,
        ];
        assert_eq!(download_rows(&list, "https://a").len(), 2);
        assert_eq!(download_rows(&list, "https://b").len(), 1);
        assert!(download_rows(&list, "").is_empty());
    }

    #[test]
    fn collision_suffix_fits_long_utf8_names() {
        let stem = "é".repeat(200);
        let name = candidate_name(&stem, ".txt", 12);
        assert!(name.len() <= 255 && name.ends_with(" (12).txt"));
        assert_eq!(candidate_name("a", ".b", 0), "a.b");
        assert_eq!(candidate_name("a", ".b", 2), "a (2).b");
    }
}
