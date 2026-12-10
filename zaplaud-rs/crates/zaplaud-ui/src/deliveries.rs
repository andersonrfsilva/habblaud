use crate::{
    AppWindow, DeliveriesState, DeliveryFileRow, feature::AppSnapshot,
    files::Command as FilesCommand, state::Event, strings, update_ui,
};
use slint::{ComponentHandle, ModelRc, VecModel};
use std::collections::HashSet;
use tokio::{sync::mpsc, task::JoinHandle};
use zaplaud_core::{
    Error,
    api::HabblaudApi,
    model::{Delivery, SessionKey, deliveries_of},
    rules::time::entry_time,
};

type Sender = mpsc::UnboundedSender<FilesCommand>;

pub(crate) enum Command {
    Open,
    Close,
    Refresh,
    Loaded(u64, Result<Vec<Delivery>, Error>),
    Download(String, String),
}

pub(crate) fn setup(window: &AppWindow, send: &Sender) {
    let state = window.global::<DeliveriesState>();
    state.set_title(strings::DELIVERIES_TITLE.into());
    state.set_loading_label(strings::DELIVERIES_LOADING.into());
    state.set_empty_label(strings::DELIVERIES_EMPTY.into());
    state.set_refresh_label(strings::DELIVERIES_REFRESH.into());
    state.set_download_label(strings::DELIVERIES_DOWNLOAD.into());
    let sender = send.clone();
    state.on_open(move || {
        let _ = sender.send(FilesCommand::Deliveries(Command::Open));
    });
    let sender = send.clone();
    state.on_close(move || {
        let _ = sender.send(FilesCommand::Deliveries(Command::Close));
    });
    let sender = send.clone();
    state.on_refresh(move || {
        let _ = sender.send(FilesCommand::Deliveries(Command::Refresh));
    });
    let sender = send.clone();
    state.on_download(move |id, name| {
        let _ = sender.send(FilesCommand::Deliveries(Command::Download(
            id.into(),
            name.into(),
        )));
    });
    let sender = send.clone();
    state.on_cancel(move |id| {
        let _ = sender.send(FilesCommand::Cancel(id));
    });
    let sender = send.clone();
    state.on_redownload(move |id| {
        let _ = sender.send(FilesCommand::Redownload(id));
    });
    let sender = send.clone();
    state.on_retry(move |id| {
        let _ = sender.send(FilesCommand::Retry(id));
    });
    let sender = send.clone();
    state.on_open_download(move |id, folder| {
        let _ = sender.send(FilesCommand::OpenDownload(id, folder));
    });
    let sender = send.clone();
    state.on_clear_downloads(move || {
        let _ = sender.send(FilesCommand::ClearDownloads(true));
    });
}

/// Identidade das entregas da conversa. Subagente com transcrição própria (Codex) usa o `sessionId`
/// que o servidor informou; sem ele, a sessão do pai (`pai/subagente` na chave local). Nunca cai na árvore.
fn delivery_key(item: &zaplaud_core::model::SessionItem) -> SessionKey {
    let mut key = item.key.clone();
    if item.sub {
        if let Some(own) = item.server_session_id.as_ref().filter(|id| !id.is_empty()) {
            key.session_id = own.clone();
        } else if let Some(id) = &item.agent_id
            && let Some(parent) = key.session_id.strip_suffix(&format!("/{id}"))
        {
            key.session_id = parent.to_owned();
        }
    }
    key
}

/// Um arquivo entregue, já achatado; `Send` para atravessar até o laço de eventos.
#[derive(Clone)]
struct Item {
    id: String,
    name: String,
    caption: String,
    detail: String,
}

#[derive(Default)]
pub(crate) struct Controller {
    target: Option<(SessionKey, HabblaudApi)>,
    generation: u64,
    request: Option<JoinHandle<()>>,
    items: Vec<Item>,
}

impl Controller {
    /// `true` quando a janela aberta ficou para outra conversa e deve fechar.
    pub(crate) fn selection_changed(&self, snapshot: &AppSnapshot) -> bool {
        self.target.as_ref().is_some_and(|(key, _)| {
            snapshot
                .selected
                .as_ref()
                .is_none_or(|item| delivery_key(item) != *key)
        })
    }

    /// Entregas da conversa aberta, inclusive subagente (identidade própria, sem cair na do pai).
    pub(crate) fn open(
        &mut self,
        snapshot: &AppSnapshot,
        weak: &slint::Weak<AppWindow>,
        send: &Sender,
    ) {
        let Some(item) = snapshot.selected.as_ref() else {
            return;
        };
        let Some(server) = snapshot
            .servers
            .iter()
            .find(|s| s.api.origin() == item.key.origin)
        else {
            return;
        };
        self.target = Some((delivery_key(item), server.api.clone()));
        self.items.clear();
        self.refresh(weak, send);
    }

    pub(crate) fn refresh(&mut self, weak: &slint::Weak<AppWindow>, send: &Sender) {
        let Some((key, api)) = self.target.clone() else {
            return;
        };
        self.abort_request();
        let generation = self.generation;
        let sender = send.clone();
        self.request = Some(tokio::spawn(async move {
            let result = api
                .session_deliveries(&key.account, &key.session_id)
                .await
                // Servidor antigo ignora os parâmetros e devolve o feed global.
                .map(|items| deliveries_of(items, &key));
            let _ = sender.send(FilesCommand::Deliveries(Command::Loaded(
                generation, result,
            )));
        }));
        update_ui(weak, |window| {
            let state = window.global::<DeliveriesState>();
            state.set_loading(true);
            state.set_error("".into());
            state.set_notice("".into());
            state.set_download_error("".into());
            state.set_visible(true);
        });
    }

    pub(crate) fn loaded(
        &mut self,
        generation: u64,
        result: Result<Vec<Delivery>, Error>,
        weak: &slint::Weak<AppWindow>,
        commands: &mpsc::UnboundedSender<Event>,
        busy: HashSet<String>,
    ) {
        let Some(api) = self.api().filter(|_| generation == self.generation) else {
            return;
        };
        let (items, error) = match result {
            Ok(items) => (flatten(items), String::new()),
            Err(error) => {
                crate::files::unauthorized(commands, Some(api), &error);
                if self.items.is_empty() {
                    (Vec::new(), load_error(&error))
                } else {
                    // Recarregar falhou: a lista que já estava na tela fica, com aviso.
                    update_ui(weak, |window| {
                        let state = window.global::<DeliveriesState>();
                        state.set_notice(strings::FILES_STALE.into());
                        state.set_loading(false);
                    });
                    self.request = None;
                    return;
                }
            }
        };
        self.request = None;
        self.items = items.clone();
        update_ui(weak, move |window| {
            let state = window.global::<DeliveriesState>();
            state.set_rows(ModelRc::new(VecModel::from(delivery_rows(&items, &busy))));
            state.set_error(error.into());
            state.set_notice("".into());
            state.set_loading(false);
        });
    }

    /// Reaplica o estado «baixando» dos botões sem pedir a lista de novo.
    pub(crate) fn publish_rows(&self, weak: &slint::Weak<AppWindow>, busy: HashSet<String>) {
        if self.target.is_none() {
            return;
        }
        let items = self.items.clone();
        update_ui(weak, move |window| {
            window
                .global::<DeliveriesState>()
                .set_rows(ModelRc::new(VecModel::from(delivery_rows(&items, &busy))));
        });
    }

    /// Pedido de anexo que o servidor não conhece mais: recarrega a lista e avisa.
    pub(crate) fn item_gone(&mut self, weak: &slint::Weak<AppWindow>, send: &Sender) {
        if self.target.is_none() {
            return;
        }
        self.refresh(weak, send);
        update_ui(weak, |window| {
            window
                .global::<DeliveriesState>()
                .set_download_error(strings::DELIVERIES_ITEM_UPDATED.into());
        });
    }

    pub(crate) fn close(&mut self, weak: &slint::Weak<AppWindow>) {
        self.target = None;
        self.items.clear();
        self.abort_request();
        // Os downloads seguem em andamento; só a janela fecha.
        update_ui(weak, |window| {
            let state = window.global::<DeliveriesState>();
            state.set_visible(false);
            state.set_loading(false);
            state.set_rows(ModelRc::default());
        });
    }

    pub(crate) fn key(&self) -> Option<&SessionKey> {
        self.target.as_ref().map(|(key, _)| key)
    }

    pub(crate) fn api(&self) -> Option<&HabblaudApi> {
        self.target.as_ref().map(|(_, api)| api)
    }

    fn abort_request(&mut self) {
        self.generation = self.generation.wrapping_add(1);
        if let Some(task) = self.request.take() {
            task.abort();
        }
    }
}

impl Drop for Controller {
    fn drop(&mut self) {
        self.abort_request();
    }
}

/// Mensagem da lista: o detalhe do servidor quando existe (bloqueio, 404, 5xx, ajudante fora do ar).
fn load_error(error: &Error) -> String {
    match error {
        Error::Api { status: 403, .. } => strings::DELIVERIES_BLOCKED.into(),
        Error::Api { detail, .. } if !detail.is_empty() => {
            strings::FILES_ERROR.replace("%1$s", detail)
        }
        _ => strings::DELIVERIES_ERROR.into(),
    }
}

/// Só os arquivos das entregas, na ordem delas (mais recente primeiro).
fn flatten(items: Vec<Delivery>) -> Vec<Item> {
    let now = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|duration| duration.as_millis() as i64)
        .unwrap_or_default();
    items
        .into_iter()
        .flat_map(|item| {
            let detail = [
                entry_time(item.finished_at, now).unwrap_or_default(),
                item.headline,
            ]
            .into_iter()
            .filter(|part| !part.trim().is_empty())
            .collect::<Vec<_>>()
            .join(" · ");
            item.attachments.into_iter().map(move |attachment| Item {
                id: attachment.id,
                name: attachment.name,
                caption: attachment.caption.unwrap_or_default(),
                detail: detail.clone(),
            })
        })
        .collect()
}

fn delivery_rows(items: &[Item], busy: &HashSet<String>) -> Vec<DeliveryFileRow> {
    items
        .iter()
        .map(|item| DeliveryFileRow {
            id: item.id.as_str().into(),
            name: item.name.as_str().into(),
            caption: item.caption.as_str().into(),
            detail: item.detail.as_str().into(),
            busy: busy.contains(&item.id),
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn subagent_uses_parent_session_identity() {
        let parent = zaplaud_core::model::SessionItem {
            key: SessionKey {
                session_id: "s1".into(),
                account: "a".into(),
                ..Default::default()
            },
            ..Default::default()
        };
        let sub = zaplaud_core::model::sub_session(
            &parent,
            &serde_json::from_value(serde_json::json!({"id":"ag","name":"n","avatar":null,"advisor":false,"activity":null})).unwrap(),
        );
        assert!(sub.sub);
        assert_eq!(delivery_key(&sub).session_id, "s1");
        // Codex: o subagente tem transcrição própria e o servidor informa o id dela.
        let mut codex = sub.clone();
        codex.server_session_id = Some("thread-9".into());
        assert_eq!(delivery_key(&codex).session_id, "thread-9");
        assert_eq!(delivery_key(&parent).session_id, "s1");
    }

    #[test]
    fn busy_attachments_disable_only_their_rows() {
        let items = ["a", "b"].map(|id| Item {
            id: id.into(),
            name: id.into(),
            caption: String::new(),
            detail: String::new(),
        });
        let busy = HashSet::from(["b".to_owned()]);
        let rows = delivery_rows(&items, &busy);
        assert_eq!(rows.iter().map(|r| r.busy).collect::<Vec<_>>(), [false, true]);
    }

    #[test]
    fn load_error_keeps_server_detail() {
        let api = |status, detail: &str| Error::Api {
            status,
            retry_after: None,
            code: None,
            attachments_expired: false,
            detail: detail.into(),
        };
        assert_eq!(load_error(&api(403, "x")), strings::DELIVERIES_BLOCKED);
        assert!(load_error(&api(503, "ajudante fora")).contains("ajudante fora"));
        assert_eq!(load_error(&api(500, "")), strings::DELIVERIES_ERROR);
    }
}
